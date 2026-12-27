package br.com.softspend.app.services

import androidx.room.withTransaction
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloComDias
import br.com.softspend.app.models.CicloComIntervalo
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.DiaDao
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.EstadoDaLeitura
import br.com.softspend.app.models.ExpenseTransactionMatchResponse
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.GastoDao
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.IntervaloDeViagem
import br.com.softspend.app.models.MarcaQuemPagou
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.MoedaDoGasto
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.ValoresViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.agoraNoBanco
import br.com.softspend.app.models.cicloIdDoInicio
import br.com.softspend.app.models.cicloIdProximoDoPainel
import br.com.softspend.app.models.copiarLancadoPor
import br.com.softspend.app.models.copiarMoeda
import br.com.softspend.app.models.copiarOpenFinance
import br.com.softspend.app.models.copiarPagoPor
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.intervaloDoPeriodo
import br.com.softspend.app.models.ordemDosAtalhos
import br.com.softspend.app.models.temAlteracaoLocal
import br.com.softspend.app.models.temComprovanteValido
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.ListasAPI
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A escolhida do início e a guardada para atravessar a virada no widget. */
data class ViagensDoPainel(val atual: Viagem?, val proxima: Viagem?)

/**
 * O que as telas precisam do repositório (docs/telas-android.md §9 — nos
 * testes é o `FakeRepositorioViagens` em memória). A implementação real é
 * [RepositorioViagens].
 */
interface Repositorio {
    val estadoDaLeitura: StateFlow<EstadoDaLeitura>
    fun observarViagens(): Flow<List<Viagem>>
    fun observarViagem(cicloId: UUID): Flow<Viagem?>
    /**
     * A viagem do início (o `cicloInicio` do iOS): escolhida pelo
     * `cicloIdDoInicio` só pelos intervalos — a lista não carrega gastos —
     * e observada sozinha pelo [observarViagem]: um gasto lançado remonta
     * só ela, não as outras. `null` quando não há viagem.
     */
    fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?>

    /**
     * A viagem do início e a próxima que o widget guarda para a virada,
     * observadas juntas pela mesma escolha de intervalos. Sem gastos das
     * outras viagens: um lançamento fora das duas não remonta este fluxo.
     */
    fun observarViagensDoPainel(hoje: Flow<LocalDate>): Flow<ViagensDoPainel>
    fun observarGasto(gastoId: UUID): Flow<GastoComViagem?>

    /**
     * O destino de um gasto na [data] (a viagem que contém a data e o dia
     * válido dela), lido uma vez só. A escolha usa os intervalos leves e só
     * carrega a viagem escolhida — nunca a lista inteira do `observarViagens`.
     * [fuso] só entra no ano do `periodo` de viagem sem dias.
     */
    suspend fun destinoNoDia(data: LocalDate, fuso: ZoneId): ViagemDoDia.Destino?

    /**
     * Gastos vivos do usuário criados depois de [limite] (exclusivo), sem os
     * de dia ou viagem apagados. Serve à janela curta de duplicata: o filtro
     * acontece no SQLite, não num histórico montado em memória.
     */
    suspend fun gastosCriadosDepois(limite: Instant): List<Gasto>

    /**
     * Lê o resumo do servidor. Na primeira vez da sessão sempre lê; depois só
     * relê com [forcar] (o puxar-para-atualizar).
     */
    suspend fun atualizar(forcar: Boolean = false)
    suspend fun carregarMaisViagens()
    suspend fun abrirViagem(cicloId: UUID)

    /**
     * Relê a viagem aberta inteira (a viagem, o papel, os membros, os dias e
     * os gastos): ao abrir o Detalhe e ao voltar o app para o primeiro plano
     * (viagem compartilhada: os gastos do outro participante aparecem). O
     * padrão é só o [abrirViagem] (os repositórios falsos das telas).
     */
    suspend fun relerViagem(cicloId: UUID) = abrirViagem(cicloId)

    /** [moeda]: código ISO 4217 da viagem (padrão "BRL"). */
    suspend fun criarViagem(
        destino: String,
        ida: LocalDate,
        volta: LocalDate,
        total: BigDecimal,
        moeda: String = CicloSoftex.MOEDA_PADRAO,
    )

    /**
     * [moeda]: a nova moeda da viagem (ISO 4217); `null` (padrão) mantém a que
     * ela já tem — a tela de edição de hoje não conhece moeda e não pode voltar
     * para reais uma viagem em outra moeda criada em outro aparelho.
     */
    suspend fun editarViagem(
        cicloId: UUID,
        destino: String,
        ida: LocalDate,
        volta: LocalDate,
        total: BigDecimal,
        moeda: String? = null,
    )
    suspend fun apagarViagem(cicloId: UUID)

    /**
     * Cria o gasto e, com [comprovante], a nota junto: se a nota não deu para
     * proteger, **nenhum** gasto é salvo (lança [ErroDeComprovante.FalhaAoProteger]).
     * [criadoEm] é o `recebidaEm` da fila "sem viagem" (fase 5e): o gasto nasce
     * na data em que a compra aconteceu, não na de hoje. [moedaOriginal],
     * [valorOriginal] e [cotacao]: gasto feito em outra moeda; `null` (padrão)
     * é gasto em reais. [quemPagou]: [MarcaQuemPagou.NaoMexeu] (padrão) cria
     * "não informado" e sem marca a enviar.
     */
    suspend fun criarGasto(
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        comprovante: ComprovanteParaGravar? = null,
        criadoEm: Instant? = null,
        moedaOriginal: String? = null,
        valorOriginal: BigDecimal? = null,
        cotacao: BigDecimal? = null,
        quemPagou: MarcaQuemPagou = MarcaQuemPagou.NaoMexeu,
    )

    /**
     * [moeda]: [MoedaDoGasto.Manter] (padrão) reenvia o que o gasto já tem.
     * [quemPagou]: [MarcaQuemPagou.NaoMexeu] (padrão) mantém a marca e o `PUT`
     * não leva `pago_por`; [MarcaQuemPagou.Marcar] troca (ou limpa) e leva.
     */
    suspend fun editarGasto(
        gastoId: UUID,
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        moeda: MoedaDoGasto = MoedaDoGasto.Manter,
        quemPagou: MarcaQuemPagou = MarcaQuemPagou.NaoMexeu,
    )
    suspend fun apagarGasto(gastoId: UUID)

    /**
     * "Tentar de novo" do gasto que parou de ser enviado (P4,
     * docs/tratamento-erros-rede.md §6): volta a `pending`, sem erro, sem
     * tentativa e sem prazo, e pede o envio forçado. Gasto que não parou fica como está.
     */
    suspend fun tentarDeNovoGasto(gastoId: UUID)
    suspend fun contarAlteracoesDaViagem(cicloId: UUID): Int

    /** Anexa (ou troca) a nota do gasto: arquivo cifrado novo, `pending`, e pede o envio. */
    suspend fun anexarComprovante(gastoId: UUID, bytes: ByteArray, mime: String)

    /** "Remover comprovante" e "Descartar nota": sem nota, remoção pendente, `pending`, e pede o envio. */
    suspend fun removerComprovante(gastoId: UUID)

    /** Abre a nota guardada no aparelho; `null` se o gasto não tem nota local. */
    suspend fun lerComprovante(gastoId: UUID): ResultadoLeitura?

    /**
     * O selo do Open Finance no gasto (o `aplicarOpenFinanceStatus` do
     * `GastosDia` do iOS), achado pelo [gastoBackendId] em **qualquer** viagem
     * do usuário (a conciliação do servidor é do usuário inteiro). Sem
     * [status], volta a `PENDENTE`; sem [match], os campos do vínculo ficam
     * vazios (o `limparOpenFinanceMatch`). Não mexe no estado de envio.
     * `false` = nenhum gasto com esse `backendId` no aparelho.
     */
    suspend fun aplicarOpenFinanceStatus(
        gastoBackendId: Long,
        status: String?,
        match: ExpenseTransactionMatchResponse?,
    ): Boolean
}

/**
 * A nota que a pessoa anexou, ainda em texto puro: só em memória, até virar
 * arquivo cifrado. Nunca vai para log nem estado salvo.
 */
class ComprovanteParaGravar(val bytes: ByteArray, val mime: String = GastosDia.MIME_PADRAO) {
    override fun toString(): String = "ComprovanteParaGravar(***)"
}

/**
 * A edição do gasto foi salva, mas anexar ou remover a nota falhou (o
 * `FalhaComprovante` do iOS). A frase é a da tela.
 */
class FalhaComprovante(causa: Throwable) : Exception(MENSAGEM, causa) {
    companion object {
        const val MENSAGEM = "O gasto foi salvo, mas o comprovante não. Tente anexar de novo."
    }
}

/**
 * O gasto foi apagado antes de a gravação pedida acontecer (a frase é a do
 * iPhone, letra por letra). Nada dessa gravação entra no banco.
 */
class GastoApagado : Exception(MENSAGEM) {
    companion object {
        const val MENSAGEM = "Este gasto foi apagado. A edição não foi salva."
    }
}

/**
 * O dia escolhido saiu da viagem antes da gravação (a frase é a do iPhone,
 * letra por letra). Nada dessa gravação entra no banco.
 */
class DiaApagado : Exception(MENSAGEM) {
    companion object {
        const val MENSAGEM = "Este dia não faz mais parte da viagem. O gasto não foi salvo."
    }
}

class ViagemApagada : Exception(MENSAGEM) {
    companion object {
        const val MENSAGEM = "Esta viagem foi apagada. A edição não foi salva."
    }
}

/**
 * A conta é convidada na viagem e pediu o que só o dono faz (editar ou apagar
 * a viagem). Nada é gravado; a frase é a do 403 do servidor.
 */
class SemPermissaoNaViagem : Exception(ClasseDoErro.SemPermissao.MENSAGEM)

/**
 * Salva a edição do gasto e depois a nota (o `salvar` do `RascunhoGasto` do
 * iOS na edição): o gasto fica salvo mesmo se a nota falhar, e aí sobe
 * [FalhaComprovante]. [GastoApagado] e [DiaApagado] atravessam sem embrulho.
 * [anexar] vale antes de [remover].
 */
