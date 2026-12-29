package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.fraseFechamento
import br.com.softspend.app.models.intervaloViagem
import br.com.softspend.app.models.nomeArquivoExportacao
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.models.periodoPorExtenso
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.EsperaComTeto
import br.com.softspend.app.services.PastaDeRelatorios
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.fusoDoCelular
import java.io.File
import java.math.BigDecimal
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** O relatório gravado em `cacheDir/relatorios/`, esperando a folha de compartilhar. */
data class ArquivoRelatorio(val arquivo: File, val formato: FormatoExportacao)

/** O que o Fechar viagem desenha (docs/telas-android.md §7.4). */
data class EstadoFecharViagem(
    /** `null` = apagada (ou ainda lendo): o botão "Gerar e compartilhar" fica desligado. */
    val viagem: Viagem? = null,
    /** "Cuiabá, 20 a 25 de julho" (ou "Viagem"). */
    val cidadeEPeriodo: String = "Viagem",
    val gastoTotal: BigDecimal = BigDecimal.ZERO,
    val total: BigDecimal = BigDecimal.ZERO,
    val frase: String = fraseFechamento(BigDecimal.ZERO, BigDecimal.ZERO, 0),
    /** Gastos vivos da viagem; [comFoto] + [semFoto] = [totalGastos]. */
    val totalGastos: Int = 0,
    val comFoto: Int = 0,
    val semFoto: Int = 0,
    val formato: FormatoExportacao = FormatoExportacao.PDF,
    val exportando: Boolean = false,
    /** Pronto para compartilhar: a tela abre a folha e chama [FecharViagemViewModel.compartilhamentoAberto]. */
    val arquivoPronto: ArquivoRelatorio? = null,
    /** Com valor, o diálogo "N alterações ainda não foram enviadas…" está aberto. */
    val pendencias: Int? = null,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    val erro: MensagemDeErro? = null,
) {
    val podeGerar: Boolean get() = viagem != null && !exportando
}

/** Saída do [FecharViagemViewModel.exportarCiclo] (`ResultadoExportacao` do iOS, sem o `.bloqueado` da fase 8). */
sealed interface ResultadoExportacao {
    data class Arquivo(val arquivo: ArquivoRelatorio) : ResultadoExportacao
    /** N dias/gastos não enviados ficariam fora do relatório: a tela pergunta antes. */
    data class Pendencias(val quantidade: Int) : ResultadoExportacao
}

/**
 * O ViewModel do Fechar viagem (`FecharViagemView.swift` + o `exportarCiclo` do
 * `CiclosViewModel.swift` do iOS): resumo, checklist, formato e a geração do
 * relatório com pendências.
 *
 * - [sincronizar]: o `sync(forcar = true)` antes de exportar, que roda no
 *   escopo do `SyncManager` (produção: `pedirSync(forcar = true)`) e nunca é
 *   cancelado por esta tela ([EsperaComTeto]).
 * - [pastaCache]: o `cacheDir` do app (o relatório vai em `relatorios/`).
 * - [tetoSync]: 20 s em produção; os testes injetam.
 */
