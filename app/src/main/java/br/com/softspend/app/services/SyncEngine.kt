package br.com.softspend.app.services

import android.util.Log
import androidx.room.withTransaction
import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaParaEnviar
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoParaEnviar
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.copiarLancadoPor
import br.com.softspend.app.models.copiarOpenFinance
import br.com.softspend.app.network.SyncApi
import br.com.softspend.app.services.PoliticaDeReenvio.AlvoDoEnvio
import br.com.softspend.app.services.PoliticaDeReenvio.classificar
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Relê um item na transação e grava o [EstadoSync] que a função devolver (`null`: nada a gravar). */
private typealias MarcarEstado = suspend (etapa: String, alterar: (EstadoSync) -> EstadoSync?) -> Unit

/**
 * O motor de envio (`SyncActor` de `Services/SyncManager.swift` do iOS;
 * docs/sync-android.md §4). Sobe para o servidor o que mudou no aparelho:
 * viagens, dias, gastos, comprovantes (fase 5) e exclusões.
 *
 * - Um [sync] por vez ([Mutex]); cada um tem o próprio estado ([Rodada]).
 * - **Mudança durante o envio (T2):** cada envio tira uma "foto" dos campos
 *   que vão ao servidor, faz a chamada e, numa transação nova, relê o item
 *   pelo `id`, grava sempre o que o servidor devolveu e só marca `synced` se a
 *   releitura bate com a foto. Se não bate, o item fica `pending` sem backoff
 *   e o `sync` roda outra passada.
 * - **Troca de conta (§4.7):** [usuarioAtual] é consultado antes e depois de
 *   cada chamada à API; se o logado deixou de ser o dono do `sync`, o motor
 *   sai sem marcar nada. Todas as consultas filtram por `userId`.
 * - O "agora" vem do [relogio] (backoff e esperas), para os testes.
 *
 * Diferente do iOS, não existe a trava `tokenIndisponivelNesteSync` (iPhone
 * trancado): no Android a chave não depende da tela (decidido na fase 2a).
 */
