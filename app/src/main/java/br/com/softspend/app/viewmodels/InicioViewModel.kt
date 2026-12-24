package br.com.softspend.app.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.comoLocalDate
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.FilaDeComprasAguardandoViagem
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.ViagemDoDia
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** O que a tela do Início desenha (um `data class` imutável, §4). */
data class EstadoInicio(
    val hoje: LocalDate,
    /** A viagem do início (`cicloInicio` do iOS); `null` quando não há. */
    val viagem: Viagem? = null,
    /** `null` enquanto não há viagem (o vazio/carregando decide o que mostrar). */
    val resumo: ResumoViagem? = null,
    /** Gastos de hoje, do mais recente ao mais antigo. */
    val gastosDeHoje: List<Gasto> = emptyList(),
    /** Barra do dia tocada; some sozinha depois de 4 s. */
    val diaTocado: DiaResumo? = null,
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    val erro: MensagemDeErro? = null,
    /** A fila "sem viagem" do usuário (§10.3), da mais recente à mais antiga. */
    val comprasFila: List<CompraAguardandoViagem> = emptyList(),
    /** O arquivo da fila existe mas não leu; a tela troca o aviso da fila pelo "Tentar de novo". */
    val leituraDaFilaFalhou: Boolean = false,
    /** A folha "Compras sem viagem" está aberta. */
    val filaAberta: Boolean = false,
    /** O destino do "Lançar em …" de cada compra, resolvido ao abrir a folha. */
    val destinosCompras: Map<UUID, ViagemDoDia.Destino> = emptyMap(),
)

/**
 * O ViewModel do Início (§7.1). Os dados vêm de [observarViagemDoInicio] — o
 * Room observa só a viagem escolhida com dias e gastos (a escolha entre elas
 * lê só os intervalos) e o estado recalcula a cada escrita; o "hoje" vem do
 * [RelogioDoDia], que muda na virada do dia (e refaz o resumo). A fila
 * "sem viagem" vem do JSON (§10) — não do banco — e é relida por
 * [recarregarFila] na abertura e na retomada da tela.
 */
class InicioViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
    /** A fila "sem viagem" (§10.1); `null` nos testes que não a usam. */
    private val fila: FilaDeComprasAguardandoViagem? = null,
    /** O usuário logado (`AuthService.usuarioAtual?.id`); sem usuário, a fila lê como vazia. */
    private val usuarioId: () -> String? = { null },
    /** `BancoLocal.Abertura.semEspacoNoDisco` — recusa do "Lançar" antes de gravar. */
    private val semEspaco: () -> Boolean = { false },
    /** `BancoLocal.Abertura.aberturaPassageira` — a recusa diz para fechar e abrir o app. */
    private val bancoPassageiro: () -> Boolean = { false },
    /** Onde roda a leitura/gravação do JSON da fila (o teste troca). */
    private val despachanteIO: CoroutineDispatcher = Dispatchers.IO,
    /** `sync(forcar = true)` (do `SyncManager` em produção; contável nos testes). */
    private val sincronizar: suspend () -> Unit,
) : ViewModel() {

    /** O fuso do celular, o mesmo do [RelogioDoDia], lido na hora de cada conta (nunca guardado: docs/fuso-horario.md §3). */
    private val fuso: () -> ZoneId = relogio::fusoAgora

    private val _estado = MutableStateFlow(EstadoInicio(hoje = relogio.hoje.value))
    val estado: StateFlow<EstadoInicio> = _estado.asStateFlow()

    /** Serializa reler+publicar a fila para uma releitura antiga não pisar numa nova. */
    private val travaDaFila = Mutex()

    private var escondeDiaTocado: Job? = null
    private var leitura: Job? = null

    init {
        viewModelScope.launch {
            try {
                lerDoServidor(forcar = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
        coletarViagemDoInicio()
        recarregarFila()
    }

    /**
     * Relê a lista de viagens e, ao mesmo tempo, os dias e gastos da viagem do
     * Início já guardada no aparelho (o `loadCiclos` do iOS, PR #343): sem
     * isso, um gasto lançado ou apagado em outro aparelho só apareceria ao
     * abrir a viagem pela aba Viagens. Só a falha da lista sobe (o diálogo);
     * a dos dias fica no log, e uma não interrompe a outra.
     */
    private suspend fun lerDoServidor(forcar: Boolean) {
        val falhaDaLista = coroutineScope {
            val lista = async {
                try {
                    repositorio.atualizar(forcar = forcar)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }
            }
            val dias = async { lerDiasDaViagemDoInicio() }
            dias.await()
            lista.await()
        }
        falhaDaLista?.let { throw it }
    }

    /** Falha aqui não abre diálogo: a lista já avisa erro do servidor e, sem rede, o Início fica calado. */
    private suspend fun lerDiasDaViagemDoInicio() {
        try {
            // A viagem vem da coleta que já alimenta a tela (sem abrir outro observador do banco).
            val viagem = _estado.first { it.viagem != null || it.leituraFalhou || !it.carregando }.viagem ?: return
            repositorio.abrirViagem(viagem.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Só o tipo do erro: nada de título, valor ou mensagem do servidor.
            Log.w(TAG, "dias da viagem do Início não foram relidos (${e::class.simpleName})")
        }
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        coletarViagemDoInicio()
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun coletarViagemDoInicio() {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            combine(
                repositorio.observarViagemDoInicio(relogio.hoje),
                relogio.hoje,
                repositorio.estadoDaLeitura,
            ) { viagem, hoje, leitura -> Triple(viagem, hoje, leitura) }
                .capturarErroDeLeitura {
                    _estado.update { atual ->
                        atual.copy(
                            erro = ERRO_LER_DADOS,
                            leituraFalhou = true,
                            carregando = false,
                        )
                    }
                }
                .collect { (viagem, hoje, leitura) ->
                    val resumo = viagem?.let { ResumoViagem(it, hoje) }
                    _estado.update { atual ->
                        atual.copy(
                            hoje = hoje,
                            viagem = viagem,
                            resumo = resumo,
                            gastosDeHoje = gastosDeHoje(viagem, hoje),
                            // A barra tocada de um dia que mudou de estado segue a data.
                            diaTocado = atual.diaTocado?.let { tocado ->
                                resumo?.dias?.firstOrNull { it.data == tocado.data }
                            },
                            carregando = leitura.carregando,
                        )
                    }
                }
        }
    }

    /**
     * Relê a fila "sem viagem" (§10.1): na abertura do Início e quando a tela
     * volta à frente (a fila pode ter recebido compras em segundo plano). Da
     * mais recente à mais antiga, como o `recarregarFila` do iOS.
     */
    fun recarregarFila() {
        viewModelScope.launch { relerEPublicarFila() }
    }

    /** Lê o JSON no [despachanteIO]; a ordenação da tela continua da mais recente à mais antiga. */
    private suspend fun lerComprasDaFila(): List<CompraAguardandoViagem> {
        val f = fila ?: return emptyList()
        val id = usuarioId() ?: return emptyList()
        return withContext(despachanteIO) {
            f.ler(id).sortedByDescending { it.recebidaEm }
        }
    }

    /**
     * Relê e publica numa trava: uma leitura antiga não pisa no resultado de
     * uma mais nova. Arquivo ilegível **não** apaga as compras já mostradas —
     * a tela troca o aviso da fila pelo "Tentar de novo" até uma leitura dar certo.
     */
    private suspend fun relerEPublicarFila() {
        travaDaFila.withLock {
            try {
                val compras = lerComprasDaFila()
                _estado.update { it.copy(comprasFila = compras, leituraDaFilaFalhou = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(leituraDaFilaFalhou = true) }
            }
        }
    }

    /**
     * O "Ver" do aviso: abre a folha já com o destino de cada compra — o
     * `destinoNoDia` lê o **banco** (§10.2), não o estado da tela, que pode
     * ainda não ter carregado.
     */
    fun abrirFila() {
        viewModelScope.launch {
            try {
                // A data de cada compra no fuso do celular no momento de lançar (§3, item 6).
                val fusoAgora = fuso()
                val compras = _estado.value.comprasFila
                val datas = compras.map { it.recebidaEm.comoLocalDate(fusoAgora) }.distinct()
                val destinosPorData = datas.mapNotNull { data ->
                    repositorio.destinoNoDia(data, fusoAgora)?.let { data to it }
                }.toMap()
                val destinos = compras.mapNotNull { compra ->
                    destinosPorData[compra.recebidaEm.comoLocalDate(fusoAgora)]?.let { compra.id to it }
                }.toMap()
                _estado.update { it.copy(destinosCompras = destinos, filaAberta = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update {
                    it.copy(
                        destinosCompras = emptyMap(),
                        filaAberta = false,
                        erro = ERRO_LER_DADOS,
                    )
                }
            }
        }
    }

    fun fecharFila() {
        _estado.update { it.copy(filaAberta = false) }
    }

    /** "Descartar" confirmado: sai da fila; a tela fecha a folha quando a fila esvazia. */
    fun descartar(compra: CompraAguardandoViagem) {
        viewModelScope.launch {
            try {
                val removeu = fila?.let { f ->
                    withContext(despachanteIO) { f.remover(compra.id) }
                } ?: true
                if (!removeu) {
                    _estado.update { it.copy(erro = ERRO_AO_DESCARTAR) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = ERRO_AO_DESCARTAR) }
            }
            relerEPublicarFila()
        }
    }

    /**
     * "Lançar em …" (§10.3): o item sai da fila antes de gravar; falha da
     * remoção → diálogo de erro sem gasto, falha da gravação → a compra volta.
     * Depois pede o envio, como o iOS.
     */
    fun lancar(compra: CompraAguardandoViagem) {
        val f = fila ?: return
        val dia = _estado.value.destinosCompras[compra.id]?.dia ?: return
        viewModelScope.launch {
            try {
                withContext(despachanteIO) {
                    ViagemDoDia.lancar(compra, dia, repositorio, f, bancoPassageiro = bancoPassageiro, semEspaco = semEspaco)
                }
                sincronizar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
            relerEPublicarFila()
        }
    }

    /** Gastos vivos do dia de hoje na viagem do início, do mais recente ao mais antigo. */
    private fun gastosDeHoje(viagem: Viagem?, hoje: LocalDate): List<Gasto> =
        viagem?.dias.orEmpty()
            .filter { it.data == hoje }
            .flatMap { it.gastos }
            .sortedByDescending { it.criadoEm }

    /** Tocar numa barra mostra o total do dia por 4 s; na mesma, esconde. */
    fun tocarDia(dia: DiaResumo) {
        escondeDiaTocado?.cancel()
        if (_estado.value.diaTocado?.data == dia.data) {
            _estado.update { it.copy(diaTocado = null) }
            return
        }
        _estado.update { it.copy(diaTocado = dia) }
        escondeDiaTocado = viewModelScope.launch {
            delay(4_000)
            _estado.update { if (it.diaTocado?.data == dia.data) it.copy(diaTocado = null) else it }
        }
    }

    /** Puxar para atualizar: `sync(forcar = true)` e a releitura do servidor; sem internet não mostra erro. */
    fun puxarParaAtualizar() {
        if (_estado.value.leituraFalhou) tentarLerDeNovo()
        viewModelScope.launch {
            try {
                sincronizar()
                lerDoServidor(forcar = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
    }

    /** Apaga o gasto (sem confirmação, como o iOS). Falha → diálogo de erro. */
    fun apagarGasto(gastoId: UUID) {
        viewModelScope.launch {
            try {
                repositorio.apagarGasto(gastoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        private const val TAG = "InicioViewModel"

        val ERRO_AO_DESCARTAR = MensagemDeErro(
            titulo = "Não deu certo",
            mensagem = "Não foi possível descartar esta compra. Tente de novo.",
        )
    }
}
