package br.com.softspend.app.viewmodels

import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.models.OpenFinanceMatchStatus
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.TipoCompraFatura
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FaturaApi
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.AcessoSemPlanos
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.Consentimento
import br.com.softspend.app.services.DiaApagado
import br.com.softspend.app.services.EsperaComTeto
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.TituloDoGasto
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qual tela o [EtapaFatura.Consentindo] mostra (`ConsentimentoFatura` do iOS). */
enum class ConsentimentoFatura {
    /** A pergunta padrão da leitura automática (primeira vez ou já negada). */
    PERGUNTA,

    /** O aviso de uma tela da primeira importação de fatura em PDF. */
    AVISO_FATURA,
}

/** A `Etapa` do `ImportarFaturaViewModel.swift`. */
sealed interface EtapaFatura {
    data object Escolhendo : EtapaFatura
    data class Consentindo(val tipo: ConsentimentoFatura) : EtapaFatura
    data object Lendo : EtapaFatura
    data object PedindoSenha : EtapaFatura
    data object Conferindo : EtapaFatura
    data object Importando : EtapaFatura
    data object Pronto : EtapaFatura
    data class Erro(val mensagem: String) : EtapaFatura
}

/**
 * Uma compra da prévia com as escolhas da pessoa na conferência
 * (`CompraConferencia` do iOS).
 */
data class CompraConferencia(
    val compra: CompraLida,
    /** O dia local da viagem com a data da compra; `null` = fora da viagem. */
    val dia: Dia?,
    /** "Faltam": desmarcada por padrão — a pessoa decide o que vira gasto. */
    val marcada: Boolean = false,
    /** "Desvincular" na já lançada: a compra desce para "Faltam" (desmarcada). */
    val desvinculada: Boolean = false,
    /** "Confirmar" no "Revisar": a pessoa já confirma o vínculo aqui. */
    val confirmada: Boolean = false,
) {
    val id: Int get() = compra.indice

    /** Compra dentro da viagem sem vínculo (ou desvinculada): pode virar gasto. */
    val ehFaltam: Boolean
        get() = dia != null && compra.tipo == TipoCompraFatura.COMPRA && (compra.match == null || desvinculada)

    override fun toString(): String = "CompraConferencia(id=$id, ***)"
}

private data class GruposDaConferencia(
    val jaLancadas: List<CompraConferencia>,
    val faltam: List<CompraConferencia>,
    val estornosEEncargos: List<CompraConferencia>,
    val foraDaViagem: List<CompraConferencia>,
) {
    val todasFaltamMarcadas: Boolean = faltam.isNotEmpty() && faltam.all { it.marcada }
}

/** O que a tela "Importar fatura" desenha. A senha do PDF **não** fica aqui (ver [ImportarFaturaViewModel.senha]). */
data class EstadoImportarFatura(
    val etapa: EtapaFatura = EtapaFatura.Escolhendo,
    val compras: List<CompraConferencia> = emptyList(),
    val fatura: FaturaLida? = null,
    val senhaIncorreta: Boolean = false,
    val resumoImportacao: String = "",
    /** "N gasto(s) ainda não enviado(s) pode(m) aparecer como faltando" (sem o ponto final). */
    val avisoPendentes: String? = null,
    /** O vencimento que a pessoa informa quando o arquivo não trouxe a data. */
    val vencimentoInformado: LocalDate,
    /** O `403 subscription_required` (D9): a escolha e a conferência mostram o aviso. */
    val avisoAssinatura: String? = null,
) {
    /** A leitura não achou o vencimento: a conferência pede a data antes do "Importar". */
    val precisaVencimento: Boolean get() = fatura?.vencimento == null

    private val grupos: GruposDaConferencia by lazy {
        val jaLancadas = mutableListOf<CompraConferencia>()
        val faltam = mutableListOf<CompraConferencia>()
        val estornosEEncargos = mutableListOf<CompraConferencia>()
        val foraDaViagem = mutableListOf<CompraConferencia>()
        for (item in compras) {
            if (item.dia == null) {
                foraDaViagem += item
                continue
            }
            if (item.compra.match != null && !item.desvinculada) jaLancadas += item
            if (item.ehFaltam) faltam += item
            if (item.compra.tipo != TipoCompraFatura.COMPRA) estornosEEncargos += item
        }
        GruposDaConferencia(jaLancadas, faltam, estornosEEncargos, foraDaViagem)
    }

    /** "Já lançadas": a compra bateu com um gasto da viagem e a pessoa não desvinculou. */
    val jaLancadas: List<CompraConferencia> get() = grupos.jaLancadas

    /** "Faltam na viagem": dentro das datas, sem vínculo (ou desvinculada). */
    val faltam: List<CompraConferencia> get() = grupos.faltam

    /** Estornos e encargos dentro da viagem: aparecem, mas nunca viram gasto nem casam. */
    val estornosEEncargos: List<CompraConferencia> get() = grupos.estornosEEncargos

    /** "Fora desta viagem": o resto da fatura, recolhido e ignorado. */
    val foraDaViagem: List<CompraConferencia> get() = grupos.foraDaViagem

    /** "Desmarcar todas" no lugar de "Marcar todas". */
    val todasFaltamMarcadas: Boolean get() = grupos.todasFaltamMarcadas

    override fun toString(): String = "EstadoImportarFatura(etapa=$etapa, compras=${compras.size}, ***)"
}

