package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.services.Repositorio
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela Detalhe do gasto desenha (§7.6). */
data class EstadoDetalheGasto(
    /** O gasto vivo com o dia e a viagem; `null` = apagado ou inexistente ("Gasto não encontrado"). */
    val gasto: GastoComViagem? = null,
    /** Antes da primeira leitura do banco (não mostra "Gasto não encontrado" à toa). */
    val carregando: Boolean = true,
    /** O diálogo "Apagar este gasto?" está aberto. */
    val confirmandoApagar: Boolean = false,
    val apagando: Boolean = false,
    /** Falha ao apagar: diálogo "Não deu certo" (o alerta próprio da tela no iOS). */
    val erro: MensagemDeErro? = null,
    /** Apagou: a tela volta. */
    val concluido: Boolean = false,
)

/**
 * O ViewModel do Detalhe do gasto (`DetalheGastoView.swift` do iOS, sem a
 * parte do comprovante, que é da fase 5). Observa o gasto no Room: apagado no
 * sync enquanto a tela está aberta vira "Gasto não encontrado".
 */
class DetalheGastoViewModel(
    private val repositorio: Repositorio,
    salvo: SavedStateHandle,
) : ViewModel() {

    private val gastoId: UUID? = salvo.get<String>(ARG_GASTO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoDetalheGasto(carregando = gastoId != null))
    val estado: StateFlow<EstadoDetalheGasto> = _estado.asStateFlow()

    init {
        val id = gastoId
        if (id != null) {
            viewModelScope.launch {
                repositorio.observarGasto(id).collect { atual ->
                    _estado.update { it.copy(gasto = atual, carregando = false) }
                }
            }
        }
    }

    /** "Apagar gasto": pede confirmação antes. */
    fun pedirApagar() {
        if (_estado.value.apagando || _estado.value.gasto == null) return
        _estado.update { it.copy(confirmandoApagar = true) }
    }

    fun cancelarApagar() {
        _estado.update { it.copy(confirmandoApagar = false) }
    }

    /** "Apagar gasto" do diálogo. `apagando` liga antes da corrotina (o segundo toque não faz nada). */
    fun confirmarApagar() {
        val id = gastoId ?: return
        if (_estado.value.apagando) return
        _estado.update { it.copy(confirmandoApagar = false, apagando = true) }
        viewModelScope.launch {
            try {
                repositorio.apagarGasto(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(apagando = false, erro = ERRO_AO_APAGAR) }
                return@launch
            }
            _estado.update { it.copy(apagando = false, concluido = true) }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        /** Argumento da rota `gasto/{gastoId}`. */
        const val ARG_GASTO_ID = "gastoId"

        val ERRO_AO_APAGAR = MensagemDeErro(
            titulo = "Não deu certo",
            mensagem = "Não foi possível apagar o gasto. Tente novamente.",
        )
    }
}
