package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val erro: MensagemDeErro? = null,
)

/**
 * O ViewModel do Início (§7.1). Os dados vêm de [observarViagens] — o Room
 * emite de novo a cada escrita e o estado recalcula; o "hoje" vem do
 * [RelogioDoDia], que muda na virada do dia (e refaz o resumo).
 */
class InicioViewModel(
    private val repositorio: Repositorio,
    relogio: RelogioDoDia,
    /** `sync(forcar = true)` (do `SyncManager` em produção; contável nos testes). */
    private val sincronizar: suspend () -> Unit,
) : ViewModel() {

    private val _estado = MutableStateFlow(EstadoInicio(hoje = relogio.hoje.value))
    val estado: StateFlow<EstadoInicio> = _estado.asStateFlow()

    private var escondeDiaTocado: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch { repositorio.atualizar() }
        viewModelScope.launch {
            combine(
                repositorio.observarViagens(),
                relogio.hoje,
                repositorio.estadoDaLeitura,
            ) { viagens, hoje, leitura -> Triple(viagens, hoje, leitura) }
                .collect { (viagens, hoje, leitura) ->
                    val viagem = cicloDoInicio(viagens, hoje)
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
        viewModelScope.launch {
            sincronizar()
            repositorio.atualizar(forcar = true)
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
}