/**
 * "Importar fatura do cartão" (`ImportarFaturaViewModel.swift` do iOS;
 * docs/comprovante-android.md §9.3): escolher a fatura (PDF/OFX/CSV) →
 * consentimento → ler → conferir em três grupos → "Importar".
 *
 * Nada é gravado antes do "Importar": a leitura é só prévia, e os gastos só
 * são criados depois que o `POST /api/faturas` confirma a gravação — se ele
 * falha, nenhum gasto existe. Depois da gravação nada vira "erro" (a pessoa
 * importaria de novo e duplicaria os gastos): falhas dos passos seguintes só
 * vão para o log, pela classe da exceção.
 *
 * - [sincronizar]: o `sync(forcar = true)`, no escopo do `SyncManager` (nunca
 *   cancelado por esta tela, [EsperaComTeto]).
 * - [escopoDoApp]: onde o "Importar" roda (D7): sair da tela não o cancela.
 *   A leitura roda no escopo da tela e é cancelada ao sair.
 * - [abrirArquivo]: o [ArquivoFatura.abrir] fora da thread principal.
 * - [criarGasto]: o caminho normal do gasto (`RepositorioViagens.criarGasto`, `pending`).
 * - [tetoSync]: 20 s em produção; os testes injetam.
 *
 * A senha do PDF só existe em memória ([senha]): fora do estado salvo, nunca
 * em log, zerada ao ler e ao sair.
 */