class FecharViagemViewModel(
    private val repositorio: Repositorio,
    private val hoje: StateFlow<LocalDate>,
    private val api: ExportarAPI,
    private val sincronizar: () -> Job,
    private val pastaCache: File,
    salvo: SavedStateHandle,
    private val tetoSync: Duration = 20.seconds,
    private val despachoDeArquivo: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoFecharViagem())
    val estado: StateFlow<EstadoFecharViagem> = _estado.asStateFlow()

    /** A geração em andamento (a `tarefa` do iOS): sair da tela cancela. */
    private var tarefa: Job? = null

    /** A coleta da viagem em andamento: recomeçada pelo "Tentar de novo". */
    private var leitura: Job? = null

    init {
        val id = cicloId
        if (id != null) coletarViagem(id)
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        val id = cicloId ?: return
        coletarViagem(id)
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun coletarViagem(id: UUID) {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            combine(repositorio.observarViagem(id), hoje) { viagem, dia -> viagem to dia }
                .capturarErroDeLeitura {
                    _estado.update { it.copy(leituraFalhou = true, erro = ERRO_LER_DADOS) }
                }
                .collect { (viagem, dia) -> _estado.update { it.comViagem(viagem, dia) } }
        }
    }

    fun escolherFormato(formato: FormatoExportacao) {
        _estado.update { it.copy(formato = formato) }
    }

    /**
     * "Gerar e compartilhar" (e o "Gerar assim mesmo" do diálogo, com
     * [aceitarPendencias]). O segundo toque enquanto gera não faz nada.
     */
    fun exportar(aceitarPendencias: Boolean = false) {
        val id = cicloId ?: return
        val atual = _estado.value
        if (!atual.podeGerar) return
        val formato = atual.formato
        _estado.update { it.copy(exportando = true, pendencias = null) }
        tarefa = viewModelScope.launch {
            val resultado = try {
                exportarCiclo(id, formato, aceitarPendencias)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _estado.update { it.copy(exportando = false, erro = mensagemDoExportar(e)) }
                return@launch
            }
            ensureActive()
            _estado.update {
                when (resultado) {
                    is ResultadoExportacao.Arquivo -> it.copy(exportando = false, arquivoPronto = resultado.arquivo)
                    // O `exportando` já solto para o botão não ficar girando atrás do diálogo.
                    is ResultadoExportacao.Pendencias -> it.copy(exportando = false, pendencias = resultado.quantidade)
                }
            }
        }
    }

    /** "Cancelar" do diálogo de pendências: não gera. */
    fun cancelarPendencias() {
        _estado.update { it.copy(pendencias = null) }
    }

    /** A folha de compartilhar abriu (ou falhou ao abrir): solta o arquivo do estado. */
    fun compartilhamentoAberto() {
        _estado.update { it.copy(arquivoPronto = null) }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    /**
     * Saiu da tela no meio da geração (voltou ou abriu "Resolver"): cancela e
     * solta o estado aqui; a corrotina cancelada não escreve mais nele (o
     * `onDisappear` do iOS). O sync que ela esperava segue sozinho.
     */
    fun sairDaTela() {
        tarefa?.cancel()
        tarefa = null
        _estado.update { it.copy(exportando = false) }
    }

    /**
     * O `exportarCiclo` do iOS, na mesma ordem (§7.4):
     * 1. com alteração não enviada (ou sem `backendId`) e sem aceitar
     *    pendências: sync forçado, esperado no máximo [tetoSync];
     * 2. sem `backendId` depois disso: o erro de exportação sem envio do iOS;
     * 3. sobrando alterações e sem aceitar: devolve [ResultadoExportacao.Pendencias] sem exportar;
     * 4. baixa o relatório e grava em `relatorios/`.
     */
    internal suspend fun exportarCiclo(
        id: UUID,
        formato: FormatoExportacao,
        aceitarPendencias: Boolean,
    ): ResultadoExportacao {
        if (!aceitarPendencias) {
            val antes = repositorio.observarViagem(id).first()
            if (antes?.backendId == null || repositorio.contarAlteracoesDaViagem(id) > 0) {
                EsperaComTeto.esperar(tetoSync, sincronizar)
            }
        }

        // Relida depois do sync: o `backendId` pode ter acabado de chegar.
        val viagem = repositorio.observarViagem(id).first()
        val backendId = viagem?.backendId
            ?: throw APIError.ServerError(VIAGEM_NAO_ENVIADA, "-", 400)

        if (!aceitarPendencias) {
            val pendentes = repositorio.contarAlteracoesDaViagem(id)
            if (pendentes > 0) return ResultadoExportacao.Pendencias(pendentes)
        }

        // O nome sai antes do download: o corpo já desce direto para o
        // arquivo em `relatorios/` (streaming, sem `ByteArray` na memória).
        val nome = nomeArquivoExportacao(viagem.titulo, formato)
        val arquivo = withContext(despachoDeArquivo) {
            api.exportarCiclo(backendId, formato) { entrada, tamanho ->
                PastaDeRelatorios.gravar(pastaCache, nome, entrada, tamanho)
            }
        }
        return ResultadoExportacao.Arquivo(ArquivoRelatorio(arquivo, formato))
    }

    companion object {
        /** Argumento da rota `fechar_viagem/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"

        /** A mensagem do iOS (`statusCode 400`). */
        const val VIAGEM_NAO_ENVIADA = "A viagem ainda não foi enviada. Conecte-se à internet e tente de novo."
        const val TITULO_SEM_CONEXAO = "Sem conexão"
        const val MENSAGEM_SEM_CONEXAO = "Você precisa estar online para exportar o relatório."

        /**
         * Sem internet: "Sem conexão" (o `.notConnectedToInternet` do iOS).
         * Tempo esgotado: a frase "sem conexão" do app (a do `URLError` do
         * iOS viria em inglês aqui). `APIError` (inclusive o `403
         * subscription_required` da fase 4) e o resto: o diálogo de erro comum.
         */
        fun mensagemDoExportar(erro: Throwable): MensagemDeErro = when (erro) {
            is UnknownHostException, is ConnectException, is NoRouteToHostException ->
                MensagemDeErro(titulo = TITULO_SEM_CONEXAO, mensagem = MENSAGEM_SEM_CONEXAO)
            is SocketTimeoutException -> MensagemDeErro(mensagem = AuthService.SEM_CONEXAO)
            else -> erro.paraErro()
        }
    }
}

/** Recalcula o resumo e a checklist a partir da viagem (o `body` do iOS). */
private fun EstadoFecharViagem.comViagem(viagem: Viagem?, hoje: LocalDate): EstadoFecharViagem {
    val resumo = ResumoViagem(viagem, hoje)
    val gastos = viagem?.dias.orEmpty().flatMap { it.gastos }
    val semFoto = gastos.count { !it.comprovanteAnexado }
    return copy(
        viagem = viagem,
        cidadeEPeriodo = viagem?.let { cidadeEPeriodoFechamento(it) } ?: "Viagem",
        gastoTotal = resumo.gastoTotal,
        total = resumo.total,
        frase = fraseFechamento(resumo.gastoTotal, resumo.total, resumo.diasEstourados),
        totalGastos = gastos.size,
        comFoto = gastos.size - semFoto,
        semFoto = semFoto,
    )
}

/** "Cuiabá, 20 a 25 de julho". */
private fun cidadeEPeriodoFechamento(viagem: Viagem): String {
    val (ini, fim) = intervaloViagem(viagem, fusoDoCelular()) ?: return nomeCidade(viagem.titulo)
    return "${nomeCidade(viagem.titulo)}, ${periodoPorExtenso(ini, fim)}"
}