suspend fun Repositorio.editarGastoComComprovante(
    gastoId: UUID,
    diaId: UUID,
    titulo: String,
    valor: BigDecimal,
    categoria: Categoria,
    anexar: ComprovanteParaGravar?,
    remover: Boolean,
    moeda: MoedaDoGasto = MoedaDoGasto.Manter,
    quemPagou: MarcaQuemPagou = MarcaQuemPagou.NaoMexeu,
) {
    editarGasto(gastoId, diaId, titulo, valor, categoria, moeda, quemPagou)
    try {
        if (anexar != null) {
            anexarComprovante(gastoId, anexar.bytes, anexar.mime)
        } else if (remover) {
            removerComprovante(gastoId)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: GastoApagado) {
        throw e
    } catch (e: DiaApagado) {
        throw e
    } catch (e: Exception) {
        throw FalhaComprovante(e)
    }
}

/**
 * O repositório das telas (fase 3d, `docs/sync-android.md` §6 e
 * `docs/telas-android.md` §3): a parte de dados do `CiclosViewModel` do iOS.
 *
 * O Room é a fonte: as telas observam [observarViagens] / [observarViagem] /
 * [observarGasto]; [atualizar] e [abrirViagem] leem o servidor e reconciliam
 * (nunca sobrescreve alteração local, deduplica por `clientId`/`backendId`,
 * tira o que sumiu do servidor só com a lista completa). As escritas mudam o
 * banco primeiro e pedem o envio depois, sem esperar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RepositorioViagens(
    private val banco: SoftSpendDatabase,
    private val api: ListasAPI,
    /** O usuário logado agora (`AuthService.usuarioAtual?.id`): todo pedido é dele. */
    private val usuarioAtual: suspend () -> String?,
    private val estaConectado: () -> Boolean,
    /**
     * `true` quando o banco abriu só em memória (`BancoLocal.Abertura.soEmMemoria`):
     * por falta de espaço ou por um erro passageiro.
     */
    private val semEspaco: () -> Boolean,
    private val relogio: Clock = Clock.systemUTC(),
    /** `true` quando o "só em memória" é por erro passageiro (`BancoLocal.Abertura.aberturaPassageira`): muda a frase da recusa. */
    private val bancoPassageiro: () -> Boolean = { false },
    /** Pedido de envio depois de cada alteração local (produção: `SyncManager.pedirSync()`). */
    private val pedirEnvio: () -> Unit = {},
    /** Pedido de envio forçado ("Tentar de novo"; produção: `SyncManager.pedirSync(forcar = true)`). */
    private val pedirEnvioForcado: () -> Unit = pedirEnvio,
    /** As notas cifradas no aparelho (fase 5a); `null` nos testes que não mexem em nota. */
    private val notas: NotasCifradas? = null,
    /** Chamado a cada `Viagem` montada para as telas (o teste de releitura conta por viagem). */
    private val aoMapearViagem: (UUID) -> Unit = {},
    private val diaDaoParaTeste: DiaDao? = null,
    private val gastoDaoParaTeste: GastoDao? = null,
    /** Os avisos da viagem compartilhada ("Você não participa mais desta viagem."); `null` nos testes que não os conferem. */
    private val avisos: AvisosDaViagem? = null,
) : Repositorio {
    private val cicloDao get() = banco.cicloDao()
    private val diaDao get() = diaDaoParaTeste ?: banco.diaDao()
    private val gastoDao get() = gastoDaoParaTeste ?: banco.gastoDao()

    private val _estadoDaLeitura = MutableStateFlow(EstadoDaLeitura())
    override val estadoDaLeitura: StateFlow<EstadoDaLeitura> = _estadoDaLeitura.asStateFlow()

    /** `antes_de` da próxima página do resumo (o menor `backendId` da anterior). */
    private var proximoAntesDe: Long? = null
    private var hasLoadedOnce = false
    private val travaLeitura = Mutex()

    /** Leitura das páginas do resumo desde a primeira, sem buraco (o T5 do iOS). */
    private class LeituraDeCiclos(val candidatos: Set<Long>, val vistos: MutableSet<Long> = mutableSetOf(), var antesDe: Long? = null)
    private var leituraDeCiclos: LeituraDeCiclos? = null

    // MARK: Leitura (fluxos)

    /** Viagens vivas, `criadoEm` decrescente, com dias e gastos vivos. */
    override fun observarViagens(): Flow<List<Viagem>> = fluxoDoUsuario { userId ->
        cicloDao.observarViagens(userId)
            .mapearViagensSemRepetir()
            .distinctUntilChanged()
    }

    /**
     * Monta a `Viagem` só quando o conteúdo dela mudou. O Room invalida por
     * tabela: um gasto novo reemite a lista inteira, então a cópia anterior de
     * cada `CicloComDias` decide o que já está montado. O estado fica dentro do
     * `flow`: cada coletor tem a sua cache. O `flowOn(Dispatchers.Default)` do
     * [fluxoDoUsuario] mantém consulta e mapeamento fora da thread principal.
     */
    private fun Flow<List<CicloComDias>>.mapearViagensSemRepetir(): Flow<List<Viagem>> = flow {
        var anteriores = emptyMap<UUID, ViagemMapeada>()
        collect { lista ->
            val mapeadas = lista.map { comDias ->
                anteriores[comDias.ciclo.id]?.takeIf { it.origem == comDias }
                    ?: ViagemMapeada(comDias, comDias.paraViagem())
            }
            anteriores = mapeadas.associateBy { it.origem.ciclo.id }
            emit(mapeadas.map { it.viagem })
        }
    }

    /** Uma `Viagem` já montada e a leitura do banco que a gerou. */
    private class ViagemMapeada(val origem: CicloComDias, val viagem: Viagem)

    /** Uma viagem com dias e gastos; `null` = apagada (ou com exclusão pendente). */
    override fun observarViagem(cicloId: UUID): Flow<Viagem?> = fluxoDoUsuario { userId ->
        cicloDao.observarViagem(cicloId, userId)
            .map { c -> c?.takeIf { it.ciclo.deletadoEm == null }?.paraViagem() }
            .distinctUntilChanged()
    }

    /**
     * A viagem do início por dentro: a escolha entre as viagens lê só os
     * intervalos ([observarIntervalos], que nem toca na tabela `gasto`) e só
     * a escolhida é montada com dias e gastos por [observarViagem]. Uma
     * escrita em `gasto` remonta no máximo ela — o `distinctUntilChanged`
     * nem deixa a releitura igual descer.
     */
    override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> =
        combine(observarIntervalos(), hoje) { intervalos, h -> intervalos?.let { cicloIdDoInicio(it, h) } }
            .distinctUntilChanged()
            .flatMapLatest { id -> if (id == null) flowOf<Viagem?>(null) else observarViagem(id) }
            .flowOn(Dispatchers.Default)

    private data class IdsDoPainel(val atual: UUID?, val proxima: UUID?)

    override fun observarViagensDoPainel(hoje: Flow<LocalDate>): Flow<ViagensDoPainel> =
        combine(observarIntervalos(), hoje) { intervalos, h ->
            intervalos?.let {
                val atual = cicloIdDoInicio(it, h)
                IdsDoPainel(atual, cicloIdProximoDoPainel(it, atual))
            }
        }
            .distinctUntilChanged()
            .flatMapLatest { ids ->
                if (ids == null) {
                    flowOf(ViagensDoPainel(null, null))
                } else {
                    combine(
                        viagemObservadaOuNula(ids.atual),
                        viagemObservadaOuNula(ids.proxima),
                    ) { atual, proxima -> ViagensDoPainel(atual, proxima) }
                }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private fun viagemObservadaOuNula(id: UUID?): Flow<Viagem?> =
        if (id == null) flowOf(null) else observarViagem(id)

    /** Intervalos das viagens vivas para o `cicloIdDoInicio`; `null` sem usuário. */
    private fun observarIntervalos(): Flow<List<IntervaloDeViagem>?> = fluxoDoUsuario { userId ->
        cicloDao.observarIntervalos(userId)
            .map { lista -> lista.map { it.paraIntervaloDeViagem() } }
            .distinctUntilChanged()
    }

    /** O gasto vivo com o dia e a viagem dele; `null` = apagado. */
    override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> = fluxoDoUsuario { userId ->
        gastoDao.observar(gastoId, userId).flatMapLatest { gasto ->
            if (gasto == null) return@flatMapLatest flow<GastoComViagem?> { emit(null) }
            diaDao.observar(gasto.diaId, userId).flatMapLatest { dia ->
                if (dia == null) return@flatMapLatest flow<GastoComViagem?> { emit(null) }
                cicloDao.observarViagem(dia.cicloId, userId).map { comDias ->
                    val viagem = comDias?.takeIf { it.ciclo.deletadoEm == null }?.paraViagem() ?: return@map null
                    val d = viagem.dias.firstOrNull { it.id == dia.id } ?: return@map null
                    val g = d.gastos.firstOrNull { it.id == gasto.id }
                        // A viagem já filtrou apagados; se o gasto tem exclusão pendente não chega aqui.
                        ?: return@map null
                    GastoComViagem(g, d, viagem)
                }
            }
        }.distinctUntilChanged()
    }

    /**
     * A viagem que contém [data] e o dia válido dela, sem montar o histórico:
     * a peneira SQL traz só os intervalos possíveis (viagem sem dia vivo vem
     * para o `periodo` ser lido em Kotlin) e só a escolhida é carregada com
     * dias. Em sobreposição vale o mesmo `vencePrimeiro` do [ViagemDoDia].
     */
    override suspend fun destinoNoDia(data: LocalDate, fuso: ZoneId): ViagemDoDia.Destino? =
        withContext(Dispatchers.Default) {
            val userId = usuarioAtual() ?: return@withContext null
            val candidatos = cicloDao.intervalosContendo(userId, data)
                .map { it.paraIntervaloDeViagem(fuso) }
                .mapNotNull { intervaloViagem ->
                    val intervalo = intervaloViagem.intervalo ?: return@mapNotNull null
                    if (data < intervalo.first || data > intervalo.second) return@mapNotNull null
                    Triple(intervaloViagem, intervalo.first, intervalo.second)
                }
            val ordem = ordemDosAtalhos<Triple<IntervaloDeViagem, LocalDate, LocalDate>>(
                papel = { it.first.papel },
                criadoEm = { it.first.criadoEm },
                inicio = { it.second },
            )
            val escolhido = candidatos.minWithOrNull(ordem)?.first ?: return@withContext null
            val viagem = cicloDao.buscarComDias(escolhido.id, userId)
                ?.takeIf { it.ciclo.deletadoEm == null }
                ?.paraViagem() ?: return@withContext null
            val dia = diasValidos(viagem).firstOrNull { it.data == data } ?: return@withContext null
            ViagemDoDia.Destino(viagem, dia)
        }

    /** A janela curta da duplicata, filtrada no SQLite. */
    override suspend fun gastosCriadosDepois(limite: Instant): List<Gasto> =
        withContext(Dispatchers.Default) {
            val userId = usuarioAtual() ?: return@withContext emptyList()
            gastoDao.listarCriadosDepois(userId, limite).map { item ->
                item.gasto.paraGasto(item.syncErrorDaViagem, item.gasto.diaId)
            }
        }

    /**
     * O invólucro de usuário dos fluxos de leitura. O [flowOn] joga a coleta —
     * consulta do Room e o `paraViagem` de cada item — fora da thread
     * principal: sem ele, o mapeamento rodava onde a tela coleta.
     */
    private fun <T> fluxoDoUsuario(transform: (String) -> Flow<T>): Flow<T> =
        flow { emit(usuarioAtual()) }.flatMapLatest { id ->
            if (id == null) flow { emit(null as T) } else transform(id)
        }.flowOn(Dispatchers.Default)

    /**
     * O `intervaloViagem` sem dias: primeiro ao último dia vivo (datas de
     * calendário, sem fuso); sem eles, o `periodo` com o ano escolhido a
     * partir do `criadoEm` (um instante de verdade) lido no [fuso].
     */
    private fun CicloComIntervalo.paraIntervaloDeViagem(fuso: ZoneId = fusoDoCelular()): IntervaloDeViagem {
        val intervalo = if (primeiroDia != null && ultimoDia != null) {
            primeiroDia to ultimoDia
        } else {
            intervaloDoPeriodo(ciclo.periodo, ciclo.criadoEm, fuso)
        }
        return IntervaloDeViagem(id = ciclo.id, criadoEm = ciclo.criadoEm, intervalo = intervalo, papel = ciclo.papel)
    }

    private fun CicloComDias.paraViagem(): Viagem {
        aoMapearViagem(ciclo.id)
        val erroCiclo = ciclo.syncError
        val dias = this.dias.filter { it.dia.deletadoEm == null }
            .sortedWith(compareBy({ it.dia.data }, { it.dia.id }))
            .map { d ->
                Dia(
                    id = d.dia.id,
                    backendId = d.dia.backendId,
                    data = d.dia.data,
                    saldo = d.dia.saldo,
                    gastos = d.gastos.filter { it.deletadoEm == null }
                        .sortedWith(compareBy({ it.criadoEm }, { it.id }))
                        .map { g -> g.paraGasto(erroCiclo, d.dia.id) },
                )
            }
        return Viagem(
            id = ciclo.id, backendId = ciclo.backendId, titulo = ciclo.titulo,
            valorTotal = ciclo.valorTotal, gastoTotal = ciclo.gastoTotal, diaria = ciclo.diaria,
            periodo = ciclo.periodo, criadoEm = ciclo.criadoEm, syncStatus = ciclo.syncStatus,
            syncError = erroCiclo,
            podeTerSidoCriadoNoServidor = ciclo.podeTerSidoCriadoNoServidor,
            dias = dias,
            moeda = ciclo.moeda,
            papel = ciclo.papel,
            membros = ciclo.membros,
        )
    }

    private fun GastosDia.paraGasto(erroDaViagem: String?, diaId: UUID) = Gasto(
        id = id, backendId = backendId, diaId = diaId, titulo = titulo, valor = valor,
        categoria = categoria, criadoEm = criadoEm, syncStatus = syncStatus, syncError = syncError,
        comprovanteAnexado = temComprovanteValido, syncErrorDaViagem = erroDaViagem,
        comprovantePdf = comprovanteMime == NotaFiscal.MIME_PDF ||
            (comprovanteDataCriptografado == null && comprovanteUrl?.contains(".pdf") == true),
        comprovanteUrl = comprovanteUrl,
        ponteiroDoComprovante = comprovanteDataCriptografado,
        moedaOriginal = moedaOriginal,
        valorOriginal = valorOriginal,
        cotacao = cotacao,
        lancadoPor = lancadoPor,
        quemPagou = quemPagou,
    )

    // MARK: Atualizar (leitura do resumo)

    /**
     * Lê o servidor desde a primeira página; só roda se ainda não leu nesta
     * sessão — e a sessão só conta como lida quando a leitura deu certo, então
     * quem abre o app sem rede lê ao voltar a conexão. Com [forcar] (o
     * puxar-para-atualizar) relê sempre; com leitura no ar, a trava serializa.
     */
    override suspend fun atualizar(forcar: Boolean) {
        if (hasLoadedOnce && !forcar) return
        carregarPagina(append = false, forcar = forcar)
    }

    /** A próxima página do resumo (`antes_de` = menor `backendId` da anterior). */
    override suspend fun carregarMaisViagens() {
        if (!_estadoDaLeitura.value.temMaisPaginas || _estadoDaLeitura.value.carregando) return
        carregarPagina(append = true)
    }

    private suspend fun carregarPagina(append: Boolean, forcar: Boolean = true) {
        val userId = usuarioAtual() ?: run { _estadoDaLeitura.value = EstadoDaLeitura(carregando = false); return }
        // Offline não marca como lida nem perde o cursor de página: a próxima
        // chamada (volta da rede, puxar, rolar de novo) tenta de novo.
        if (!estaConectado()) { _estadoDaLeitura.value = _estadoDaLeitura.value.copy(carregando = false); return }
        travaLeitura.withLock {
            // Duas chamadas juntas de `atualizar` passam na checagem de fora:
            // dentro da trava, a segunda vê a leitura da primeira e sai sem reler.
            if (!append && !forcar && hasLoadedOnce) return@withLock
            _estadoDaLeitura.value = _estadoDaLeitura.value.copy(carregando = true)
            val antesDe = if (append) proximoAntesDe else null
            try {
                // Antes das listas: viagem nascida entre elas e o `GET` conta como "mudou".
                val inicioDaLeitura = agoraNoBanco()
                val ciclosAntes = if (!append) {
                    proximoAntesDe = null
                    banco.withTransaction {
                        deduplicarCiclosLocais(userId)
                        iniciarLeituraDeCiclos(userId)
                    }
                } else {
                    cicloDao.listar(userId)
                }
                val foto = FotoDaLeitura(inicioDaLeitura, ciclos = ciclosAntes)
                val pagina = api.getCiclosResumo(antesDe = antesDe, skip = 0, limit = LIMITE_VIAGENS)
                _estadoDaLeitura.value = _estadoDaLeitura.value.copy(temMaisPaginas = pagina.size == LIMITE_VIAGENS)
                pagina.mapNotNull { it.id }.minOrNull()?.let { proximoAntesDe = it }
                banco.withTransaction { registrarPaginaDeCiclos(pagina, antesDe, userId, foto) }
                hasLoadedOnce = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Leitura falha não conta: o próximo `atualizar` (ou puxar) tenta de novo.
                leituraDeCiclos = null
                throw e
            } finally {
                _estadoDaLeitura.value = _estadoDaLeitura.value.copy(carregando = false)
            }
        }
    }

    // MARK: Viagem aberta (dias do servidor)

    /**
     * Lê os dias e gastos da viagem no servidor página a página e reconcilia
     * (o `carregarDiasDoServidor` do iOS, T5): upsert por `backendId`/
     * `clientId`; com a lista completa, tira o que estava sincronizado e
     * sumiu de lá — menos o que tem alteração local.
     */
    override suspend fun abrirViagem(cicloId: UUID) {
        val userId = usuarioAtual() ?: return
        val ciclo = cicloDao.buscar(cicloId, userId) ?: return
        if (!estaConectado()) {
            // Sem rede: com dias no aparelho eles aparecem; sem nenhum, a tela
            // ficaria vazia e muda — o erro sobe para o diálogo das telas.
            if (ciclo.backendId != null && semDiaLocal(cicloId, userId)) throw ErroLeituraDaViagem()
            return
        }
        val cicloBackendId = ciclo.backendId ?: return
        // Antes das listas: linha nascida entre elas e o `GET` conta como "mudou".
        val inicioDaLeitura = agoraNoBanco()
        val diasAntes = diaDao.listarDaViagem(cicloId, userId)
        val gastosAntes = gastoDao.listarDaViagem(cicloId, userId)
        val diasSincronizadosAntes = diasAntes.filter { it.syncStatus == SyncStatus.SYNCED }.mapNotNull { it.backendId }.toSet()
        val candidatosGastosAntes = candidatosDeGastos(gastosAntes)

        var skip = 0
        var completa = false
        val diasNoServidor = HashSet<Long>()
        val gastosNoServidor = HashSet<Long>()
        try {
            // Teto de páginas: protege contra um servidor que ignore o `skip`.
            for (paginas in 0 until 100) {
                // A foto de antes de cada `GET`: a primeira reaproveita as
                // listas de cima (nada roda entre elas e o pedido).
                val foto = if (paginas == 0) {
                    FotoDaLeitura(inicioDaLeitura, dias = diasAntes, gastos = gastosAntes)
                } else {
                    FotoDaLeitura(
                        agoraNoBanco(),
                        dias = diaDao.listarDaViagem(cicloId, userId),
                        gastos = gastoDao.listarDaViagem(cicloId, userId),
                    )
                }
                val pagina = api.getDias(cicloBackendId, skip = skip, limit = LIMITE_DIAS)
                if (pagina.isNotEmpty()) {
                    val gravou = banco.withTransaction {
                        // A leitura da lista (que roda junto no Início) pode ter
                        // tirado a viagem enquanto esta página vinha: sem gravar
                        // nada, para não deixar dia órfão.
                        if (!viagemViva(cicloId, userId)) return@withTransaction false
                        val contexto = carregarContextoDaViagem(ciclo, userId, pagina, foto)
                        for (resp in pagina) {
                            resp.id?.let { diasNoServidor.add(it) }
                            resp.gastos?.mapNotNull { it.id }?.let { gastosNoServidor.addAll(it) }
                            salvarOuAtualizarDia(resp, ciclo, userId, contexto)
                        }
                        true
                    }
                    if (!gravou) return
                }
                skip += pagina.size
                if (pagina.size < LIMITE_DIAS) { completa = true; break }
            }
            if (!completa) return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Viagem de convidado que a API não acha mais: a conta saiu dela.
            if (naoParticipaMais(e, cicloId, userId)) return
            // Com dias locais na tela, falha de rede não interrompe (offline-first);
            // sem nenhum, a tela ficaria vazia sem aviso.
            if (semDiaLocal(cicloId, userId)) throw ErroLeituraDaViagem(e)
            return
        }
        banco.withTransaction {
            if (!viagemViva(cicloId, userId)) return@withTransaction
            removerSumidos(ciclo, userId, diasSincronizadosAntes, diasNoServidor, candidatosGastosAntes, gastosNoServidor)
        }
    }

    /**
     * A viagem inteira, do servidor: primeiro o `GET /ciclos/{id}` (título,
     * valores, papel e membros, pela regra de sempre do resumo), depois os
     * dias e gastos pelo [abrirViagem]. Falha de rede na primeira parte não
     * impede a segunda (offline-first); 404 numa viagem de convidado tira a
     * viagem do aparelho e avisa uma vez. O mesmo 404 na viagem do dono não
     * muda nada aqui (a limpeza do resumo cuida dela, como sempre).
     */
    override suspend fun relerViagem(cicloId: UUID) {
        val userId = usuarioAtual() ?: return
        val ciclo = cicloDao.buscar(cicloId, userId) ?: return
        val backendId = ciclo.backendId
        if (backendId != null && estaConectado()) {
            val foto = FotoDaLeitura(agoraNoBanco(), ciclos = listOf(ciclo))
            try {
                val resposta = api.getCiclo(backendId)
                banco.withTransaction {
                    if (viagemViva(cicloId, userId)) salvarOuAtualizarCiclo(resposta, userId, foto)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (naoParticipaMais(e, cicloId, userId)) return
                // Outra falha: os dias ainda podem vir (e o erro "sem nada para mostrar" sai de lá).
            }
        }
        abrirViagem(cicloId)
    }

    /**
     * 404 da API (com `request_id`) numa viagem de **convidado**: a conta não
     * participa mais. A viagem sai do aparelho com dias e gastos e a tela
     * avisa uma vez ([AvisoDaViagem.SaiuDaViagem]). Devolve `true` nesse caso.
     */
    private suspend fun naoParticipaMais(erro: Exception, cicloId: UUID, userId: String): Boolean {
        if (PoliticaDeReenvio.classificar(erro) != ClasseDoErro.NaoEncontrado) return false
        if (cicloDao.buscar(cicloId, userId)?.ehConvidado != true) return false
        SaidaDaViagem.remover(banco, cicloId, userId)?.let { avisos?.publicar(it) }
        return true
    }

    /** A viagem ainda está no aparelho e não foi apagada (conferido dentro da transação que grava). */
    private suspend fun viagemViva(cicloId: UUID, userId: String): Boolean {
        val ciclo = cicloDao.buscar(cicloId, userId) ?: return false
        return ciclo.deletadoEm == null
    }

    /** Dia com exclusão pendente não aparece na tela: só contam os vivos. */
    private suspend fun semDiaLocal(cicloId: UUID, userId: String): Boolean =
        diaDao.listarDaViagem(cicloId, userId).none { it.deletadoEm == null }

    /** Fotografia dos gastos candidatos à limpeza antes da leitura da viagem. */
    private class CandidatosDeGastos(
        private val antes: Set<Long>,
        private val comFalhaDeNaoEncontrado: Set<Long>,
    ) {
        /**
         * Candidato antes da leitura e ausente da lista completa. Quem entrou
         * pela falha do 404 do PUT só sai se continuar `failed` com o mesmo
         * marcador na transação: editar de novo ou conseguir enviar durante a
         * leitura desautoriza a remoção.
         */
        fun sumiu(gasto: GastosDia, noServidor: Set<Long>): Boolean {
            val backendId = gasto.backendId ?: return false
            if (backendId !in antes || backendId in noServidor) return false
            if (backendId in comFalhaDeNaoEncontrado) {
                return gasto.syncStatus == SyncStatus.FAILED &&
                    gasto.syncError == SyncEngine.ERRO_GASTO_NAO_ENCONTRADO &&
                    gasto.deletadoEm == null
            }
            return !temAlteracaoLocal(gasto.syncStatus, gasto.deletadoEm)
        }
    }

    /** Candidatos da largada: os sincronizados e os `failed` com o marcador do 404 do PUT, sem exclusão local. */
    private fun candidatosDeGastos(gastos: List<GastosDia>): CandidatosDeGastos {
        val antes = mutableSetOf<Long>()
        val comFalha = mutableSetOf<Long>()
        for (gasto in gastos) {
            val backendId = gasto.backendId ?: continue
            if (gasto.deletadoEm != null) continue
            if (gasto.syncStatus == SyncStatus.SYNCED) {
                antes += backendId
            } else if (gasto.syncStatus == SyncStatus.FAILED && gasto.syncError == SyncEngine.ERRO_GASTO_NAO_ENCONTRADO) {
                antes += backendId
                comFalha += backendId
            }
        }
        return CandidatosDeGastos(antes, comFalha)
    }

    /** Com a lista completa: o candidato antes que não veio foi apagado no servidor (T5). */
    private suspend fun removerSumidos(
        ciclo: CicloSoftex, userId: String,
        diasAntes: Set<Long>, diasNoServidor: Set<Long>,
        candidatosGastos: CandidatosDeGastos, gastosNoServidor: Set<Long>,
    ) {
        val dias = diaDao.listarDaViagem(ciclo.id, userId)
        val todosGastos = gastoDao.listarDaViagem(ciclo.id, userId)
        fun sumiu(backendId: Long?, antes: Set<Long>, noServidor: Set<Long>, status: SyncStatus, deletadoEm: Instant?) =
            backendId != null && backendId in antes && backendId !in noServidor && !temAlteracaoLocal(status, deletadoEm)

        val gastosSumidos = todosGastos.filter { candidatosGastos.sumiu(it, gastosNoServidor) }
        val idsGastosSumidos = gastosSumidos.map { it.id }.toSet()
        val gastosPorDia = dias.associate { it.id to todosGastos.filter { g -> g.diaId == it.id } }
        val diasSumidos = dias.filter {
            sumiu(it.backendId, diasAntes, diasNoServidor, it.syncStatus, it.deletadoEm) &&
                (gastosPorDia[it.id] ?: emptyList()).all { g -> g.id in idsGastosSumidos }
        }
        if (gastosSumidos.isEmpty() && diasSumidos.isEmpty()) return
        val idsDiasSumidos = diasSumidos.map { it.id }.toSet()

        // Como o `descartarGasto` do `SyncEngine`: confirmada a ausência, o
        // valor do gasto falho sai do total local uma vez (os sincronizados
        // seguem a regra antiga: o total do servidor entra quando não há
        // alteração local).
        val desconto = gastosSumidos
            .filter {
                it.deletadoEm == null && it.syncStatus == SyncStatus.FAILED &&
                    it.syncError == SyncEngine.ERRO_GASTO_NAO_ENCONTRADO
            }
            .fold(BigDecimal.ZERO) { total, gasto -> total + gasto.valor }
        if (desconto.compareTo(BigDecimal.ZERO) != 0) {
            cicloDao.buscar(ciclo.id, userId)?.let { atual ->
                cicloDao.atualizar(atual.copy(gastoTotal = atual.gastoTotal - desconto), userId)
            }
        }

        for (g in gastosSumidos) if (g.diaId !in idsDiasSumidos) gastoDao.apagar(g.id, userId)
        for (d in diasSumidos) diaDao.apagar(d.id, userId)
    }

    /**
     * Como as linhas estavam quando a leitura do servidor começou (antes do
     * `GET`). A resposta pode chegar depois de uma edição que já subiu e
     * voltou a `synced`: aí ela é mais velha que o aparelho e não pode
     * regravar a linha. Regra: a linha só recebe o que veio da rede se segue
     * igual à foto; a que mudou no meio fica como está. Linha fora da foto
     * (de outra viagem, casada por `backendId`/`clientId`) vale como antes,
     * a não ser que tenha nascido durante a leitura (`criadoEm` >= [inicio]).
     * O que a própria reconciliação grava entra na foto ([registrar]), para
     * a mesma resposta poder mexer de novo na linha.
     */
    private class FotoDaLeitura(
        private val inicio: Instant,
        ciclos: List<CicloSoftex> = emptyList(),
        dias: List<DiaSoftex> = emptyList(),
        gastos: List<GastosDia> = emptyList(),
    ) {
        private val ciclos = ciclos.associateBy { it.id }.toMutableMap()
        private val dias = dias.associateBy { it.id }.toMutableMap()
        private val gastos = gastos.associateBy { it.id }.toMutableMap()

        fun mudou(ciclo: CicloSoftex): Boolean = mudou(ciclos[ciclo.id], ciclo, ciclo.criadoEm)
        fun mudou(dia: DiaSoftex): Boolean = mudou(dias[dia.id], dia, dia.criadoEm)
        fun mudou(gasto: GastosDia): Boolean = mudou(gastos[gasto.id], gasto, gasto.criadoEm)

        fun registrar(ciclo: CicloSoftex) { ciclos[ciclo.id] = ciclo }
        fun registrar(dia: DiaSoftex) { dias[dia.id] = dia }
        fun registrar(gasto: GastosDia) { gastos[gasto.id] = gasto }

        private fun <T> mudou(naFoto: T?, agora: T, criadoEm: Instant): Boolean =
            if (naFoto != null) naFoto != agora else !criadoEm.isBefore(inicio)
    }

    private class ContextoReconciliacao(
        dias: List<DiaSoftex>,
        gastos: List<GastosDia>,
        private val foto: FotoDaLeitura,
    ) {
        private val diasPorId = dias.associateBy { it.id }.toMutableMap()
        private val gastosPorId = gastos.associateBy { it.id }.toMutableMap()
        private val idsDiaPorBackendId = HashMap<Long, MutableSet<UUID>>()
        private val idsDiaPorClientId = HashMap<String, MutableSet<UUID>>()
        private val idsGastoPorDiaId = HashMap<UUID, MutableSet<UUID>>()
        private val idsGastoPorBackendId = HashMap<Long, MutableSet<UUID>>()
        private val idsGastoPorClientId = HashMap<String, MutableSet<UUID>>()

        init {
            diasPorId.values.forEach(::indexarDia)
            gastosPorId.values.forEach(::indexarGasto)
        }

        fun diaPorBackendId(backendId: Long): DiaSoftex? =
            idsDiaPorBackendId[backendId].orEmpty().mapNotNull { diasPorId[it] }.firstOrNull()

        fun diasPorClientId(clientId: String): List<DiaSoftex> =
            idsDiaPorClientId[clientId].orEmpty().mapNotNull { diasPorId[it] }
                .sortedWith(compareBy({ it.deletadoEm != null }, { it.criadoEm }, { it.id }))

        fun gastosDoDia(diaId: UUID): List<GastosDia> =
            idsGastoPorDiaId[diaId].orEmpty().mapNotNull { gastosPorId[it] }
                .sortedWith(compareBy({ it.criadoEm }, { it.id }))

        fun gastoPorBackendId(backendId: Long): GastosDia? = gastosPorBackendId(backendId).firstOrNull()

        fun gastosPorBackendId(backendId: Long): List<GastosDia> =
            idsGastoPorBackendId[backendId].orEmpty().mapNotNull { gastosPorId[it] }
                .sortedWith(compareBy({ it.criadoEm }, { it.id }))

        fun gastosPorClientIdNoDia(clientId: String, diaId: UUID): List<GastosDia> =
            idsGastoPorClientId[clientId].orEmpty().mapNotNull { gastosPorId[it] }
                .filter { it.diaId == diaId }
                .sortedWith(compareBy({ it.deletadoEm != null }, { it.criadoEm }, { it.id }))

        /** A linha mudou desde o começo da leitura: a resposta da rede é mais velha que ela. */
        fun mudouNaLeitura(dia: DiaSoftex): Boolean = foto.mudou(dia)
        fun mudouNaLeitura(gasto: GastosDia): Boolean = foto.mudou(gasto)

        fun gravarDia(dia: DiaSoftex) {
            diasPorId.put(dia.id, dia)?.let(::desindexarDia)
            indexarDia(dia)
            foto.registrar(dia)
        }

        fun removerDia(id: UUID) {
            val removido = diasPorId.remove(id) ?: return
            desindexarDia(removido)
            idsGastoPorDiaId[id].orEmpty().toList().forEach(::removerGasto)
        }

        fun gravarGasto(gasto: GastosDia) {
            gastosPorId.put(gasto.id, gasto)?.let(::desindexarGasto)
            indexarGasto(gasto)
            foto.registrar(gasto)
        }

        fun removerGasto(id: UUID) {
            gastosPorId.remove(id)?.let(::desindexarGasto)
        }

        private fun indexarDia(dia: DiaSoftex) {
            adicionar(idsDiaPorBackendId, dia.backendId, dia.id)
            adicionar(idsDiaPorClientId, dia.clientId, dia.id)
        }

        private fun desindexarDia(dia: DiaSoftex) {
            remover(idsDiaPorBackendId, dia.backendId, dia.id)
            remover(idsDiaPorClientId, dia.clientId, dia.id)
        }

        private fun indexarGasto(gasto: GastosDia) {
            adicionar(idsGastoPorDiaId, gasto.diaId, gasto.id)
            adicionar(idsGastoPorBackendId, gasto.backendId, gasto.id)
            adicionar(idsGastoPorClientId, gasto.clientId, gasto.id)
        }

        private fun desindexarGasto(gasto: GastosDia) {
            remover(idsGastoPorDiaId, gasto.diaId, gasto.id)
            remover(idsGastoPorBackendId, gasto.backendId, gasto.id)
            remover(idsGastoPorClientId, gasto.clientId, gasto.id)
        }

        private fun <K> adicionar(indice: MutableMap<K, MutableSet<UUID>>, chave: K?, id: UUID) {
            if (chave != null) indice.getOrPut(chave) { mutableSetOf() }.add(id)
        }

        private fun <K> remover(indice: MutableMap<K, MutableSet<UUID>>, chave: K?, id: UUID) {
            if (chave == null) return
            val ids = indice[chave] ?: return
            ids.remove(id)
            if (ids.isEmpty()) indice.remove(chave)
        }
    }

    private suspend fun carregarContextoDaViagem(
        ciclo: CicloSoftex,
        userId: String,
        pagina: List<DiaSoftexResponse>,
        foto: FotoDaLeitura,
    ): ContextoReconciliacao {
        val diasDaViagem = diaDao.listarDaViagem(ciclo.id, userId)
        val diasPorBackend = diaDao.listarPorBackendIds(pagina.mapNotNull { it.id }, userId)
        val clientIds = pagina.mapNotNull { it.clientId } + diasDaViagem.map { it.clientId } + diasPorBackend.map { it.clientId }
        val diasCasados = diasPorBackend + diaDao.listarPorClientIds(clientIds, userId)
        val dias = (diasDaViagem + diasCasados).distinctBy { it.id }
        val idsDaViagem = diasDaViagem.map { it.id }.toSet()
        val idsDiasFora = dias.filter { it.id !in idsDaViagem }.map { it.id }

        val gastosDaViagem = gastoDao.listarDaViagem(ciclo.id, userId)
        val gastosBase = gastosDaViagem + gastoDao.listarDosDias(idsDiasFora, userId)
        val respostasGastos = pagina.flatMap { it.gastos.orEmpty() }
        val gastosCasados = gastoDao.listarPorBackendIds(
            respostasGastos.mapNotNull { it.id } + gastosBase.mapNotNull { it.backendId },
            userId,
        ) + gastoDao.listarPorClientIds(respostasGastos.mapNotNull { it.clientId }, userId)
        val gastos = (gastosBase + gastosCasados).distinctBy { it.id }
        return ContextoReconciliacao(dias, gastos, foto)
    }

    // MARK: Leitura de páginas e exclusão no servidor (T5)

    /** Começa a leitura do zero; devolve as viagens do aparelho agora (a foto de antes do `GET`). */
    private suspend fun iniciarLeituraDeCiclos(userId: String): List<CicloSoftex> {
        val ciclos = cicloDao.listar(userId)
        val candidatos = ciclos
            .filter { it.deletadoEm == null && it.syncStatus == SyncStatus.SYNCED }
            .mapNotNull { it.backendId }.toSet()
        leituraDeCiclos = LeituraDeCiclos(candidatos)
        return ciclos
    }

    /** Grava uma página e, se foi a última de uma leitura sem buraco, apaga os sumidos. */
    private suspend fun registrarPaginaDeCiclos(pagina: List<CicloResponse>, antesDe: Long?, userId: String, foto: FotoDaLeitura) {
        val ids = pagina.mapNotNull { it.id }
        for (resp in pagina) {
            val ciclo = salvarOuAtualizarCiclo(resp, userId, foto)
            gravarDiasDoResumo(resp, ciclo, userId, foto)
        }
        val leitura = leituraDeCiclos
        if (leitura == null || leitura.antesDe != antesDe) { leituraDeCiclos = null; return }
        leitura.vistos.addAll(ids)
        leitura.antesDe = ids.minOrNull()
        if (pagina.size >= LIMITE_VIAGENS) return
        leituraDeCiclos = null
        removerCiclosSumidos(leitura.candidatos, leitura.vistos, userId)
    }

    /**
     * Os dias e gastos que já vêm na lista (o `CicloSoftex(from:)` do iOS):
     * sem eles, a viagem recém-chegada ao aparelho não tem datas e o
     * `intervaloDoPeriodo` escolheria o ano a partir do `criadoEm` (a hora
     * da instalação).
     * Só para a viagem sem nenhum dia no aparelho (vivo ou apagado) e sem
     * alteração local; a que já tem dias segue com o `abrirViagem`
     * reconciliando. Nada é apagado aqui.
     */
    private suspend fun gravarDiasDoResumo(resp: CicloResponse, ciclo: CicloSoftex, userId: String, foto: FotoDaLeitura) {
        val dias = resp.dias
        if (dias.isNullOrEmpty()) return
        if (temAlteracaoLocal(ciclo.syncStatus, ciclo.deletadoEm)) return
        if (diaDao.listarDaViagem(ciclo.id, userId).isNotEmpty()) return
        val contexto = carregarContextoDaViagem(ciclo, userId, dias, foto)
        for (dia in dias) salvarOuAtualizarDia(dia, ciclo, userId, contexto)
    }

    private suspend fun removerCiclosSumidos(candidatos: Set<Long>, vistos: Set<Long>, userId: String) {
        val sumidos = cicloDao.listar(userId).filter { ciclo ->
            val id = ciclo.backendId ?: return@filter false
            id in candidatos && id !in vistos &&
                !temAlteracaoLocal(ciclo.syncStatus, ciclo.deletadoEm) &&
                cicloDao.contarAlteracoesNaViagem(ciclo.id, userId) == 0
        }
        for (c in sumidos) cicloDao.apagar(c.id, userId)
    }

    private suspend fun deduplicarCiclosLocais(userId: String) {
        val todos = cicloDao.listar(userId)
        val grupos = ArrayList<MutableList<CicloSoftex>>()
        val grupoDoBackend = HashMap<Long, Int>()
        val grupoDoClient = HashMap<String, Int>()
        for (c in todos) {
            val encontrados = sortedSetOf<Int>()
            c.backendId?.let { grupoDoBackend[it]?.let(encontrados::add) }
            grupoDoClient[c.clientId]?.let(encontrados::add)
            val destino = encontrados.firstOrNull() ?: run {
                grupos.add(mutableListOf())
                grupos.lastIndex
            }
            for (origem in encontrados) {
                if (origem == destino) continue
                for (outro in grupos[origem]) {
                    grupos[destino].add(outro)
                    outro.backendId?.let { grupoDoBackend[it] = destino }
                    grupoDoClient[outro.clientId] = destino
                }
                grupos[origem].clear()
            }
            grupos[destino].add(c)
            c.backendId?.let { grupoDoBackend[it] = destino }
            grupoDoClient[c.clientId] = destino
        }

        val porCriacao = compareBy<CicloSoftex> { it.criadoEm }.thenBy { it.id }
        for (copias in grupos) {
            if (copias.size < 2) continue
            val comAlteracao = copias.filter { temAlteracaoLocal(it.syncStatus, it.deletadoEm) }
            val fica = if (comAlteracao.size == 1) {
                comAlteracao.single()
            } else {
                copias.minWithOrNull(porCriacao) ?: continue
            }
            var backendIdDoQueFica = fica.backendId
            for (copia in copias) {
                if (copia.id == fica.id) continue
                if (backendIdDoQueFica == null && copia.backendId != null) {
                    backendIdDoQueFica = copia.backendId
                    cicloDao.atualizar(fica.copy(backendId = copia.backendId), userId)
                }
                for (dia in diaDao.listarDaViagem(copia.id, userId)) {
                    diaDao.atualizar(dia.copy(cicloId = fica.id), userId)
                }
                cicloDao.apagar(copia.id, userId)
            }
        }
    }

    // MARK: Upserts do servidor

    private suspend fun salvarOuAtualizarCiclo(resp: CicloResponse, userId: String, foto: FotoDaLeitura): CicloSoftex {
        val existente = resp.id?.let { cicloDao.buscarPorBackendId(it, userId) }
            ?: resp.clientId?.let { cicloDao.buscarPorClientId(it, userId) }
        if (existente != null) {
            // Alteração local ainda não enviada vence a versão do servidor; a
            // que mudou durante o `GET` (e talvez já subiu) também: a resposta
            // é mais velha que ela. Nos dois casos só completa o backendId — e
            // o papel, os membros e a hora de criação, que nunca sobem por PUT.
            if (temAlteracaoLocal(existente.syncStatus, existente.deletadoEm) || foto.mudou(existente)) {
                val lido = existente.copy(backendId = existente.backendId ?: resp.id)
                    .comCompartilhamento(resp).comHoraDoServidor(resp)
                if (lido != existente && cicloDao.atualizar(lido, userId)) foto.registrar(lido)
                return existente
            }
            val comAlteracaoNaViagem = cicloDao.contarAlteracoesNaViagem(existente.id, userId) > 0
            val atualizado = existente.copy(
                titulo = resp.titulo, valorTotal = resp.valorTotal,
                // Gasto/dia local ainda não enviado: o total do servidor não o conta.
                gastoTotal = if (comAlteracaoNaViagem) existente.gastoTotal else resp.gastoTotal,
                periodo = resp.periodo, diaria = resp.diaria,
                // Sem o campo na resposta, "BRL" (como o iOS).
                moeda = resp.moedaOuPadrao,
                backendId = resp.id ?: existente.backendId,
                syncStatusRaw = SyncStatus.SYNCED.valor, syncError = null,
            ).comCompartilhamento(resp).comHoraDoServidor(resp)
            if (cicloDao.atualizar(atualizado, userId)) foto.registrar(atualizado)
            return existente
        }
        val novo = CicloSoftex(
            clientId = resp.clientId ?: UUID.randomUUID().toString(),
            backendId = resp.id, userId = userId, valorTotal = resp.valorTotal,
            gastoTotal = resp.gastoTotal, diaria = resp.diaria, periodo = resp.periodo,
            titulo = resp.titulo, moeda = resp.moedaOuPadrao, syncStatusRaw = SyncStatus.SYNCED.valor,
        ).comCompartilhamento(resp).comHoraDoServidor(resp)
        if (cicloDao.inserir(novo, userId)) foto.registrar(novo)
        return novo
    }

    /**
     * O papel e os membros do servidor (viagem compartilhada). Sem `papel` na
     * resposta, "dono"; `membros` `null` (o servidor não carregou a lista)
     * mantém o que o aparelho já sabe.
     */
    private fun CicloSoftex.comCompartilhamento(resp: CicloResponse): CicloSoftex = copy(
        papel = resp.papelOuPadrao,
        membros = resp.membros?.map { it.paraMembro() } ?: membros,
    )

    /**
     * A hora de criação mais antiga entre a do aparelho e a do servidor
     * ([HoraDoServidor.menor]): a cópia lida não fica com a hora da leitura.
     * Não mexe em estado de envio, título nem valor.
     */
    private fun CicloSoftex.comHoraDoServidor(resp: CicloResponse): CicloSoftex =
        copy(criadoEm = HoraDoServidor.menor(criadoEm, resp.criadoEm))

    private fun GastosDia.comHoraDoServidor(resp: GastosDiaResponse): GastosDia =
        copy(criadoEm = HoraDoServidor.menor(criadoEm, resp.criadoEm))

    /**
     * A viagem recebida inteira (a resposta do `POST /convites/aceitar`): grava
     * a viagem e os dias e gastos que vieram com ela, pelas regras de sempre
     * (nada é apagado). Devolve o `id` local.
     */
    suspend fun gravarViagemRecebida(resp: CicloResponse): UUID? {
        val userId = usuarioAtual() ?: return null
        return banco.withTransaction {
            val foto = FotoDaLeitura(agoraNoBanco(), ciclos = cicloDao.listar(userId))
            val ciclo = salvarOuAtualizarCiclo(resp, userId, foto)
            val dias = resp.dias.orEmpty()
            if (dias.isNotEmpty() && !temAlteracaoLocal(ciclo.syncStatus, ciclo.deletadoEm)) {
                val contexto = carregarContextoDaViagem(ciclo, userId, dias, foto)
                for (dia in dias) salvarOuAtualizarDia(dia, ciclo, userId, contexto)
            }
            ciclo.id
        }
    }

    /**
     * A conta saiu da viagem compartilhada por vontade própria: a viagem sai
     * do aparelho com dias e gastos (a mesma limpeza do 404), sem aviso.
     */
    suspend fun tirarViagemDoAparelho(cicloId: UUID) {
        val userId = usuarioAtual() ?: return
        SaidaDaViagem.remover(banco, cicloId, userId)
    }

    /** Os membros lidos pelo `GET /ciclos/{id}/participantes` (só leitura: não mexe no estado de envio). */
    suspend fun gravarMembros(cicloId: UUID, membros: List<MembroDaViagem>) {
        val userId = usuarioAtual() ?: return
        banco.withTransaction {
            val ciclo = cicloDao.buscar(cicloId, userId) ?: return@withTransaction
            if (ciclo.membros != membros) cicloDao.atualizar(ciclo.copy(membros = membros), userId)
        }
    }

    private suspend fun salvarOuAtualizarDia(
        resp: DiaSoftexResponse,
        ciclo: CicloSoftex,
        userId: String,
        contexto: ContextoReconciliacao,
    ) {
        val existente = resp.id?.let { contexto.diaPorBackendId(it) }
            ?: resp.clientId?.let { contexto.diasPorClientId(it).firstOrNull() }
        if (existente != null) {
            // Mudou durante o `GET` (edição que já subiu): fica como está, como
            // a alteração pendente; os gastos da resposta passam um a um pela
            // mesma conferência.
            if (temAlteracaoLocal(existente.syncStatus, existente.deletadoEm) || contexto.mudouNaLeitura(existente)) {
                val atualizado = if (existente.backendId == null && resp.id != null) {
                    atualizarDiaSeMudou(existente, existente.copy(backendId = resp.id), userId, contexto)
                } else {
                    existente
                }
                // Dia com exclusão pendente: nada do servidor entra nele (não revive).
                if (atualizado.deletadoEm == null) {
                    for (g in resp.gastos.orEmpty()) salvarOuAtualizarGasto(g, atualizado, userId, contexto)
                    absorverDuplicatasDeGasto(atualizado, userId, contexto)
                }
                return
            }
            val atualizado = atualizarDiaSeMudou(
                existente,
                existente.copy(
                    backendId = resp.id ?: existente.backendId,
                    data = resp.dataDoDia(), saldo = resp.saldo,
                    cicloId = ciclo.id, syncStatusRaw = SyncStatus.SYNCED.valor, syncError = null,
                ),
                userId,
                contexto,
            )
            for (g in resp.gastos.orEmpty()) salvarOuAtualizarGasto(g, atualizado, userId, contexto)
            absorverDuplicatasDeDia(atualizado, userId, contexto)
            absorverDuplicatasDeGasto(atualizado, userId, contexto)
            return
        }
        val dia = DiaSoftex(
            cicloId = ciclo.id, clientId = resp.clientId ?: UUID.randomUUID().toString(),
            backendId = resp.id, data = resp.dataDoDia(), saldo = resp.saldo,
            syncStatusRaw = SyncStatus.SYNCED.valor,
        )
        if (diaDao.inserir(dia, userId)) contexto.gravarDia(dia)
        for (g in resp.gastos.orEmpty()) salvarOuAtualizarGasto(g, dia, userId, contexto)
    }

    private suspend fun atualizarDiaSeMudou(
        existente: DiaSoftex,
        atualizado: DiaSoftex,
        userId: String,
        contexto: ContextoReconciliacao,
    ): DiaSoftex {
        if (atualizado == existente) return existente
        if (!diaDao.atualizar(atualizado, userId)) return existente
        contexto.gravarDia(atualizado)
        return atualizado
    }

    /** Duplicatas de dia que ficaram (mesmo `clientId`, outro registro): os gastos migram e elas saem. */
    private suspend fun absorverDuplicatasDeDia(dia: DiaSoftex, userId: String, contexto: ContextoReconciliacao) {
        for (outro in contexto.diasPorClientId(dia.clientId)) {
            if (outro.id == dia.id) continue
            for (g in contexto.gastosDoDia(outro.id)) {
                val movido = g.copy(diaId = dia.id)
                if (gastoDao.atualizar(movido, userId)) contexto.gravarGasto(movido)
            }
            diaDao.apagar(outro.id, userId)
            contexto.removerDia(outro.id)
        }
    }

    /**
     * Duplicatas de gasto do dia (mesmo `backendId`, T6): fica a cópia com
     * alteração local; entre elas, a de comprovante guardado, senão a mais
     * antiga. A nota da que sai migra para a que fica antes do delete
     * (docs/comprovante-android.md §5.5): **copiando o arquivo cifrado para um
     * ponteiro novo**, sem decifrar, com o mime. Se a cópia falhar, o ponteiro
     * passa para a que fica — a doadora sai nesta mesma transação, então ele
     * nunca fica dividido entre duas linhas. Os arquivos das que saem ficam
     * para a varredura de órfãos.
     */
    private suspend fun absorverDuplicatasDeGasto(dia: DiaSoftex, userId: String, contexto: ContextoReconciliacao) {
        for (backendId in contexto.gastosDoDia(dia.id).mapNotNull { it.backendId }.toSet()) {
            val iguais = contexto.gastosPorBackendId(backendId)
            if (iguais.size <= 1) continue
            val comAlteracao = iguais.filter { temAlteracaoLocal(it.syncStatus, it.deletadoEm) }
            val candidatos = comAlteracao.ifEmpty { iguais }
            val fica = candidatos.firstOrNull { it.comprovanteDataCriptografado != null }
                ?: candidatos.minByOrNull { it.criadoEm } ?: continue
            var ficaFinal = fica
            if (fica.comprovanteDataCriptografado == null && !fica.comprovanteParaRemover) {
                iguais.firstOrNull { it.id != fica.id && it.comprovanteDataCriptografado != null }?.let { doadora ->
                    val ponteiroDoador = checkNotNull(doadora.comprovanteDataCriptografado)
                    val herdado = notas?.copiar(userId, ponteiroDoador) ?: ponteiroDoador
                    ficaFinal = fica.copy(comprovanteDataCriptografado = herdado, comprovanteMime = doadora.comprovanteMime)
                    if (gastoDao.atualizar(ficaFinal, userId)) contexto.gravarGasto(ficaFinal)
                }
            }
            for (outro in iguais) {
                if (outro.id == ficaFinal.id) continue
                gastoDao.apagar(outro.id, userId)
                contexto.removerGasto(outro.id)
            }
        }
    }

    private suspend fun salvarOuAtualizarGasto(
        resp: GastosDiaResponse,
        dia: DiaSoftex,
        userId: String,
        contexto: ContextoReconciliacao,
    ) {
        val existente = resp.id?.let { contexto.gastoPorBackendId(it) }
            ?: resp.clientId?.let { contexto.gastosPorClientIdNoDia(it, dia.id).firstOrNull() }
        if (existente != null) {
            // Pendente ou mudou durante o `GET` (edição que já subiu e voltou a
            // `synced`): a resposta é mais velha; fora o backendId, só entram o
            // `lancadoPor` e a hora de criação (nunca disputados pela alteração local).
            if (temAlteracaoLocal(existente.syncStatus, existente.deletadoEm) || contexto.mudouNaLeitura(existente)) {
                val comLancadoPor = existente.copiarLancadoPor(resp).comHoraDoServidor(resp)
                val atualizado = if (comLancadoPor.backendId == null && resp.id != null) {
                    comLancadoPor.copy(backendId = resp.id)
                } else {
                    comLancadoPor
                }
                atualizarGastoSeMudou(existente, atualizado, userId, contexto)
                return
            }
            atualizarGastoSeMudou(
                existente,
                existente.copy(
                    backendId = resp.id ?: existente.backendId,
                    titulo = resp.titulo, valor = resp.valor, categoriaRaw = resp.categoria,
                    comprovanteUrl = resp.comprovanteUrl, diaId = dia.id,
                    syncStatusRaw = SyncStatus.SYNCED.valor, syncError = null,
                ).copiarOpenFinance(resp).copiarMoeda(resp).copiarPagoPor(resp).copiarLancadoPor(resp)
                    .comHoraDoServidor(resp),
                userId,
                contexto,
            )
            return
        }
        val novo = GastosDia(
            diaId = dia.id, clientId = resp.clientId ?: UUID.randomUUID().toString(),
            backendId = resp.id, valor = resp.valor, titulo = resp.titulo,
            categoriaRaw = resp.categoria, comprovanteUrl = resp.comprovanteUrl,
            syncStatusRaw = SyncStatus.SYNCED.valor,
        ).copiarOpenFinance(resp).copiarMoeda(resp).copiarPagoPor(resp).copiarLancadoPor(resp)
            .comHoraDoServidor(resp)
        if (gastoDao.inserir(novo, userId)) contexto.gravarGasto(novo)
    }

    private suspend fun atualizarGastoSeMudou(
        existente: GastosDia,
        atualizado: GastosDia,
        userId: String,
        contexto: ContextoReconciliacao,
    ): GastosDia {
        if (atualizado == existente) return existente
        if (!gastoDao.atualizar(atualizado, userId)) return existente
        contexto.gravarGasto(atualizado)
        return atualizado
    }

    // MARK: Escritas locais

    /** Porta das escritas: sem espaço no aparelho **e** sem internet, gravar perderia o dado. */
    private fun garantirGravavel() {
        if (semEspaco() && !estaConectado()) {
            throw if (bancoPassageiro()) ErroSemEspaco(BANCO_PASSAGEIRO_MENSAGEM) else ErroSemEspaco()
        }
    }

    private fun periodoDe(ida: LocalDate, volta: LocalDate): String {
        val f = DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT)
        return "${ida.format(f)} - ${volta.format(f)}"
    }

    override suspend fun criarViagem(destino: String, ida: LocalDate, volta: LocalDate, total: BigDecimal, moeda: String) {
        garantirGravavel()
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        val dias = maxOf(ChronoUnit.DAYS.between(ida, volta).toInt() + 1, 1)
        val saldo = ValoresViagem.diaria(total, dias)
        val ciclo = CicloSoftex(
            userId = userId, valorTotal = total, gastoTotal = BigDecimal.ZERO,
            diaria = saldo, periodo = periodoDe(ida, volta), titulo = LimiteTexto.titulo(destino),
            moeda = moeda,
        )
        banco.withTransaction {
            check(cicloDao.inserir(ciclo, userId))
            repeat(dias) { i ->
                diaDao.inserir(
                    DiaSoftex(cicloId = ciclo.id, data = ida.plusDays(i.toLong()), saldo = saldo),
                    userId,
                )
            }
        }
        pedirEnvio()
    }

    override suspend fun editarViagem(
        cicloId: UUID,
        destino: String,
        ida: LocalDate,
        volta: LocalDate,
        total: BigDecimal,
        moeda: String?,
    ) {
        garantirGravavel()
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        val dias = maxOf(ChronoUnit.DAYS.between(ida, volta).toInt() + 1, 1)
        val saldo = ValoresViagem.diaria(total, dias)
        val datasNovas = (0 until dias).map { ida.plusDays(it.toLong()) }.toSet()
        banco.withTransaction {
            val ciclo = cicloDao.buscar(cicloId, userId)?.takeIf { it.deletadoEm == null }
                ?: throw ViagemApagada()
            // Só o dono muda a viagem e as datas (o motor também não enviaria).
            if (ciclo.ehConvidado) throw SemPermissaoNaViagem()
            var gastoTotal = ciclo.gastoTotal
            val existentes = diaDao.listarDaViagem(cicloId, userId)
            val agora = Instant.now(relogio)
            for (dia in existentes.filter { it.deletadoEm == null }) {
                if (dia.data !in datasNovas) {
                    // Marca mesmo sem backendId (T7): o syncDeletions decide o que enviar.
                    diaDao.atualizar(dia.copy(deletadoEm = agora, syncStatusRaw = SyncStatus.PENDING.valor), userId)
                    for (g in gastoDao.listarDoDia(dia.id, userId).filter { it.deletadoEm == null }) {
                        gastoDao.atualizar(g.copy(deletadoEm = agora, syncStatusRaw = SyncStatus.PENDING.valor), userId)
                        gastoTotal = gastoTotal.subtract(g.valor)
                    }
                }
            }
            val vivas = existentes.filter { it.deletadoEm == null }.map { it.data }.toSet()
            for (nova in datasNovas - vivas) {
                diaDao.inserir(
                    DiaSoftex(cicloId = cicloId, data = nova, saldo = saldo),
                    userId,
                )
            }
            cicloDao.atualizar(
                ciclo.copy(
                    titulo = LimiteTexto.titulo(destino), valorTotal = total, diaria = saldo,
                    periodo = periodoDe(ida, volta), gastoTotal = gastoTotal,
                    moeda = moeda ?: ciclo.moeda,
                    syncStatusRaw = SyncStatus.PENDING.valor, syncError = null,
                ),
                userId,
            )
        }
        pedirEnvio()
    }

    override suspend fun apagarViagem(cicloId: UUID) {
        val userId = usuarioAtual() ?: return
        banco.withTransaction {
            val ciclo = cicloDao.buscar(cicloId, userId) ?: return@withTransaction
            // Só o dono apaga a viagem (sair dela é o `DELETE .../participantes/{id}`).
            if (ciclo.ehConvidado) throw SemPermissaoNaViagem()
            if (ciclo.backendId != null || ciclo.podeTerSidoCriadoNoServidor) {
                // T7: pode já existir no servidor (resposta do POST perdida); o DELETE sobe depois.
                cicloDao.atualizar(
                    ciclo.copy(deletadoEm = Instant.now(relogio), syncStatusRaw = SyncStatus.PENDING.valor),
                    userId,
                )
            } else {
                cicloDao.apagar(cicloId, userId)
            }
        }
        pedirEnvio()
    }

    override suspend fun criarGasto(
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        comprovante: ComprovanteParaGravar?,
        criadoEm: Instant?,
        moedaOriginal: String?,
        valorOriginal: BigDecimal?,
        cotacao: BigDecimal?,
        quemPagou: MarcaQuemPagou,
    ) {
        garantirGravavel()
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        // Nota, transação e limpeza sem cancelamento no meio: sair da tela logo
        // depois do commit não pode apagar a nota de um gasto já gravado. O
        // cancelamento só vale depois; o envio é pedido fora do NonCancellable.
        withContext(NonCancellable) {
            gravarGastoComNota(
                userId, diaId, titulo, valor, categoria, comprovante, criadoEm, moedaOriginal, valorOriginal, cotacao, quemPagou,
            )
        }
        pedirEnvio()
    }

    private suspend fun gravarGastoComNota(
        userId: String,
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        comprovante: ComprovanteParaGravar?,
        criadoEm: Instant?,
        moedaOriginal: String?,
        valorOriginal: BigDecimal?,
        cotacao: BigDecimal?,
        quemPagou: MarcaQuemPagou,
    ) {
        // A nota primeiro (arquivo cifrado): se não deu para proteger, nenhum
        // gasto é salvo sem a nota que a pessoa anexou (como o iOS).
        val ponteiro = comprovante?.let { exigirNotas().gravar(userId, it.bytes) }
        var gravou = false
        try {
            banco.withTransaction {
                val dia = diaDao.buscar(diaId, userId)?.takeIf { it.deletadoEm == null }
                    ?: throw DiaApagado()
                val ciclo = cicloDao.buscar(dia.cicloId, userId)?.takeIf { it.deletadoEm == null }
                    ?: throw DiaApagado()
                val gasto = quemPagou.aplicar(
                    GastosDia(
                        diaId = diaId, valor = valor, titulo = LimiteTexto.titulo(titulo), categoria = categoria,
                        // O `recebidaEm` da fila "sem viagem" (fase 5e); lançamento comum = agora.
                        criadoEm = criadoEm ?: agoraNoBanco(),
                    ).copy(
                        comprovanteDataCriptografado = ponteiro,
                        comprovanteMime = comprovante?.mime ?: GastosDia.MIME_PADRAO,
                        moedaOriginal = moedaOriginal,
                        valorOriginal = valorOriginal,
                        cotacao = cotacao,
                    ),
                )
                if (!gastoDao.inserir(gasto, userId)) return@withTransaction
                cicloDao.atualizar(ciclo.copy(gastoTotal = ciclo.gastoTotal.add(valor)), userId)
                gravou = true
            }
        } catch (e: Throwable) {
            // A linha não foi gravada: o arquivo não pode ficar sem dono.
            ponteiro?.let { notas?.apagar(userId, it) }
            throw e
        }
        if (!gravou) ponteiro?.let { notas?.apagar(userId, it) }
    }

    override suspend fun anexarComprovante(gastoId: UUID, bytes: ByteArray, mime: String) {
        garantirGravavel()
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        val notas = exigirNotas()
        // Como no criarGasto: o cancelamento não interrompe nota, transação e limpeza.
        withContext(NonCancellable) { trocarNota(userId, notas, gastoId, bytes, mime) }
        pedirEnvio()
    }

    private suspend fun trocarNota(userId: String, notas: NotasCifradas, gastoId: UUID, bytes: ByteArray, mime: String) {
        val novo = notas.gravar(userId, bytes)
        var anterior: ComprovanteCifrado? = null
        try {
            banco.withTransaction {
                val gasto = gastoDao.buscar(gastoId, userId)?.takeIf { it.deletadoEm == null }
                    ?: throw GastoApagado()
                anterior = gasto.comprovanteDataCriptografado
                // Gasto parado (P4): a nota mudou, vale tentar já, do zero. Fora
                // disso a troca mantém `tentativas` e o prazo (o backoff segue).
                val base = if (gasto.parou) gasto.copy(syncError = null, tentativas = 0, proximaTentativaEm = null) else gasto
                val atualizado = base.copy(
                    comprovanteDataCriptografado = novo,
                    comprovanteMime = mime,
                    comprovanteParaRemover = false,
                    syncStatusRaw = SyncStatus.PENDING.valor,
                )
                if (!gastoDao.atualizar(atualizado, userId)) throw APIError.ServerError("Gasto não encontrado", "-", 404)
            }
        } catch (e: Throwable) {
            notas.apagar(userId, novo)
            throw e
        }
        // A nota anterior ainda não enviada sai só depois de a linha apontar para a nova.
        anterior?.let { notas.apagar(userId, it) }
    }

    override suspend fun removerComprovante(gastoId: UUID) {
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        withContext(NonCancellable) { removerNota(userId, gastoId) }
        pedirEnvio()
    }

    private suspend fun removerNota(userId: String, gastoId: UUID) {
        var anterior: ComprovanteCifrado? = null
        banco.withTransaction {
            val gasto = gastoDao.buscar(gastoId, userId)?.takeIf { it.deletadoEm == null }
                ?: throw GastoApagado()
            anterior = gasto.comprovanteDataCriptografado
            // Como na troca: gasto parado recomeça do zero; falha comum segue o backoff.
            val base = if (gasto.parou) gasto.copy(syncError = null, tentativas = 0, proximaTentativaEm = null) else gasto
            val atualizado = base.copy(
                comprovanteDataCriptografado = null,
                comprovanteParaRemover = true,
                syncStatusRaw = SyncStatus.PENDING.valor,
            )
            if (!gastoDao.atualizar(atualizado, userId)) throw APIError.ServerError("Gasto não encontrado", "-", 404)
        }
        anterior?.let { ponteiro -> notas?.apagar(userId, ponteiro) }
    }

    override suspend fun lerComprovante(gastoId: UUID): ResultadoLeitura? {
        val userId = usuarioAtual() ?: return null
        val ponteiro = gastoDao.buscar(gastoId, userId)?.comprovanteDataCriptografado ?: return null
        return exigirNotas().ler(userId, ponteiro)
    }

    override suspend fun aplicarOpenFinanceStatus(
        gastoBackendId: Long,
        status: String?,
        match: ExpenseTransactionMatchResponse?,
    ): Boolean {
        val userId = usuarioAtual() ?: return false
        var aplicou = false
        banco.withTransaction {
            // Duplicatas antigas (mesmo `backendId`) recebem o mesmo selo.
            for (gasto in gastoDao.listarPorBackendId(gastoBackendId, userId)) {
                val atualizado = gasto.copy(
                    openFinanceStatusRaw = status ?: GastosDia.OPEN_FINANCE_STATUS_PADRAO,
                    openFinanceMatchBackendId = match?.id,
                    openFinanceTransactionBackendId = match?.cartaoTransacaoId,
                    openFinanceProviderTransactionId = match?.providerTransactionId,
                    openFinanceTransactionDescription = match?.transactionDescription,
                    openFinanceTransactionAmount = match?.transactionAmount,
                    openFinanceTransactionDate = match?.transactionDate,
                    openFinanceMatchScore = match?.score,
                    openFinanceMatchConfirmed = match?.confirmedByUser ?: false,
                )
                if (gastoDao.atualizar(atualizado, userId)) aplicou = true
            }
        }
        return aplicou
    }

    private fun exigirNotas(): NotasCifradas =
        notas ?: throw ErroDeComprovante.FalhaAoProteger(IllegalStateException("notas não configuradas"))

    override suspend fun editarGasto(
        gastoId: UUID,
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        moeda: MoedaDoGasto,
        quemPagou: MarcaQuemPagou,
    ) {
        garantirGravavel()
        val userId = usuarioAtual() ?: throw APIError.ServerError("Usuario nao esta logado", "-", 401)
        banco.withTransaction {
            val gasto = gastoDao.buscar(gastoId, userId)?.takeIf { it.deletadoEm == null }
                ?: throw GastoApagado()
            val diaAntigo = diaDao.buscar(gasto.diaId, userId)
            val diaNovo = diaDao.buscar(diaId, userId)?.takeIf { it.deletadoEm == null }
                ?: throw DiaApagado()
            val ciclo = cicloDao.buscar(diaNovo.cicloId, userId)?.takeIf { it.deletadoEm == null }
                ?: throw DiaApagado()
            val diferenca = valor.subtract(gasto.valor)
            // Gasto parado (P4): o conteúdo mudou, vale tentar já, do zero. Fora
            // disso a edição mantém `tentativas` e o prazo (o backoff segue).
            val base = if (gasto.parou) gasto.copy(tentativas = 0, proximaTentativaEm = null) else gasto
            gastoDao.atualizar(
                quemPagou.aplicar(
                    moeda.aplicar(
                        base.copy(
                            titulo = LimiteTexto.titulo(titulo), valor = valor, categoriaRaw = categoria.valorServidor,
                            diaId = diaId, syncStatusRaw = SyncStatus.PENDING.valor, syncError = null,
                        ),
                    ),
                ),
                userId,
            )
            if (diaAntigo?.id == diaNovo.id) {
                diaDao.atualizar(diaNovo.copy(saldo = diaNovo.saldo.subtract(diferenca)), userId)
            } else {
                diaAntigo?.let { diaDao.atualizar(it.copy(saldo = it.saldo.add(gasto.valor)), userId) }
                diaDao.atualizar(diaNovo.copy(saldo = diaNovo.saldo.subtract(valor)), userId)
            }
            cicloDao.atualizar(ciclo.copy(gastoTotal = ciclo.gastoTotal.add(diferenca)), userId)
        }
        pedirEnvio()
    }

    override suspend fun apagarGasto(gastoId: UUID) {
        val userId = usuarioAtual() ?: return
        var notaSemDono: ComprovanteCifrado? = null
        banco.withTransaction {
            val gasto = gastoDao.buscar(gastoId, userId)?.takeIf { it.deletadoEm == null }
                ?: return@withTransaction
            val dia = diaDao.buscar(gasto.diaId, userId)
            val ciclo = dia?.let { cicloDao.buscar(it.cicloId, userId) }
            if (ciclo != null) cicloDao.atualizar(ciclo.copy(gastoTotal = ciclo.gastoTotal.subtract(gasto.valor)), userId)
            if (gasto.parou && gasto.backendId == null) {
                // Parado (P4) sem `backendId`: o servidor recusou o POST pelo conteúdo,
                // então o gasto não existe lá. Sai do aparelho sem DELETE nem POST de recuperação.
                gastoDao.apagar(gasto.id, userId)
                notaSemDono = gasto.comprovanteDataCriptografado
                return@withTransaction
            }
            // Parado com `backendId`: o DELETE sobe do zero (sem erro, tentativa nem prazo).
            val base = if (gasto.parou) gasto.copy(syncError = null, tentativas = 0, proximaTentativaEm = null) else gasto
            // Sempre marca (com ou sem backendId, T7): o syncDeletions decide.
            gastoDao.atualizar(
                base.copy(deletadoEm = Instant.now(relogio), syncStatusRaw = SyncStatus.PENDING.valor),
                userId,
            )
        }
        notaSemDono?.let { ponteiro -> notas?.apagar(userId, ponteiro) }
        pedirEnvio()
    }

    override suspend fun tentarDeNovoGasto(gastoId: UUID) {
        val userId = usuarioAtual() ?: return
        var voltou = false
        banco.withTransaction {
            val gasto = gastoDao.buscar(gastoId, userId)?.takeIf { it.parou } ?: return@withTransaction
            voltou = gastoDao.atualizar(gasto.com(EstadoSync.tentarDeNovo()), userId)
        }
        if (voltou) pedirEnvioForcado()
    }

    /** `alteracoesNaoEnviadas` do iOS (só o Fechar viagem usa). */
    override suspend fun contarAlteracoesDaViagem(cicloId: UUID): Int {
        val userId = usuarioAtual() ?: return 0
        return cicloDao.contarAlteracoesNaViagem(cicloId, userId)
    }

    private companion object {
        const val LIMITE_VIAGENS = 5
        /** Teto do `limit` de `GET /ciclos/{id}/dias` (`le=100` no servidor). */
        const val LIMITE_DIAS = 100
    }
}

/**
 * Sem espaço no celular (`BancoLocal.semEspacoNoDisco`) e sem internet: gravar
 * agora mostraria o item como salvo e ele sumiria ao fechar o app. O
 * `localizedDescription` do `ErroSemEspaco` do iOS, com "iPhone" → "celular".
 */
class ErroSemEspaco(
    mensagem: String =
        "Sem espaço no celular e sem internet: o gasto se perderia ao fechar o app. Libere espaço ou conecte à internet.",
) : Exception(mensagem)

/**
 * A frase das recusas quando o banco abriu só em memória por um erro
 * passageiro (`BancoLocal.Abertura.aberturaPassageira`): fechar e abrir de
 * novo costuma resolver.
 */
const val BANCO_PASSAGEIRO_MENSAGEM = "Não foi possível abrir seus dados agora. Feche e abra o app de novo."

/**
 * `abrirViagem` não conseguiu ler os dias (sem rede ou falha) e a viagem não
 * tem nenhum dia no aparelho: sem este erro a tela ficaria vazia e muda. A
 * frase é a de rede que as telas já usam (`AuthService.SEM_CONEXAO`).
 */
class ErroLeituraDaViagem(causa: Throwable? = null) : Exception(AuthService.SEM_CONEXAO, causa)