class ImportarFaturaViewModel(
    private val repositorio: Repositorio,
    private val api: FaturaApi,
    private val sincronizar: () -> Job,
    private val consentimento: Consentimento,
    private val escopoDoApp: CoroutineScope,
    salvo: SavedStateHandle,
    private val acesso: AcessoAssinatura = AcessoSemPlanos,
    /** O "hoje" do `RelogioDoDia` (sem padrão: `LocalDate.now()` esconderia o fuso, docs/fuso-horario.md §3). */
    private val hoje: () -> LocalDate,
    private val tetoSync: Duration = 20.seconds,
    private val abrirArquivo: suspend (Uri) -> ArquivoFatura.Aberto = { throw ArquivoFatura.Erro.Ilegivel },
    private val criarGasto: suspend (CompraLida, Dia) -> Unit = { compra, dia ->
        repositorio.criarGasto(dia.id, tituloDoGasto(compra), compra.valor, compra.categoria)
    },
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoImportarFatura(vencimentoInformado = hoje()))
    val estado: StateFlow<EstadoImportarFatura> = _estado.asStateFlow()

    /** A senha do PDF: só em memória, nunca no estado salvo nem em log. */
    private val _senha = MutableStateFlow("")
    val senha: StateFlow<String> = _senha.asStateFlow()

    /** O arquivo escolhido (só em memória). */
    private var arquivo: ArquivoFatura.Aberto? = null

    /** A leitura em voo: sair da tela cancela (a importação não). */
    private var tarefaLeitura: Job? = null

    // region Arquivo e consentimento

    /** O arquivo escolhido no seletor do sistema. */
    fun receberArquivo(uri: Uri) {
        viewModelScope.launch {
            val aberto = try {
                abrirArquivo(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ArquivoFatura.Erro) {
                _estado.update { it.copy(etapa = EtapaFatura.Erro(e.message.orEmpty())) }
                return@launch
            } catch (e: Exception) {
                _estado.update { it.copy(etapa = EtapaFatura.Erro(ArquivoFatura.Erro.Ilegivel.message.orEmpty())) }
                return@launch
            }
            receber(aberto.dados, aberto.tipo, aberto.nome)
        }
    }

    /** Valida, cobra o consentimento se preciso e dispara a leitura. Os testes chamam [preparar] + [ler]. */
    fun receber(dados: ByteArray, tipo: ArquivoFatura.Tipo, nome: String) {
        if (preparar(dados, tipo, nome)) dispararLeitura()
    }

    /**
     * Só a decisão, sem efeito assíncrono: `true` = pode chamar [ler]. PDF
     * precisa da leitura por IA permitida e mostra o aviso uma vez; OFX e CSV
     * não passam pela IA e vão direto.
     */
    fun preparar(dados: ByteArray, tipo: ArquivoFatura.Tipo, nome: String): Boolean {
        arquivo = ArquivoFatura.Aberto(dados, tipo, nome)
        _senha.value = ""
        _estado.update { it.copy(senhaIncorreta = false, avisoAssinatura = null) }
        if (tipo == ArquivoFatura.Tipo.PDF) {
            if (consentimento.leituraAutomatica != true) {
                _estado.update { it.copy(etapa = EtapaFatura.Consentindo(ConsentimentoFatura.PERGUNTA)) }
                return false
            }
            if (!consentimento.avisoFatura) {
                _estado.update { it.copy(etapa = EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA)) }
                return false
            }
        }
        return true
    }

    /** A resposta da `ConsentimentoLeituraView`. */
    fun responderConsentimento(permitiu: Boolean) {
        if (decidirConsentimento(permitiu)) dispararLeitura()
    }

    /** Só a decisão: grava a resposta; `true` = pode chamar [ler]. */
    fun decidirConsentimento(permitiu: Boolean): Boolean {
        consentimento.leituraAutomatica = permitiu
        if (!permitiu) {
            _estado.update { it.copy(etapa = EtapaFatura.Erro(PDF_SEM_CONSENTIMENTO)) }
            return false
        }
        if (!consentimento.avisoFatura) {
            _estado.update { it.copy(etapa = EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA)) }
            return false
        }
        return true
    }

    /** "Continuar" do aviso da primeira fatura: grava o aviso e lê. */
    fun continuarAvisoFatura() {
        consentimento.avisoFatura = true
        dispararLeitura()
    }

    /** "Agora não" do aviso (não grava: aparece de novo) e "Escolher outro arquivo" do erro. */
    fun voltarParaEscolha() {
        _estado.update { it.copy(etapa = EtapaFatura.Escolhendo) }
    }

    private fun dispararLeitura() {
        tarefaLeitura?.cancel()
        tarefaLeitura = viewModelScope.launch { ler() }
    }

    /** Sair da tela no meio da leitura: cancela. Nada foi gravado (a leitura é só prévia). */
    fun cancelarLeitura() {
        tarefaLeitura?.cancel()
        tarefaLeitura = null
    }

    /** A tela saiu: cancela a leitura (a importação segue) e esquece a senha. */
    fun sairDaTela() {
        cancelarLeitura()
        _senha.value = ""
    }

    override fun onCleared() {
        sairDaTela()
        arquivo = null
    }

    // endregion

    // region Leitura

    /**
     * Lê a fatura. Só começa de uma etapa que espera leitura (um disparo
     * duplicado depois de [EtapaFatura.Conferindo] não lê de novo). Antes, o
     * `sync(forcar = true)` esperado no máximo [tetoSync], para a conciliação
     * ver os gastos do dia; o `backendId` da viagem é lido depois (a viagem
     * criada sem internet pode ter acabado de subir). Sem ele depois da espera,
     * a leitura não sai: sem `ciclo_id` a prévia viria sem os vínculos e o
     * "Importar" duplicaria os gastos já lançados.
     */
    suspend fun ler() {
        val arquivo = this.arquivo ?: return
        when (_estado.value.etapa) {
            EtapaFatura.Lendo, EtapaFatura.Conferindo, EtapaFatura.Importando, EtapaFatura.Pronto -> return
            else -> Unit
        }
        if (!acesso.exigirAcesso()) return
        // A senha vai só nesta requisição: o campo zera agora.
        val senhaEnviada = _senha.value.takeIf { it.isNotEmpty() }
        _senha.value = ""
        _estado.update { it.copy(etapa = EtapaFatura.Lendo, avisoAssinatura = null) }
        EsperaComTeto.esperar(tetoSync, sincronizar)
        currentCoroutineContext().ensureActive()
        try {
            val viagem = cicloId?.let { repositorio.observarViagem(it).first() }
            val backendId = viagem?.backendId
            if (backendId == null) {
                _estado.update { it.copy(etapa = EtapaFatura.Erro(VIAGEM_NAO_ENVIADA)) }
                return
            }
            val lida = api.lerFatura(arquivo.dados, arquivo.nome, arquivo.tipo, senhaEnviada, backendId)
            currentCoroutineContext().ensureActive()
            // A viagem do app casa o dia pela data local da compra (`diasValidos`
            // já desempata duplicatas antigas ficando com o dia sincronizado).
            val dias = diasValidos(viagem)
            val compras = lida.compras.map { c -> CompraConferencia(c, dias.firstOrNull { it.data == c.data }) }
            val pendentes = viagem?.dias.orEmpty().flatMap { it.gastos }.count { it.syncStatus != SyncStatus.SYNCED }
            _estado.update {
                it.copy(
                    etapa = EtapaFatura.Conferindo,
                    fatura = lida,
                    compras = compras,
                    avisoPendentes = textoPendentes(pendentes),
                    // CSV/OFX podem não trazer o vencimento: o padrão é a data da última compra.
                    vencimentoInformado = if (lida.vencimento == null) {
                        lida.compras.maxOfOrNull { c -> c.data } ?: hoje()
                    } else {
                        it.vencimentoInformado
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (acesso.tratarErroDeAcesso(e)) {
                _estado.update { it.copy(etapa = EtapaFatura.Escolhendo, avisoAssinatura = LeituraComprovante.AVISO_ASSINATURA) }
                return
            }
            // O 422 de senha volta para a pergunta da senha, não para erro.
            if (e is APIError.ServerError && e.statusCode == 422 && e.mensagem.contains("senha", ignoreCase = true)) {
                _estado.update {
                    it.copy(etapa = EtapaFatura.PedindoSenha, senhaIncorreta = e.mensagem.contains("incorreta", ignoreCase = true))
                }
                return
            }
            _estado.update { it.copy(etapa = EtapaFatura.Erro(mensagemDeErro(e))) }
        }
    }

    /** O campo de senha (só memória). */
    fun digitarSenha(texto: String) {
        _senha.value = texto
    }

    /** "Ler fatura" da tela de senha: só com senha preenchida. */
    fun enviarSenha() {
        if (_senha.value.isBlank()) return
        dispararLeitura()
    }

    // endregion

    // region Conferência

    private fun mudarCompra(compraId: Int, mudar: (CompraConferencia) -> CompraConferencia?) {
        _estado.update { e ->
            e.copy(compras = e.compras.map { c -> if (c.id == compraId) mudar(c) ?: c else c })
        }
    }

    /** Marca ou desmarca uma compra de "Faltam" (só elas são selecionáveis). */
    fun alternarMarcada(compraId: Int) = mudarCompra(compraId) { c -> if (c.ehFaltam) c.copy(marcada = !c.marcada) else null }

    /** "Marcar todas" do "Faltam" (estorno e encargo não entram). */
    fun marcarTodas() = _estado.update { e -> e.copy(compras = e.compras.map { if (it.ehFaltam) it.copy(marcada = true) else it }) }

    fun desmarcarTodas() = _estado.update { e -> e.copy(compras = e.compras.map { if (it.ehFaltam) it.copy(marcada = false) else it }) }

    /** "Confirmar" no match "Revisar". */
    fun confirmar(compraId: Int) =
        mudarCompra(compraId) { c -> if (c.compra.match != null && !c.desvinculada) c.copy(confirmada = true) else null }

    /** "Desvincular": a compra desce para "Faltam", desmarcada; o vínculo sai do servidor no "Importar". */
    fun desvincular(compraId: Int) = mudarCompra(compraId) { c ->
        if (c.compra.match != null) c.copy(desvinculada = true, confirmada = false, marcada = false) else null
    }

    /** "Vincular de novo": desfaz o "Desvincular". */
    fun revincular(compraId: Int) = mudarCompra(compraId) { c -> c.copy(desvinculada = false) }

    /** O vencimento escolhido quando o arquivo não trouxe a data. */
    fun informarVencimento(data: LocalDate) = _estado.update { it.copy(vencimentoInformado = data) }

    // endregion

    // region Importar

    /**
     * O botão "Importar" (D7): passa para [EtapaFatura.Importando] na hora
     * (um toque duplo não manda duas requisições) e roda no [escopoDoApp] —
     * sair da tela não cancela, porque já está gravando de verdade.
     */
    fun tocarImportar() {
        val fatura = comecarImportacao() ?: return
        escopoDoApp.launch { executarImportacao(fatura) }
    }

    /** O "Importar" esperado até o fim (os testes chamam direto). */
    suspend fun importar() {
        val fatura = comecarImportacao() ?: return
        executarImportacao(fatura)
    }

    /** Só a partir de [EtapaFatura.Conferindo]: troca para [EtapaFatura.Importando] e devolve a fatura lida. */
    private fun comecarImportacao(): FaturaLida? {
        var fatura: FaturaLida? = null
        _estado.update { e ->
            if (e.etapa == EtapaFatura.Conferindo && e.fatura != null) {
                fatura = e.fatura
                e.copy(etapa = EtapaFatura.Importando)
            } else {
                fatura = null
                e
            }
        }
        return fatura
    }

    /**
     * O servidor grava a fatura e as compras mantidas primeiro; se falhar,
     * nenhum gasto é criado. Depois os gastos marcados nascem pelo caminho
     * normal (`pending`) e o sync forçado manda tudo — esperado só até
     * [tetoSync], porque o servidor concilia cada gasto ao recebê-lo.
     */
    private suspend fun executarImportacao(lida: FaturaLida) {
        val conferencia = _estado.value
        // As compras mantidas: tudo o que ficou dentro da viagem (já lançadas,
        // faltam marcadas ou não, estornos e encargos). A de fora não vai.
        val envio = lida.copy(
            vencimento = lida.vencimento ?: conferencia.vencimentoInformado,
            compras = conferencia.compras.filter { it.dia != null }.map { it.compra },
        )
        var detalhe = try {
            api.gravarFatura(envio)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (acesso.tratarErroDeAcesso(e)) {
                _estado.update { it.copy(etapa = EtapaFatura.Conferindo, avisoAssinatura = LeituraComprovante.AVISO_ASSINATURA) }
                return
            }
            _estado.update { it.copy(etapa = EtapaFatura.Erro(mensagemDeErro(e))) }
            return
        }

        var criados = 0
        var falharam = 0
        var falhasDiaApagado = 0
        for (item in conferencia.compras) {
            if (!item.marcada || !item.ehFaltam) continue
            val dia = item.dia ?: continue
            try {
                criarGasto(item.compra, dia)
                criados++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                falharam++
                if (e is DiaApagado) falhasDiaApagado++
                registrar("Gasto da fatura não criado: ${e::class.simpleName}")
            }
        }

        // O sync continua sozinho se o teto vencer (nunca é cancelado).
        var envioDosGastos: Job? = null
        EsperaComTeto.esperar(tetoSync) { sincronizar().also { envioDosGastos = it } }
        val emSegundoPlano = envioDosGastos?.isCompleted != true

        try {
            detalhe = api.conciliarFatura(detalhe.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            registrar("Conciliação da fatura falhou: ${e::class.simpleName}")
        }
        aplicarMatches(detalhe)
        val falhasVinculos = resolverVinculos(detalhe, conferencia.compras)

        val resumo = resumo(
            criados = criados,
            falharam = falharam,
            jaLancadas = conferencia.jaLancadas.size,
            emSegundoPlano = emSegundoPlano,
            vinculosNaoDesfeitos = falhasVinculos.vinculosNaoDesfeitos,
            confirmacoesNaoEnviadas = falhasVinculos.confirmacoesNaoEnviadas,
            falhasDiaApagado = falhasDiaApagado,
        )
        _estado.update { it.copy(etapa = EtapaFatura.Pronto, resumoImportacao = resumo) }
    }

    /** Selo dos gastos no aparelho com os vínculos que o servidor confirmou (também em outra viagem). */
    private suspend fun aplicarMatches(detalhe: CreditCardBillDetailResponse) {
        for (transacao in detalhe.transacoes) {
            val match = transacao.openFinanceMatch ?: continue
            semFalhar("Selo do gasto") { repositorio.aplicarOpenFinanceStatus(match.gastoId, match.status, match) }
        }
    }

    private data class FalhasVinculos(val vinculosNaoDesfeitos: Int, val confirmacoesNaoEnviadas: Int)

    /**
     * "Desvincular" e "Confirmar" decididos na conferência, refeitos agora
     * que os vínculos existem no servidor (o `match` da prévia não tem id; o
     * vínculo é achado pelo `gasto_id`). Só a chamada à API conta no resumo:
     * a gravação local do selo continua sendo só log quando falha.
     */
    private suspend fun resolverVinculos(detalhe: CreditCardBillDetailResponse, compras: List<CompraConferencia>): FalhasVinculos {
        var vinculosNaoDesfeitos = 0
        var confirmacoesNaoEnviadas = 0
        for (item in compras) {
            val matchPrevia = item.compra.match ?: continue
            val matchId = detalhe.transacoes
                .firstOrNull { it.openFinanceMatch?.gastoId == matchPrevia.gastoId }
                ?.openFinanceMatch?.id ?: continue
            if (item.desvinculada) {
                val removido = semFalhar("Desvincular") { api.removerMatchFatura(matchId) }
                if (removido == null) {
                    vinculosNaoDesfeitos++
                } else {
                    semFalhar("Selo do gasto") {
                        repositorio.aplicarOpenFinanceStatus(matchPrevia.gastoId, OpenFinanceMatchStatus.PENDENTE.valor, null)
                    }
                }
            } else if (item.confirmada) {
                val match = semFalhar("Confirmar") { api.confirmarMatchFatura(matchId) }
                if (match == null) {
                    confirmacoesNaoEnviadas++
                } else {
                    semFalhar("Selo do gasto") { repositorio.aplicarOpenFinanceStatus(match.gastoId, match.status, match) }
                }
            }
        }
        return FalhasVinculos(vinculosNaoDesfeitos, confirmacoesNaoEnviadas)
    }

    /** Passo depois da gravação: falha só vai para o log (pela classe) e volta como `null`, nunca vira "erro". */
    private suspend fun <T : Any> semFalhar(passo: String, bloco: suspend () -> T): T? {
        try {
            return bloco()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            registrar("$passo falhou: ${e::class.simpleName}")
            return null
        }
    }

    // endregion

    companion object {
        private const val TAG = "ImportarFatura"

        /** Argumento da rota `importar_fatura/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"

        const val PDF_SEM_CONSENTIMENTO =
            "A fatura em PDF só é lida com a leitura por IA. Ative em Perfil e ajustes — ou envie OFX/CSV, que não passam pela IA."
        const val LIMITE_DIARIO =
            "Você chegou ao limite de leituras de fatura por hoje. Amanhã volta; OFX e CSV não passam pela IA e funcionam agora."
        const val IA_INDISPONIVEL =
            "Leitura por IA indisponível no momento. Tente de novo mais tarde — OFX e CSV não passam pela IA e podem funcionar."
        const val MUITAS_LEITURAS = "Muitas leituras seguidas. Espere um minuto e tente de novo."
        const val SEM_CONEXAO = "Sem conexão com o servidor. Confira a internet e tente de novo."
        const val VIAGEM_NAO_ENVIADA =
            "Esta viagem ainda não foi enviada ao servidor. Confira a internet e tente de novo em instantes."

        /** O título do gasto criado: a descrição formatada ([TituloDoGasto]) com a parcela no fim. */
        fun tituloDoGasto(compra: CompraLida): String {
            val titulo = TituloDoGasto.formatar(compra.descricao)
            return compra.textoParcela?.let { "$titulo ($it)" } ?: titulo
        }

        /** As frases do `mensagemDeErro` do iOS, na mesma ordem. */
        fun mensagemDeErro(erro: Throwable): String {
            // 429 do teto diário: só libera amanhã — antes do 429 por minuto.
            if (erro is APIError && erro.limiteDiarioIA) return LIMITE_DIARIO
            if (erro is APIError.ServerError) {
                when (erro.statusCode) {
                    503 -> return IA_INDISPONIVEL
                    429 -> return MUITAS_LEITURAS
                }
            }
            return when (erro) {
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is SocketException,
                is SocketTimeoutException,
                is SSLException,
                -> SEM_CONEXAO
                is APIError.ServerError -> erro.mensagem
                else -> erro.paraErro().mensagem
            }
        }

        internal fun textoPendentes(pendentes: Int): String? = when (pendentes) {
            0 -> null
            1 -> "1 gasto ainda não enviado pode aparecer como faltando"
            else -> "$pendentes gastos ainda não enviados podem aparecer como faltando"
        }

        /** O resumo da tela "Fatura importada", partes separadas por " · ". */
        internal fun resumo(
            criados: Int,
            falharam: Int,
            jaLancadas: Int,
            emSegundoPlano: Boolean,
            vinculosNaoDesfeitos: Int = 0,
            confirmacoesNaoEnviadas: Int = 0,
            falhasDiaApagado: Int = 0,
        ): String {
            val partes = mutableListOf<String>()
            if (criados > 0) {
                partes += if (criados == 1) "1 gasto criado" else "$criados gastos criados"
            } else if (falharam == 0) {
                partes += "nenhum gasto novo"
            }
            val falhasComuns = falharam - falhasDiaApagado
            if (falhasComuns > 0) {
                partes += if (falhasComuns == 1) "1 gasto não foi criado" else "$falhasComuns gastos não foram criados"
            }
            if (falhasDiaApagado > 0) partes += DiaApagado.MENSAGEM
            if (vinculosNaoDesfeitos > 0) {
                partes += if (vinculosNaoDesfeitos == 1) {
                    "1 vínculo não foi desfeito no servidor"
                } else {
                    "$vinculosNaoDesfeitos vínculos não foram desfeitos no servidor"
                }
            }
            if (confirmacoesNaoEnviadas > 0) {
                partes += if (confirmacoesNaoEnviadas == 1) {
                    "1 confirmação não chegou ao servidor"
                } else {
                    "$confirmacoesNaoEnviadas confirmações não chegaram ao servidor"
                }
            }
            if (jaLancadas > 0) {
                partes += if (jaLancadas == 1) "1 compra já era lançada" else "$jaLancadas compras já eram lançadas"
            }
            if (emSegundoPlano) partes += "os gastos novos terminam de ser enviados em segundo plano"
            return partes.joinToString(" · ")
        }
    }
}