class SyncEngine(
    private val banco: SoftSpendDatabase,
    private val api: SyncApi,
    private val relogio: Clock,
    private val usuarioAtual: suspend () -> String?,
    private val envioDeComprovante: EnvioDeComprovante = EnvioDeComprovante.NADA_A_ENVIAR,
    private val sorteio: () -> Double = { Random.Default.nextDouble(0.0, 0.2) },
    private val registrar: (String) -> Unit = { Log.i(TAG, it) },
    /** Os avisos da viagem compartilhada (sem permissão, saiu da viagem); `null` nos testes que não os conferem. */
    private val avisos: AvisosDaViagem? = null,
    /**
     * Relê do servidor a viagem (o `id` local) depois de desfazer uma
     * alteração de convidado (produção: o `RepositorioViagens.relerViagem`).
     * Roda no fim do [sync], uma vez por viagem.
     */
    private val relerViagem: suspend (UUID) -> Unit = {},
) {
    private val cicloDao = banco.cicloDao()
    private val diaDao = banco.diaDao()
    private val gastoDao = banco.gastoDao()
    private val trava = Mutex()

    /**
     * Gastos cujo envio já deu certo e que ficaram só esperando a nota, com a
     * "foto" do que o servidor recebeu. Vale entre `sync`s (só é lida e
     * escrita com a [trava]): enquanto o gasto não muda no aparelho, o
     * `syncGastos` não o reenvia por causa da nota. A falha da nota segue o
     * backoff normal do próprio gasto (§4.10 item 2). Só em memória: depois de
     * reiniciar o app, o gasto é reenviado uma vez e volta a ser anotado.
     */
    private val gastosEnviadosAguardandoNota = mutableMapOf<UUID, FotoGasto>()

    /**
     * Sobe o que está pendente de [userId] em até [MAX_PASSADAS] passadas, na
     * ordem viagens → dias → gastos → comprovantes → exclusões, e devolve
     * quantas alterações ficaram aguardando envio ([contarPendentes]).
     *
     * [forcar] ignora o backoff (`proximaTentativaEm`): ação explícita do
     * usuário, a rede voltar, o app abrir. Não ignora os freios do 429 e de
     * servidor fora, nem a espera da assinatura neste `sync`.
     */
    suspend fun sync(userId: String, forcar: Boolean = false): Int = trava.withLock {
        val rodada = Rodada(userId, agoraDoRelogio(), forcar)
        rodada.descartarAntigosApagadosEmOutroAparelho()

        var pendentesDepois = 0
        for (passada in 0 until MAX_PASSADAS) {
            rodada.mudouDuranteEnvio = false
            val pendentesAntes = contarPendentes(userId)
            rodada.syncCiclos()
            rodada.syncDias()
            rodada.syncGastos()
            rodada.syncComprovantes()
            rodada.syncDeletions()
            pendentesDepois = contarPendentes(userId)
            registrar(
                "sync: passada $passada, pendentes $pendentesAntes -> $pendentesDepois, " +
                    "mudouDuranteEnvio=${rodada.mudouDuranteEnvio}",
            )
            if (rodada.limiteAtingido) {
                registrar("sync: limite por minuto (429), passadas restantes canceladas")
                break
            }
            if (rodada.usuarioTrocou) {
                registrar("sync: o usuário trocou, passadas restantes canceladas")
                break
            }
            if (rodada.servidorFora) {
                registrar("sync: servidor fora (3 falhas seguidas), passadas restantes canceladas")
                break
            }
            if (rodada.mudouDuranteEnvio) continue
            if (pendentesDepois == 0 || pendentesDepois >= pendentesAntes) break
        }
        rodada.concluirViagensCompartilhadas()
        pendentesDepois
    }

    /**
     * "N alterações aguardando envio" de [userId] (§4.9), sem rodar etapa nem
     * chamar a rede. Filho de pai apagado não conta (T8).
     */
    suspend fun contarPendentes(userId: String): Int = cicloDao.contarPendentes(userId)

    private fun agoraDoRelogio(): Instant = Instant.now(relogio).truncatedTo(ChronoUnit.MILLIS)

    /** O estado de um [sync]: zera a cada chamada (§4.1). */
    private inner class Rodada(
        override val userId: String,
        override val agora: Instant,
        private val forcar: Boolean,
    ) : EnvioEmAndamento {

        /** Algum item mudou durante o envio nesta passada: vale rodar outra. */
        var mudouDuranteEnvio = false

        /** 429 por minuto neste `sync`: nenhuma chamada à API depois dele, mesmo com [forcar]. */
        var limiteAtingido = false
            private set

        /** Falhas seguidas de transporte ou 5xx em alvos diferentes neste `sync`; qualquer sucesso zera. */
        private val contadorDeServidorFora = PoliticaDeReenvio.ContadorDeServidorFora()

        /** Servidor fora neste `sync`: nenhuma chamada à API depois da 3ª falha seguida. */
        val servidorFora: Boolean get() = contadorDeServidorFora.servidorFora

        /** O logado deixou de ser [userId]: nada mais é chamado nem marcado. */
        var usuarioTrocou = false
            private set

        /** Viagens recusadas com 403 `subscription_required` neste `sync`: um POST por viagem. */
        private val aguardandoAssinatura = mutableSetOf<UUID>()

        /**
         * Gastos já enviados neste `sync` que ficaram pendentes só pela nota
         * (a enviar ou a remover): não são reenviados nas passadas seguintes.
         * Sem isso, enquanto a nota não sobe (fase 5), cada passada repetiria
         * o PUT. Não é erro nem backoff: o gasto segue `pending`.
         */
        private val esperandoComprovante = mutableSetOf<UUID>()

        /** Viagens de convidado com alteração desfeita neste `sync`: relidas do servidor no fim. */
        private val viagensParaReler = LinkedHashSet<UUID>()

        /** Alguma alteração de convidado foi desfeita: a tela diz "Só quem criou a viagem pode fazer isso." uma vez. */
        private var houveSemPermissao = false

        /** Viagens tiradas do aparelho neste `sync` (a conta não participa mais): os itens delas não sobem. */
        private val viagensQueSairam = mutableSetOf<UUID>()

        private val deveParar: Boolean get() = limiteAtingido || servidorFora || usuarioTrocou

        // region Usuário, tempo e classificação de erros

        override suspend fun mesmoUsuario(): Boolean {
            if (usuarioTrocou) return false
            val atual = usuarioAtual()
            // Outra checagem pode ter ligado a trava durante a consulta acima.
            if (usuarioTrocou) return false
            if (atual == userId) return true
            usuarioTrocou = true
            registrar("sync: o usuário logado mudou durante o envio, nada mais é marcado")
            return false
        }

        fun deveTentar(proximaTentativaEm: Instant?): Boolean =
            PoliticaDeReenvio.deveTentar(proximaTentativaEm, agora, forcar)

        /** 429 por minuto? Liga o freio e devolve `true` (o chamador marca a espera e para). */
        fun deveEsperarSemFalhar(erro: Exception): Boolean {
            if (!classificar(erro).paraOSync) return false
            limiteAtingido = true
            return true
        }

        /**
         * Faz a chamada contando a sequência de servidor fora por [alvo]: o
         * mesmo item falhando de novo (a recuperação do id e o `DELETE`, ou a
         * passada forçada seguinte) não soma, e o lote de dias é um alvo só.
         * [houveRequisicao] distingue um sucesso local sem rede (a nota que
         * não abre): ele não zera o freio.
         */
        private suspend fun <T> chamar(
            alvo: AlvoDoEnvio,
            houveRequisicao: (T) -> Boolean = { true },
            chamada: suspend () -> T,
        ): Resultado<T> {
            val resultado = executarChamada(chamada)
            when (resultado) {
                is Resultado.Ok -> if (houveRequisicao(resultado.valor)) contadorDeServidorFora.registrarSucesso()
                is Resultado.Erro -> contadorDeServidorFora.registrarFalha(resultado.erro, alvo)
            }
            return resultado
        }

        /** [erroDeConteudo] só nos gastos (P4): a 3ª falha seguida por conteúdo para o gasto. */
        fun falha(atual: EstadoSync, erro: String, erroDeConteudo: Boolean = false) =
            EstadoSync.falha(atual, erro, agoraDoRelogio(), sorteio, erroDeConteudo)

        /** "Mudou durante o envio": o estado e o pedido de outra passada. */
        fun marcarMudou(): EstadoSync {
            mudouDuranteEnvio = true
            return EstadoSync.mudouDuranteEnvio()
        }

        // endregion

        // region Gravação (sempre relendo pelo id numa transação nova)

        /**
         * Roda [bloco] numa transação; erro do banco só vai para o log (o
         * `salvar` do iOS). Devolve `false` se a transação falhou.
         */
        suspend fun gravar(etapa: String, bloco: suspend () -> Unit): Boolean {
            return try {
                banco.withTransaction { bloco() }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                registrar("$etapa: falha ao salvar (${e.javaClass.simpleName})")
                false
            }
        }

        suspend fun gravarCiclo(id: UUID, etapa: String, alterar: suspend (CicloSoftex) -> CicloSoftex?) =
            gravar(etapa) {
                val atual = cicloDao.buscar(id, userId)
                if (atual == null) {
                    registrar("$etapa: viagem não existe mais no aparelho, resposta descartada")
                } else {
                    alterar(atual)?.takeIf { it != atual }?.let { cicloDao.atualizar(it, userId) }
                }
            }

        suspend fun gravarDia(id: UUID, etapa: String, alterar: suspend (DiaSoftex) -> DiaSoftex?) =
            gravar(etapa) {
                val atual = diaDao.buscar(id, userId)
                if (atual == null) {
                    registrar("$etapa: dia não existe mais no aparelho, resposta descartada")
                } else {
                    alterar(atual)?.takeIf { it != atual }?.let { diaDao.atualizar(it, userId) }
                }
            }

        override suspend fun gravarGasto(id: UUID, etapa: String, alterar: suspend (GastosDia) -> GastosDia?): Boolean {
            var existia = false
            val gravou = gravar(etapa) {
                val atual = gastoDao.buscar(id, userId)
                if (atual == null) {
                    registrar("$etapa: gasto não existe mais no aparelho, resposta descartada")
                } else {
                    existia = true
                    alterar(atual)?.takeIf { it != atual }?.let { gastoDao.atualizar(it, userId) }
                }
            }
            return gravou && existia
        }

        override fun concluirGasto(atual: GastosDia, mudou: Boolean): GastosDia = when {
            mudou -> {
                gastosEnviadosAguardandoNota -= atual.id
                atual.com(marcarMudou())
            }
            !temComprovantePendente(atual) -> {
                gastosEnviadosAguardandoNota -= atual.id
                atual.com(EstadoSync.sucesso())
            }
            // Nota a enviar ou a apagar: o `syncComprovantes` conclui. O gasto não
            // volta ao `syncGastos` neste `sync`. O envio do gasto deu certo, então
            // um `failed` de antes sai: `pending`, sem erro, sem tentativa e sem
            // backoff (§4.10 item 2), para a nota subir no ritmo normal.
            else -> {
                esperandoComprovante += atual.id
                gastosEnviadosAguardandoNota[atual.id] = FotoGasto(atual)
                atual.com(EstadoSync.aguardandoComprovante())
            }
        }

        override fun marcarFalha(atual: GastosDia, erro: String): GastosDia = atual.com(falha(atual.estadoSync, erro))

        // endregion

        // region Descarte do que foi apagado em outro aparelho (§4.5, decisão de 12/11)

        /** Tira [gasto] do banco e, se ele ainda não tinha saído do total (sem `deletadoEm`), desconta da viagem. */
        private suspend fun descartarNaTransacao(gasto: GastosDia) {
            if (gasto.deletadoEm == null) {
                val ciclo = diaDao.buscar(gasto.diaId, userId)?.let { cicloDao.buscar(it.cicloId, userId) }
                if (ciclo != null) cicloDao.atualizar(ciclo.copy(gastoTotal = ciclo.gastoTotal - gasto.valor), userId)
            }
            gastoDao.apagar(gasto.id, userId)
        }

        /** Tira [dia] do banco (a cascata leva os gastos) e desconta do total os gastos vivos dele. */
        private suspend fun descartarNaTransacao(dia: DiaSoftex) {
            val ciclo = cicloDao.buscar(dia.cicloId, userId)
            if (ciclo != null) {
                val vivos = gastoDao.listarDoDia(dia.id, userId).filter { it.deletadoEm == null }
                val soma = vivos.fold(BigDecimal.ZERO) { total, gasto -> total + gasto.valor }
                cicloDao.atualizar(ciclo.copy(gastoTotal = ciclo.gastoTotal - soma), userId)
            }
            diaDao.apagar(dia.id, userId)
        }

        /** 404 no POST do dia: a viagem foi apagada em outro aparelho. */
        private suspend fun descartarDia(id: UUID, etapa: String) = gravar(etapa) {
            diaDao.buscar(id, userId)?.let { descartarNaTransacao(it) }
                ?: registrar("$etapa: dia não existe mais no aparelho")
        }

        /** 404 no PUT da viagem: ela foi apagada em outro aparelho; a cascata leva os dias e os gastos. */
        private suspend fun descartarCiclo(id: UUID, etapa: String) = gravar(etapa) {
            if (cicloDao.apagar(id, userId) == 0) registrar("$etapa: viagem não existe mais no aparelho")
        }

        /** 404 no POST do gasto (o dia foi apagado). */
        private suspend fun descartarGasto(id: UUID, etapa: String) = gravar(etapa) {
            gastoDao.buscar(id, userId)?.let { descartarNaTransacao(it) }
                ?: registrar("$etapa: gasto não existe mais no aparelho")
        }

        /**
         * Versões anteriores guardavam com [ERRO_APAGADO_EM_OUTRO_APARELHO] o
         * item que recebia 404; hoje ele é descartado, sem requisição. Os gastos
         * saem (e são salvos) antes de os dias serem lidos: um gasto antigo
         * dentro de um dia antigo não é descontado duas vezes do total.
         */
        suspend fun descartarAntigosApagadosEmOutroAparelho() {
            var gastos = 0
            var dias = 0
            gravar("descartarAntigos-gastos") {
                gastoDao.listarComErro(userId, ERRO_APAGADO_EM_OUTRO_APARELHO).forEach {
                    descartarNaTransacao(it)
                    gastos++
                }
            }
            gravar("descartarAntigos-dias") {
                diaDao.listarComErro(userId, ERRO_APAGADO_EM_OUTRO_APARELHO).forEach {
                    descartarNaTransacao(it)
                    dias++
                }
            }
            if (gastos > 0 || dias > 0) registrar("Descartados $gastos gasto(s) e $dias dia(s) apagados em outro aparelho")
        }

        // endregion

        // region Viagem compartilhada (docs/viagem-compartilhada-android.md §4 e §5)

        /** A viagem do dia [diaId] (para saber o papel), ou `null` se ela não está no aparelho. */
        private suspend fun cicloDoDia(diaId: UUID): CicloSoftex? =
            diaDao.buscar(diaId, userId)?.let { cicloDao.buscar(it.cicloId, userId) }

        /** O item já saiu do aparelho junto com uma viagem de que a conta não participa mais. */
        private suspend fun gastoSaiuComAViagem(id: UUID): Boolean =
            viagensQueSairam.isNotEmpty() && gastoDao.buscar(id, userId) == null

        /**
         * 403 que não é de assinatura numa viagem de **convidado**: o pedido era
         * só do dono. Na viagem do dono, o mesmo 403 segue como falha comum.
         */
        private fun semPermissao(erro: Exception, ciclo: CicloSoftex?): Boolean =
            ciclo?.ehConvidado == true && classificar(erro) == ClasseDoErro.SemPermissao

        private fun registrarSemPermissao(cicloId: UUID) {
            houveSemPermissao = true
            viagensParaReler += cicloId
        }

        /**
         * Viagem de convidado editada ou apagada no aparelho: nada sobe (só o
         * dono mexe na viagem). A marca de exclusão sai, o item volta a
         * `synced` sem erro nem backoff, e a releitura do fim traz de volta o
         * que está no servidor.
         */
        private suspend fun desfazerCiclo(id: UUID, etapa: String) {
            gravarCiclo(id, etapa) { it.copy(deletadoEm = null).com(EstadoSync.sucesso()) }
            registrarSemPermissao(id)
            registrar("$etapa: viagem de convidado, alteração desfeita sem requisição")
        }

        /**
         * Dia de viagem de convidado criado, mudado ou apagado no aparelho:
         * nada sobe (só o dono cria e apaga dias). Dia que nunca chegou ao
         * servidor sai; o que já estava lá volta a `synced`, e os gastos que
         * saíram junto com ele (mesmo `deletadoEm`) voltam, com o valor de volta
         * ao total. A releitura do fim acerta o resto.
         */
        private suspend fun desfazerDia(dia: DiaSoftex, etapa: String) {
            if (dia.backendId == null) {
                descartarDia(dia.id, etapa)
            } else {
                gravar(etapa) {
                    val atual = diaDao.buscar(dia.id, userId) ?: return@gravar
                    val apagadoEm = atual.deletadoEm
                    if (apagadoEm != null) {
                        var devolver = BigDecimal.ZERO
                        for (gasto in gastoDao.listarDoDia(atual.id, userId)) {
                            if (gasto.deletadoEm != apagadoEm) continue
                            val vivo = gasto.copy(deletadoEm = null)
                            gastoDao.atualizar(if (gasto.backendId != null) vivo.com(EstadoSync.sucesso()) else vivo, userId)
                            devolver += gasto.valor
                        }
                        if (devolver.signum() != 0) {
                            cicloDao.buscar(atual.cicloId, userId)?.let { c ->
                                cicloDao.atualizar(c.copy(gastoTotal = c.gastoTotal + devolver), userId)
                            }
                        }
                    }
                    diaDao.atualizar(atual.copy(deletadoEm = null).com(EstadoSync.sucesso()), userId)
                }
            }
            registrarSemPermissao(dia.cicloId)
            registrar("$etapa: dia de viagem de convidado, alteração desfeita sem requisição")
        }

        /**
         * 403 [ClasseDoErro.SemPermissao] num gasto de viagem de convidado: sem
         * falha e sem backoff. O gasto que nunca subiu sai do aparelho; o que já
         * estava no servidor volta a `synced` (a exclusão é desfeita, com o valor
         * de volta ao total) e a releitura do fim traz os dados do servidor.
         */
        private suspend fun desfazerGasto(gasto: GastosDia, cicloId: UUID, etapa: String) {
            gastosEnviadosAguardandoNota -= gasto.id
            if (gasto.backendId == null) {
                descartarGasto(gasto.id, etapa)
            } else {
                gravar(etapa) {
                    val atual = gastoDao.buscar(gasto.id, userId) ?: return@gravar
                    if (atual.deletadoEm != null) {
                        cicloDao.buscar(cicloId, userId)?.let { c ->
                            cicloDao.atualizar(c.copy(gastoTotal = c.gastoTotal + atual.valor), userId)
                        }
                    }
                    gastoDao.atualizar(atual.copy(deletadoEm = null).com(EstadoSync.sucesso()), userId)
                }
            }
            registrarSemPermissao(cicloId)
            registrar("$etapa: 403 em viagem de convidado, alteração desfeita")
        }

        /**
         * Depois de um 404 da API num item da viagem [ciclo]. Na viagem do dono
         * (ou sem viagem) nada muda: [Participacao.Participa], e o chamador segue
         * a regra de sempre. Na de convidado, o `GET /ciclos/{id}` confere: 404
         * também = a conta não participa mais, e a viagem sai do aparelho
         * ([sairDaViagem]); 2xx = só o item sumiu (o outro participante o
         * apagou), regra de sempre; outro erro = não dá para saber agora.
         */
        private suspend fun conferirParticipacao(ciclo: CicloSoftex?): Participacao {
            if (ciclo == null || !ciclo.ehConvidado) return Participacao.Participa
            val backendId = ciclo.backendId ?: return Participacao.Participa
            if (!mesmoUsuario()) return Participacao.UsuarioTrocou
            val resultado = chamar(AlvoDoEnvio.Item(ciclo.id)) { api.getCiclo(backendId) }
            if (!mesmoUsuario()) return Participacao.UsuarioTrocou
            return when (resultado) {
                is Resultado.Ok -> Participacao.Participa
                is Resultado.Erro ->
                    if (classificar(resultado.erro) == ClasseDoErro.NaoEncontrado) {
                        sairDaViagem(ciclo.id)
                        Participacao.Saiu
                    } else {
                        Participacao.Incerta(resultado.erro)
                    }
            }
        }

        /** A conta não participa mais: a viagem sai com dias e gastos, e a tela avisa uma vez. */
        private suspend fun sairDaViagem(cicloId: UUID) {
            viagensQueSairam += cicloId
            viagensParaReler -= cicloId
            val aviso = try {
                SaidaDaViagem.remover(banco, cicloId, userId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                registrar("sairDaViagem: falha ao salvar (${e.javaClass.simpleName})")
                null
            }
            if (aviso == null) return
            registrar("sync: a conta não participa mais de uma viagem; ${aviso.gastosNaoEnviados} gasto(s) não enviado(s) descartado(s)")
            avisos?.publicar(aviso)
        }

        /** A conferência do 404 não respondeu: o item espera (429) ou entra no backoff, como uma falha comum. */
        private suspend fun marcarConferenciaIncerta(erro: Exception, marcar: MarcarEstado) {
            if (deveEsperarSemFalhar(erro)) {
                marcar("conferirParticipacao-limite") { EstadoSync.aguardandoLimite(it, agora) }
            } else {
                val texto = mensagem(erro)
                marcar("conferirParticipacao-catch") { falha(it, texto) }
            }
        }

        /** O fim do `sync`: o aviso de "sem permissão" (uma vez) e a releitura das viagens desfeitas. */
        suspend fun concluirViagensCompartilhadas() {
            if (usuarioTrocou) return
            if (houveSemPermissao) avisos?.publicar(AvisoDaViagem.SemPermissao)
            for (id in viagensParaReler) {
                if (!mesmoUsuario()) break
                try {
                    relerViagem(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Sem rede agora: a viagem já está como o servidor a mandou da última vez; a próxima abertura relê.
                    registrar("sync: releitura da viagem desfeita falhou (${e.javaClass.simpleName})")
                }
            }
        }

        // endregion

        // region Viagens

        suspend fun syncCiclos() {
            if (deveParar) return
            val ciclos = cicloDao.listarParaEnviar(userId).filter { deveTentar(it.proximaTentativaEm) }
            registrar("syncCiclos: ${ciclos.size} viagem(ns) pendente(s)")

            for (ciclo in ciclos) {
                if (deveParar) break
                // Convidado nunca manda o PUT da viagem (só o dono a edita).
                if (ciclo.ehConvidado) {
                    desfazerCiclo(ciclo.id, "syncCiclos-convidado")
                    continue
                }
                if (ciclo.backendId != null) {
                    sincronizarEdicaoCiclo(ciclo, ciclo.backendId)
                    continue
                }
                if (ciclo.id in aguardandoAssinatura) continue

                val foto = FotoCiclo(ciclo)
                val pedido = pedidoDeCriacao(ciclo)
                if (!mesmoUsuario()) break
                // Resposta sem `id` é falha comum, como no gasto. DIVERGÊNCIA PROPOSITAL
                // do iOS (que grava `synced` com `backendId` nulo): a viagem ficaria
                // marcada como enviada e os dias dela nunca subiriam, sem aviso.
                val resultado = chamar(AlvoDoEnvio.Item(ciclo.id)) {
                    api.postCiclo(pedido).also { if (it.id == null) throw RespostaSemId("Resposta do servidor sem id da viagem") }
                }
                when (resultado) {
                    is Resultado.Ok -> {
                        if (!mesmoUsuario()) break
                        val resposta = resultado.valor
                        // Deduplicado pelo `client_id`: um POST anterior chegou ao servidor
                        // (a resposta se perdeu) e a viagem foi editada depois. O servidor
                        // devolve a de antes e não aplica o pedido: o PUT da passada seguinte
                        // leva os campos novos.
                        val servidorTemOPedido = respostaBateComOPedido(resposta, pedido)
                        gravarCiclo(ciclo.id, "syncCiclos") { atual ->
                            // O `gastoTotal` local fica: o servidor ainda não tem os gastos
                            // desta viagem (só sobem com este `backendId`); copiar o 0 da
                            // resposta apagaria do total os gastos feitos sem internet.
                            val comId = atual.copy(backendId = resposta.id)
                            val igual = servidorTemOPedido && FotoCiclo(atual) == foto
                            comId.com(if (igual) EstadoSync.sucesso() else marcarMudou())
                        }
                        registrar("syncCiclos: POST ok, backendId=${resposta.id}")
                    }
                    is Resultado.Erro -> {
                        val erro = resultado.erro
                        if (!mesmoUsuario()) break
                        if (classificar(erro) == ClasseDoErro.AssinaturaNecessaria) {
                            // Sem assinatura: espera na fila (sem backoff, sem descarte, sem
                            // logout). Dias e gastos esperam o `backendId` da viagem.
                            aguardandoAssinatura += ciclo.id
                            gravarCiclo(ciclo.id, "syncCiclos-assinatura") { it.com(EstadoSync.aguardandoAssinatura(it.estadoSync)) }
                            registrar("syncCiclos: POST recusado, assinatura necessária")
                            continue
                        }
                        if (deveEsperarSemFalhar(erro)) {
                            gravarCiclo(ciclo.id, "syncCiclos-limite") { it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora)) }
                            break
                        }
                        gravarCiclo(ciclo.id, "syncCiclos-catch") { it.com(falha(it.estadoSync, mensagem(erro))) }
                        registrar("syncCiclos: POST falhou (${erro.javaClass.simpleName})")
                    }
                }
            }
        }

        /** PUT da viagem já no servidor. Não envia a lista de dias (T3). */
        private suspend fun sincronizarEdicaoCiclo(ciclo: CicloSoftex, backendId: Long) {
            val foto = FotoCiclo(ciclo)
            val pedido = CicloUpdateRequest(
                titulo = LimiteTexto.titulo(ciclo.titulo),
                valorTotal = ciclo.valorTotal,
                diaria = ciclo.diaria,
                periodo = ciclo.periodo,
                moeda = ciclo.moeda,
            )
            if (!mesmoUsuario()) return
            when (val resultado = chamar(AlvoDoEnvio.Item(ciclo.id)) { api.putCiclo(backendId, pedido) }) {
                is Resultado.Ok -> {
                    if (!mesmoUsuario()) return
                    val resposta = resultado.valor
                    gravarCiclo(ciclo.id, "sincronizarEdicaoCiclo") { atual ->
                        val comResposta = if (FotoCiclo(atual) == foto) {
                            atual.copy(
                                titulo = resposta.titulo,
                                valorTotal = resposta.valorTotal,
                                periodo = resposta.periodo,
                                diaria = resposta.diaria,
                            ).com(EstadoSync.sucesso())
                        } else {
                            // Editada durante o envio: os campos locais são os novos.
                            atual.com(marcarMudou())
                        }
                        // `receberGastoTotalDoServidor`: dia ou gasto ainda não enviado
                        // (ou exclusão que não subiu) faz o total local, que já conta, ficar.
                        if (cicloDao.contarAlteracoesNaViagem(atual.id, userId) == 0) {
                            comResposta.copy(gastoTotal = resposta.gastoTotal)
                        } else {
                            comResposta
                        }
                    }
                }
                is Resultado.Erro -> {
                    val erro = resultado.erro
                    if (!mesmoUsuario()) return
                    if (deveEsperarSemFalhar(erro)) {
                        gravarCiclo(ciclo.id, "sincronizarEdicaoCiclo-limite") {
                            it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora))
                        }
                        return
                    }
                    if (classificar(erro) == ClasseDoErro.NaoEncontrado) {
                        // A viagem foi apagada em outro aparelho: sai do aparelho com os dias e os gastos, sem outra requisição.
                        descartarCiclo(ciclo.id, "sincronizarEdicaoCiclo-404")
                        return
                    }
                    gravarCiclo(ciclo.id, "sincronizarEdicaoCiclo-catch") { it.com(falha(it.estadoSync, mensagem(erro))) }
                }
            }
        }

        // endregion

        // region Dias

        suspend fun syncDias() {
            if (deveParar) return
            val pendentes = diaDao.listarParaEnviar(userId).filter { deveTentar(it.dia.proximaTentativaEm) }

            // Convidado nunca manda o POST do dia (só o dono cria e apaga dias): a alteração é desfeita.
            val ehDeConvidado = HashMap<UUID, Boolean>()
            val (deConvidado, dias) = pendentes.partition { item ->
                ehDeConvidado.getOrPut(item.dia.cicloId) { cicloDao.buscar(item.dia.cicloId, userId)?.ehConvidado == true }
            }
            for (item in deConvidado) desfazerDia(item.dia, "syncDias-convidado")

            // Um pedido por viagem, em partes de MAX_DIAS_POR_LOTE. Dia cuja viagem
            // ainda não tem `backendId` espera a passada seguinte.
            val porCiclo = LinkedHashMap<Long, MutableList<DiaSoftex>>()
            for (item in dias) {
                val cicloBackendId = item.cicloBackendId ?: continue
                porCiclo.getOrPut(cicloBackendId) { mutableListOf() }.add(item.dia)
            }
            registrar("syncDias: ${dias.size} dia(s) pendente(s) em ${porCiclo.size} viagem(ns)")

            for ((cicloBackendId, lote) in porCiclo) {
                if (deveParar) break
                for (parte in lote.chunked(MAX_DIAS_POR_LOTE)) {
                    if (deveParar) break
                    enviarDiasEmLote(parte, cicloBackendId)
                }
            }
        }

        /** O que foi enviado de cada dia, antes da chamada. */
        private inner class EnvioDeDia(dia: DiaSoftex) {
            val id: UUID = dia.id
            val clientId: String = dia.clientId
            val foto = FotoDia(dia)
            val saldoEnviado: BigDecimal = dia.saldo

            /** Reenvio de um dia que já tinha `backendId`: o saldo devolvido não conta os
             *  gastos locais que ainda não subiram, então o local fica. */
            val tinhaBackendId: Boolean = dia.backendId != null
        }

        /**
         * Um `POST .../dias/lote` com até [MAX_DIAS_POR_LOTE] dias da mesma
         * viagem. Cada dia da resposta casa pelo `client_id`, nunca pela
         * posição: o que não voltou falha sozinho.
         */
        private suspend fun enviarDiasEmLote(dias: List<DiaSoftex>, cicloBackendId: Long) {
            val envios = dias.map { EnvioDeDia(it) }
            val pedidos = dias.map { DiaLoteRequest.de(it.clientId, it.data) }
            if (!mesmoUsuario()) return
            val alvo = AlvoDoEnvio.LoteDias(cicloBackendId, envios.map { it.id })
            when (val resultado = chamar(alvo) { api.postDiasLote(cicloBackendId, pedidos) }) {
                is Resultado.Ok -> {
                    if (!mesmoUsuario()) return
                    val porClientId = resultado.valor.filter { it.clientId != null }.associateBy { it.clientId }
                    for (envio in envios) {
                        val remoto = porClientId[envio.clientId]
                        if (remoto == null) {
                            gravarDia(envio.id, "syncDias-ausente") { it.com(falha(it.estadoSync, ERRO_DIA_AUSENTE)) }
                            continue
                        }
                        val dataRemota = remoto.dataDoDia()
                        gravarDia(envio.id, "syncDias") { atual ->
                            // A foto compara o que o usuário tem agora com o que foi enviado,
                            // ANTES de aplicar a resposta: se a data do servidor diferir da
                            // guardada (servidor antigo, sem `data_local`), trocá-la antes
                            // marcaria "mudou" num dia que ninguém tocou e o lote subiria
                            // duas vezes. As duas são datas de calendário (LocalDate).
                            val mesmaFoto = FotoDia(atual) == envio.foto
                            val mexeuNoSaldo = atual.saldo.compareTo(envio.saldoEnviado) != 0
                            var novo = atual.copy(backendId = remoto.id)
                            // O saldo do servidor só entra na criação (ele pode ajustar o
                            // inicial) e se o usuário não mexeu no saldo durante o envio.
                            if (!mexeuNoSaldo && !envio.tinhaBackendId) novo = novo.copy(saldo = remoto.saldo)
                            // A data do servidor manda, se o usuário não mexeu nela no meio.
                            if (atual.data == envio.foto.data) novo = novo.copy(data = dataRemota)
                            novo.com(if (mesmaFoto && !mexeuNoSaldo) EstadoSync.sucesso() else marcarMudou())
                        }
                    }
                }
                is Resultado.Erro -> {
                    val erro = resultado.erro
                    if (!mesmoUsuario()) return
                    if (deveEsperarSemFalhar(erro)) {
                        envios.forEach { envio ->
                            gravarDia(envio.id, "syncDias-limite") { it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora)) }
                        }
                        return
                    }
                    if (classificar(erro) == ClasseDoErro.NaoEncontrado) {
                        // A viagem foi apagada em outro aparelho: os dias do lote (com os
                        // gastos) saem do aparelho, sem outra requisição.
                        envios.forEach { descartarDia(it.id, "syncDias-404") }
                        return
                    }
                    // Erro do pedido inteiro: o lote todo entra no backoff.
                    val texto = mensagem(erro)
                    envios.forEach { envio -> gravarDia(envio.id, "syncDias-catch") { it.com(falha(it.estadoSync, texto)) } }
                }
            }
        }

        // endregion

        // region Gastos

        /**
         * O gasto já subiu com estes dados e só a nota falta: o `syncComprovantes`
         * cuida dela, no ritmo do backoff. Mudou no aparelho? Sai da lista e é reenviado.
         */
        private fun jaEnviadoSemMudanca(gasto: GastosDia): Boolean {
            val enviado = gastosEnviadosAguardandoNota[gasto.id] ?: return false
            if (gasto.backendId != null && enviado == FotoGasto(gasto)) return true
            gastosEnviadosAguardandoNota -= gasto.id
            return false
        }

        suspend fun syncGastos() {
            if (deveParar) return
            val gastos = gastoDao.listarParaEnviar(userId)
                // Gasto parado (P4) nunca entra, nem com `forcar`: o prazo nulo dele quer dizer "tentar já".
                .filter { !it.gasto.parou && deveTentar(it.gasto.proximaTentativaEm) && it.gasto.id !in esperandoComprovante }
                .filterNot { jaEnviadoSemMudanca(it.gasto) }
            registrar("syncGastos: ${gastos.size} gasto(s) pendente(s)")

            for (item in gastos) {
                if (deveParar) break
                // Gasto cujo dia ainda não tem `backendId` espera a passada seguinte.
                val diaBackendId = item.diaBackendId ?: continue
                val gasto = item.gasto
                if (gastoSaiuComAViagem(gasto.id)) continue
                val foto = FotoGasto(gasto)
                if (!mesmoUsuario()) break
                val resultado = chamar(AlvoDoEnvio.Item(gasto.id)) {
                    val backendId = gasto.backendId
                    if (backendId != null) {
                        api.putGasto(
                            backendId,
                            GastoUpdateRequest(
                                titulo = LimiteTexto.titulo(gasto.titulo),
                                valor = gasto.valor,
                                categoria = gasto.categoria.valorServidor,
                                diaId = diaBackendId,
                                // Sempre os três, mesmo nulos (gasto em reais): o corpo leva `null`.
                                moedaOriginal = gasto.moedaOriginal,
                                valorOriginal = gasto.valorOriginal,
                                cotacao = gasto.cotacao,
                                // `pago_por` só se a pessoa mexeu: sem a chave, o servidor mantém a marca.
                                pagoPor = gasto.pagoPor,
                                incluirPagoPor = gasto.pagoPorMexido,
                            ),
                        )
                    } else {
                        api.postGasto(pedidoDeCriacao(gasto, diaBackendId))
                            .also { if (it.id == null) throw RespostaSemId("Resposta do servidor sem id do gasto") }
                    }
                }
                when (resultado) {
                    is Resultado.Ok -> {
                        if (!mesmoUsuario()) break
                        val resposta = resultado.valor
                        gravarGasto(gasto.id, "syncGastos") { atual ->
                            // Grava sempre o `backendId`, mesmo se mudou: senão o POST se repetiria.
                            val comResposta = atual
                                .copy(backendId = resposta.id ?: atual.backendId, comprovanteUrl = resposta.comprovanteUrl)
                                .copiarOpenFinance(resposta)
                                .copiarLancadoPor(resposta)
                            val mudou = FotoGasto(atual) != foto
                            // POST repetido (mesmo `client_id`) devolve o gasto já gravado sem trocar
                            // a marca: se ela não é a enviada, o gasto fica pendente e a marca sobe por PUT.
                            val marcaNaoFicou = gasto.backendId == null && gasto.pagoPorMexido && resposta.pagoPor != gasto.pagoPor
                            if (mudou || marcaNaoFicou) {
                                concluirGasto(comResposta, mudou = true)
                            } else if (gasto.pagoPorMexido) {
                                // A marca enviada chegou: o próximo PUT só a leva se a pessoa mexer de novo.
                                concluirGasto(comResposta.copy(pagoPorMexido = false), mudou = false)
                            } else {
                                // Sem mexer, a chave não foi: a resposta traz a marca que o servidor
                                // manteve (inclusive a de outro aparelho), e o gasto fica com ela.
                                concluirGasto(comResposta.copy(pagoPor = resposta.pagoPor), mudou = false)
                            }
                        }
                    }
                    is Resultado.Erro -> {
                        val erro = resultado.erro
                        if (!mesmoUsuario()) break
                        if (deveEsperarSemFalhar(erro)) {
                            gravarGasto(gasto.id, "syncGastos-limite") { it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora)) }
                            break
                        }
                        val ciclo = cicloDoDia(gasto.diaId)
                        if (ciclo != null && semPermissao(erro, ciclo)) {
                            desfazerGasto(gasto, ciclo.id, "syncGastos-sem-permissao")
                            continue
                        }
                        // No POST o 404 confirma o dia apagado. No PUT ele pode ser do dia de
                        // destino ou do próprio gasto: vira falha com o marcador, e a leitura
                        // completa da viagem confirma se o gasto sumiu do servidor. Na viagem
                        // de convidado, antes confere se a conta ainda participa dela.
                        if (classificar(erro) == ClasseDoErro.NaoEncontrado) {
                            val marcar: MarcarEstado = { etapa, alterar ->
                                gravarGasto(gasto.id, etapa) { atual -> alterar(atual.estadoSync)?.let { atual.com(it) } }
                            }
                            when (val participacao = conferirParticipacao(ciclo)) {
                                Participacao.Saiu -> continue
                                Participacao.UsuarioTrocou -> break
                                is Participacao.Incerta -> {
                                    marcarConferenciaIncerta(participacao.erro, marcar)
                                    continue
                                }
                                Participacao.Participa -> Unit
                            }
                            if (gasto.backendId == null) {
                                descartarGasto(gasto.id, "syncGastos-404")
                            } else {
                                gravarGasto(gasto.id, "syncGastos-catch") { it.com(falha(it.estadoSync, ERRO_GASTO_NAO_ENCONTRADO)) }
                            }
                        } else {
                            // Editado durante o pedido recusado: o conteúdo novo ainda não foi
                            // tentado, então a falha é comum (não para).
                            val conteudo = PoliticaDeReenvio.ehErroDeConteudo(erro)
                            gravarGasto(gasto.id, "syncGastos-catch") {
                                it.com(falha(it.estadoSync, mensagem(erro), conteudo && FotoGasto(it) == foto))
                            }
                        }
                    }
                }
            }
        }

        // endregion

        // region Comprovantes (o encaixe da fase 5, §4.8)

        suspend fun syncComprovantes() {
            if (deveParar) return
            val gastos = gastoDao.listarComprovantesParaEnviar(userId)
                .filter { !it.gasto.parou && deveTentar(it.gasto.proximaTentativaEm) }
            for (item in gastos) {
                if (deveParar) break
                val gasto = item.gasto
                val backendId = gasto.backendId ?: continue
                if (gastoSaiuComAViagem(gasto.id)) continue
                val foto = FotoGasto(gasto)
                val resultado = chamar(AlvoDoEnvio.Item(gasto.id), houveRequisicao = { it }) {
                    envioDeComprovante.sincronizar(gasto, backendId, foto, this)
                }
                if (resultado is Resultado.Erro) {
                    val erro = resultado.erro
                    if (!mesmoUsuario()) break
                    if (deveEsperarSemFalhar(erro)) {
                        gravarGasto(gasto.id, "syncComprovantes-limite") { it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora)) }
                        break
                    }
                    if (erro is NotaIndisponivelAgora) {
                        // Keystore ocupado: a nota pode estar boa. Espera 60 s sem contar
                        // tentativa e sem erro (o `aguardandoDesbloqueio` do iPhone), e a
                        // rodada segue com os outros gastos.
                        gravarGasto(gasto.id, "syncComprovantes-indisponivel") {
                            it.com(EstadoSync.aguardandoLimite(it.estadoSync, agora))
                        }
                        registrar("syncComprovantes: nota indisponível agora, espera 60 s")
                        continue
                    }
                    // 413 da nota (grande demais) também é erro de conteúdo: a 3ª falha para o gasto.
                    val conteudo = PoliticaDeReenvio.ehErroDeConteudo(erro)
                    gravarGasto(gasto.id, "syncComprovantes-catch") {
                        it.com(falha(it.estadoSync, mensagem(erro), conteudo && FotoGasto(it) == foto))
                    }
                }
            }
        }

        // endregion

        // region Exclusões

        /**
         * `DELETE` dos itens apagados no aparelho: gastos, depois dias, depois
         * viagens (filhos antes dos pais). Filho de pai apagado não manda
         * `DELETE` próprio: o servidor apaga em cascata, e ele conclui junto no
         * encerramento (no fim).
         */
        suspend fun syncDeletions() {
            if (deveParar) return
            val gastosApagados = gastoDao.listarApagadosNaoConcluidos(userId)

            val gastos = gastoDao.listarApagadosParaEnviar(userId)
                .filter { !it.gasto.parou && deveTentar(it.gasto.proximaTentativaEm) }
            registrar("syncDeletions: ${gastos.size} gasto(s) para apagar")
            for (item in gastos) {
                if (deveParar) break
                val id = item.gasto.id
                if (gastoSaiuComAViagem(id)) continue
                val marcar: MarcarEstado = { etapa, alterar ->
                    gravarGasto(id, etapa) { atual -> alterar(atual.estadoSync)?.let { atual.com(it) } }
                }
                val backendId = item.gasto.backendId
                    ?: resolverSemBackendId(recuperarBackendId(item), "gasto", marcar)?.also { novoId ->
                        gravarGasto(id, "syncDeletions-gasto-id") { it.copy(backendId = novoId) }
                    }
                    ?: continue
                val ciclo = cicloDoDia(item.gasto.diaId)
                val desfazer: suspend () -> Unit = {
                    if (ciclo != null) desfazerGasto(item.gasto.copy(backendId = backendId), ciclo.id, "syncDeletions-sem-permissao")
                }
                if (!apagarNoServidor(AlvoDoEnvio.Item(id), { api.deleteGasto(backendId) }, marcar, ciclo, desfazer)) break
            }

            val diasApagados = diaDao.listarApagadosNaoConcluidos(userId)
            val dias = diaDao.listarApagadosParaEnviar(userId).filter { deveTentar(it.dia.proximaTentativaEm) }
            registrar("syncDeletions: ${dias.size} dia(s) para apagar")
            for (item in dias) {
                if (deveParar) break
                val id = item.dia.id
                // Convidado nunca manda o DELETE do dia: a exclusão é desfeita.
                if (cicloDao.buscar(item.dia.cicloId, userId)?.ehConvidado == true) {
                    desfazerDia(item.dia, "syncDeletions-dia-convidado")
                    continue
                }
                val marcar: MarcarEstado = { etapa, alterar ->
                    gravarDia(id, etapa) { atual -> alterar(atual.estadoSync)?.let { atual.com(it) } }
                }
                val backendId = item.dia.backendId
                    ?: resolverSemBackendId(recuperarBackendId(item), "dia", marcar)?.also { novoId ->
                        gravarDia(id, "syncDeletions-dia-id") { it.copy(backendId = novoId) }
                    }
                    ?: continue
                if (!apagarNoServidor(AlvoDoEnvio.Item(id), { api.deleteDia(backendId) }, marcar)) break
            }

            val ciclos = cicloDao.listarApagadasParaEnviar(userId).filter { deveTentar(it.proximaTentativaEm) }
            registrar("syncDeletions: ${ciclos.size} viagem(ns) para apagar")
            for (ciclo in ciclos) {
                if (deveParar) break
                val id = ciclo.id
                // Convidado nunca manda o DELETE da viagem: a exclusão é desfeita.
                if (ciclo.ehConvidado) {
                    desfazerCiclo(id, "syncDeletions-viagem-convidado")
                    continue
                }
                val marcar: MarcarEstado = { etapa, alterar ->
                    gravarCiclo(id, etapa) { atual -> alterar(atual.estadoSync)?.let { atual.com(it) } }
                }
                val backendId = ciclo.backendId
                    ?: resolverSemBackendId(recuperarBackendId(ciclo), "viagem", marcar)?.also { novoId ->
                        gravarCiclo(id, "syncDeletions-viagem-id") { it.copy(backendId = novoId) }
                    }
                    ?: continue
                if (!apagarNoServidor(AlvoDoEnvio.Item(id), { api.deleteCiclo(backendId) }, marcar)) break
            }

            // DIVERGÊNCIA PROPOSITAL do iOS (que encerra mesmo depois da troca):
            // com outra conta logada (ou a troca já vista), sai sem escrever nada.
            // A cascata é refeita no próximo sync da conta certa.
            if (!mesmoUsuario()) return
            encerrarCascata(diasApagados, gastosApagados)
        }

        /**
         * Manda o `DELETE` e marca o resultado com [marcar]. 404 da API conta
         * como sucesso (o item já não está lá) — na viagem de convidado ([ciclo]),
         * depois de conferir que a conta ainda participa dela. 403 de convidado
         * chama [desfazer] (sem falha e sem backoff). Devolve `false` se o
         * usuário trocou (o laço para sem marcar nada).
         */
        private suspend fun apagarNoServidor(
            alvo: AlvoDoEnvio,
            chamada: suspend () -> Unit,
            marcar: MarcarEstado,
            ciclo: CicloSoftex? = null,
            desfazer: (suspend () -> Unit)? = null,
        ): Boolean {
            if (!mesmoUsuario()) return false
            val resultado = chamar(alvo) { chamada() }
            if (resultado is Resultado.Erro) {
                val erro = resultado.erro
                if (!mesmoUsuario()) return false
                if (deveEsperarSemFalhar(erro)) {
                    marcar("syncDeletions-limite") { EstadoSync.aguardandoLimite(it, agora) }
                    return true
                }
                if (desfazer != null && semPermissao(erro, ciclo)) {
                    desfazer()
                    return true
                }
                if (classificar(erro) != ClasseDoErro.NaoEncontrado) {
                    val texto = mensagem(erro)
                    marcar("syncDeletions-catch") { falha(it, texto) }
                    return true
                }
                when (val participacao = conferirParticipacao(ciclo)) {
                    Participacao.Saiu -> return true
                    Participacao.UsuarioTrocou -> return false
                    is Participacao.Incerta -> {
                        marcarConferenciaIncerta(participacao.erro, marcar)
                        return true
                    }
                    Participacao.Participa -> Unit
                }
            }
            // O 404 engolido também passa por aqui: com outra conta logada ele não prova nada.
            if (!mesmoUsuario()) return false
            marcar("syncDeletions") { EstadoSync.sucesso() }
            return true
        }

        /**
         * O que fazer com a [recuperacao] de um item apagado sem `backendId`.
         * Devolve o id encontrado (segue para o `DELETE`) ou `null` (o item já
         * foi resolvido aqui, ou o usuário trocou).
         */
        private suspend fun resolverSemBackendId(recuperacao: Recuperacao, tipo: String, marcar: MarcarEstado): Long? {
            when (recuperacao) {
                is Recuperacao.Encontrado -> return recuperacao.id
                // Nunca chegou ao servidor (ou o pai não existe lá): conclui só no aparelho.
                Recuperacao.NaoExiste -> marcar("syncDeletions-$tipo-local") { EstadoSync.sucesso() }
                Recuperacao.AguardandoLimite -> marcar("syncDeletions-$tipo-limite") { EstadoSync.aguardandoLimite(it, agora) }
                is Recuperacao.Falhou -> marcar("syncDeletions-$tipo-recuperacao") { falha(it, recuperacao.erro) }
                // O freio está ligado: o laço sai na volta seguinte, sem marcar nada.
                Recuperacao.UsuarioTrocou -> Unit
            }
            return null
        }

        /**
         * Encerramento da cascata: o pai apagado e `synced` já saiu do servidor
         * (DELETE com sucesso ou 404 da API, ou nunca existiu lá) e levou os
         * filhos — eles concluem sem `DELETE` próprio. Se o `DELETE` do pai
         * falhou, os filhos ficam e saem junto na próxima vez. Dias antes dos
         * gastos: um dia recém-concluído pela viagem já leva os gastos dele.
         */
        private suspend fun encerrarCascata(diasApagados: List<UUID>, gastosApagados: List<UUID>) {
            for (id in diasApagados) {
                gravarDia(id, "syncDeletions-cascata-dia") { dia ->
                    val ciclo = cicloDao.buscar(dia.cicloId, userId)
                    val viagemConcluida = ciclo != null && ciclo.deletadoEm != null && ciclo.syncStatus == SyncStatus.SYNCED
                    if (dia.syncStatus != SyncStatus.SYNCED && viagemConcluida) dia.com(EstadoSync.sucesso()) else null
                }
            }
            for (id in gastosApagados) {
                gravarGasto(id, "syncDeletions-cascata-gasto") { gasto ->
                    val dia = diaDao.buscar(gasto.diaId, userId)
                    val ciclo = dia?.let { cicloDao.buscar(it.cicloId, userId) }
                    val diaConcluido = dia != null && dia.deletadoEm != null && dia.syncStatus == SyncStatus.SYNCED
                    val viagemConcluida = ciclo != null && ciclo.deletadoEm != null && ciclo.syncStatus == SyncStatus.SYNCED
                    if (gasto.syncStatus != SyncStatus.SYNCED && (diaConcluido || viagemConcluida)) {
                        gasto.com(EstadoSync.sucesso())
                    } else {
                        null
                    }
                }
            }
        }

        // endregion

        // region Recuperar o backendId de item apagado (T7, §4.6)

        /** Repete o POST do gasto com o mesmo `client_id` só para descobrir o `backendId`. */
        private suspend fun recuperarBackendId(item: GastoParaEnviar): Recuperacao {
            val gasto = item.gasto
            // Sem dia no servidor o gasto nunca pôde subir (o syncGastos espera o dia).
            val diaBackendId = item.diaBackendId
            if (!gasto.podeTerSidoCriadoNoServidor || diaBackendId == null) return Recuperacao.NaoExiste
            val pedido = pedidoDeCriacao(gasto, diaBackendId)
            return recuperar(AlvoDoEnvio.Item(gasto.id), "Resposta do servidor sem id do gasto") { api.postGasto(pedido).id }
        }

        /**
         * POST do lote com 1 dia (deduplica por `client_id`); o PUT em lote nunca
         * é usado. O id vem do item com o `client_id` deste dia, nunca da
         * posição: com o id de outro dia, o `DELETE` apagaria o dia errado.
         * Resposta sem esse `client_id` é falha (backoff), sem gravar id.
         */
        private suspend fun recuperarBackendId(item: DiaParaEnviar): Recuperacao {
            val dia = item.dia
            val cicloBackendId = item.cicloBackendId
            if (!dia.podeTerSidoCriadoNoServidor || cicloBackendId == null) return Recuperacao.NaoExiste
            val pedido = listOf(DiaLoteRequest.de(dia.clientId, dia.data))
            return recuperar(AlvoDoEnvio.Item(dia.id), ERRO_DIA_AUSENTE) {
                api.postDiasLote(cicloBackendId, pedido).firstOrNull { it.clientId == dia.clientId }?.id
            }
        }

        private suspend fun recuperarBackendId(ciclo: CicloSoftex): Recuperacao {
            if (!ciclo.podeTerSidoCriadoNoServidor) return Recuperacao.NaoExiste
            val pedido = pedidoDeCriacao(ciclo)
            return recuperar(AlvoDoEnvio.Item(ciclo.id), "Resposta do servidor sem id da viagem") { api.postCiclo(pedido).id }
        }

        /** O POST de recuperação conta no freio com o mesmo [alvo] do `DELETE` que vem depois. */
        private suspend fun recuperar(alvo: AlvoDoEnvio, semId: String, post: suspend () -> Long?): Recuperacao {
            if (!mesmoUsuario()) return Recuperacao.UsuarioTrocou
            val resultado = chamar(alvo) { post() }
            if (!mesmoUsuario()) return Recuperacao.UsuarioTrocou
            return when (resultado) {
                is Resultado.Ok -> resultado.valor?.let { Recuperacao.Encontrado(it) } ?: Recuperacao.Falhou(semId)
                is Resultado.Erro -> recuperacaoDoErro(resultado.erro)
            }
        }

        /** 404 da API (o pai não existe lá) e 403 de assinatura (o `client_id` não existe lá): não existe. */
        private fun recuperacaoDoErro(erro: Exception): Recuperacao = when (val classe = classificar(erro)) {
            ClasseDoErro.NaoEncontrado, ClasseDoErro.AssinaturaNecessaria -> Recuperacao.NaoExiste
            ClasseDoErro.LimitePorMinuto -> {
                limiteAtingido = true
                Recuperacao.AguardandoLimite
            }
            // O outro 403 não diz se o item existe lá: falha comum, como antes.
            ClasseDoErro.SemPermissao -> Recuperacao.Falhou(mensagem(erro))
            is ClasseDoErro.Falha -> Recuperacao.Falhou(classe.mensagem)
        }

        // endregion
    }

    /** Resultado de procurar no servidor um item apagado no aparelho sem `backendId`. */
    private sealed interface Recuperacao {
        /** O servidor tem o item: este é o id do `DELETE`. */
        class Encontrado(val id: Long) : Recuperacao

        /** O item não pode estar no servidor: basta concluir no aparelho. */
        data object NaoExiste : Recuperacao

        /** 429 por minuto: espera 60 s, sem falha. */
        data object AguardandoLimite : Recuperacao

        /** Não deu para saber agora: backoff. */
        class Falhou(val erro: String) : Recuperacao

        /** Outra conta entrou: nada é marcado. */
        data object UsuarioTrocou : Recuperacao
    }

    /** O que o `GET /ciclos/{id}` disse depois de um 404 numa viagem de convidado. */
    private sealed interface Participacao {
        /** Viagem do dono, ou a conta ainda participa: o 404 é só do item (regra de sempre). */
        data object Participa : Participacao

        /** A conta não participa mais: a viagem já saiu do aparelho. */
        data object Saiu : Participacao

        /** Outra conta entrou: nada é marcado. */
        data object UsuarioTrocou : Participacao

        /** A conferência falhou (rede, 5xx, 429): o item espera. */
        class Incerta(val erro: Exception) : Participacao
    }

    private sealed interface Resultado<out T> {
        class Ok<T>(val valor: T) : Resultado<T>
        class Erro(val erro: Exception) : Resultado<Nothing>
    }

    /** A resposta do POST veio sem `id`: falha comum (o `URLError(.cannotParseResponse)` do iOS). */
    private class RespostaSemId(mensagem: String) : Exception(mensagem)

    /** Faz a chamada e devolve o resultado ou o erro; cancelamento sobe. */
    private suspend fun <T> executarChamada(chamada: suspend () -> T): Resultado<T> = try {
        Resultado.Ok(chamada())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Resultado.Erro(e)
    }

    companion object {
        private const val TAG = "SyncEngine"

        /** Passadas por `sync` (§4.1). */
        const val MAX_PASSADAS = 5

        /** Teto do `POST .../dias/lote` por pedido; acima disso, em partes. */
        const val MAX_DIAS_POR_LOTE = 60

        /** Texto antigo do 404 final (versões anteriores); hoje só serve para achar e descartar. A tela usa. */
        const val ERRO_APAGADO_EM_OUTRO_APARELHO = "O dia ou a viagem foi apagado em outro aparelho"

        /** `syncError` do 404 da API no PUT de gasto com `backendId`; a leitura completa confirma a ausência. A tela usa. */
        const val ERRO_GASTO_NAO_ENCONTRADO = "Não foi possível enviar o gasto. Vamos tentar de novo."

        /** `syncError` da viagem nova recusada com 403 `subscription_required`: não é falha. */
        const val ERRO_ASSINATURA_NECESSARIA = "Assinatura necessária para enviar esta viagem"

        /** `syncError` da nota que a chave atual não abre (fase 5). A tela usa. */
        const val ERRO_NOTA_NAO_ABRE = "Nota não abre com a chave atual"

        /**
         * `syncError` do gasto que parou de ser tentado (P4, docs/tratamento-erros-rede.md §6):
         * 3 erros de conteúdo (400, 409, 413, 422). É o marcador do [EstadoSync.parou]. A tela usa.
         */
        const val ERRO_PAROU_DE_ENVIAR = "Não foi possível enviar este gasto"

        /** `syncError` do dia que não voltou na resposta do lote. */
        const val ERRO_DIA_AUSENTE = "Falha ao sincronizar dia"

        /**
         * O POST de criação da viagem, o mesmo no envio e na recuperação do id
         * (T7): pedidos idênticos fazem o `client_id` deduplicar sempre. Título
         * cortado só no corpo: o banco e a foto ficam com o inteiro.
         */
        internal fun pedidoDeCriacao(ciclo: CicloSoftex) = CicloCreateRequest(
            clientId = ciclo.clientId,
            titulo = LimiteTexto.titulo(ciclo.titulo),
            valorTotal = ciclo.valorTotal,
            diaria = ciclo.diaria,
            periodo = ciclo.periodo,
            moeda = ciclo.moeda,
            // Só no POST (o PUT não leva): o servidor guarda a hora em que a viagem nasceu no aparelho.
            criadoEm = ciclo.criadoEm.truncatedTo(ChronoUnit.SECONDS),
        )

        /**
         * A viagem que o `POST /ciclos` devolveu tem o que foi pedido? Não, quando
         * o `client_id` deduplicou um POST anterior com outros campos. A moeda só
         * conta quando o servidor a manda (servidor antigo não conhece o campo).
         */
        internal fun respostaBateComOPedido(resposta: CicloResponse, pedido: CicloCreateRequest): Boolean =
            resposta.titulo == pedido.titulo &&
                resposta.valorTotal.compareTo(pedido.valorTotal) == 0 &&
                resposta.diaria.compareTo(pedido.diaria) == 0 &&
                resposta.periodo == pedido.periodo &&
                (resposta.moeda == null || resposta.moeda == pedido.moeda)

        /** O POST de criação do gasto no dia [diaBackendId], o mesmo no envio e na recuperação do id. */
        internal fun pedidoDeCriacao(gasto: GastosDia, diaBackendId: Long) = GastoCreateRequest(
            clientId = gasto.clientId,
            titulo = LimiteTexto.titulo(gasto.titulo),
            valor = gasto.valor,
            categoria = gasto.categoria.valorServidor,
            diaId = diaBackendId,
            moedaOriginal = gasto.moedaOriginal,
            valorOriginal = gasto.valorOriginal,
            cotacao = gasto.cotacao,
            // Sem marca, a chave não vai (o servidor grava "não informado").
            pagoPor = gasto.pagoPor,
            // Só no POST (o PUT não leva): o servidor guarda a hora em que o gasto foi lançado.
            criadoEm = gasto.criadoEm.truncatedTo(ChronoUnit.SECONDS),
        )

        /** Nota a enviar ou a apagar segura o gasto até o `syncComprovantes` (olha só o campo, sem decifrar). */
        private fun temComprovantePendente(gasto: GastosDia): Boolean =
            gasto.comprovanteParaRemover || gasto.comprovanteDataCriptografado != null

        /** O texto do erro que vai no `syncError` (o `localizedDescription` do iOS). */
        private fun mensagem(erro: Throwable): String = PoliticaDeReenvio.mensagem(erro)
    }
}
