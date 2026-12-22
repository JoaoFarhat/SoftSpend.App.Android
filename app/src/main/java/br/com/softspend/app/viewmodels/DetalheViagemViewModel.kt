package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.services.Repositorio
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que o Detalhe da viagem desenha além da lista (§7.7): o menu "Ações da viagem" e o excluir. */
data class EstadoDetalheViagem(
    /** `null` = apagada (o menu some, como o `if let ciclo` do iOS). */
    val viagem: Viagem? = null,
    /** Antes da primeira leitura do banco. */
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    /** O diálogo "Excluir {Cidade}?" está aberto. */
    val confirmandoExcluir: Boolean = false,
    val excluindo: Boolean = false,
    val erro: MensagemDeErro? = null,
    /** Excluiu: a tela volta. */
    val concluido: Boolean = false,
) {
    /**
     * O botão "Convidar": só o dono, e só depois que a viagem subiu (o
     * convite é gerado no servidor pelo id dela de lá).
     */
    val podeConvidar: Boolean
        get() = viagem != null && viagem.papel == PapelNaViagem.DONO && viagem.backendId != null

    /** "Excluir Cuiabá?" (ou "Excluir viagem?"). */
    val tituloExcluir: String
        get() = "Excluir ${viagem?.let { nomeCidade(it.titulo) }?.ifEmpty { null } ?: "viagem"}?"
}

/**
 * O ViewModel do Detalhe da viagem (`DetalheViagemView` do `ViagensView.swift`):
 * a lista é a de [TodosGastosViewModel] com o mesmo `cicloId`; aqui ficam o
 * `abrirViagem` ao abrir (sem trocar a viagem do Início) e o "Excluir viagem".
 */
class DetalheViagemViewModel(
    private val repositorio: Repositorio,
    salvo: SavedStateHandle,
    /** Cada volta do app ao primeiro plano ([PrimeiroPlano.voltas]): relê a viagem aberta. */
    voltasAoPrimeiroPlano: Flow<Unit> = emptyFlow(),
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoDetalheViagem(carregando = cicloId != null))
    val estado: StateFlow<EstadoDetalheViagem> = _estado.asStateFlow()

    /** A coleta da viagem em andamento: recomeçada pelo "Tentar de novo". */
    private var leitura: Job? = null

    init {
        val id = cicloId
        if (id != null) {
            viewModelScope.launch { reler(id) }
            iniciarColetaViagem(id)
            // A mesma regra do iPhone: relê ao abrir e a cada volta ao primeiro plano.
            viewModelScope.launch { voltasAoPrimeiroPlano.collect { reler(id) } }
        }
    }

    /** A viagem inteira do servidor (viagem, membros, dias e gastos). */
    private suspend fun reler(id: UUID) {
        try {
            repositorio.relerViagem(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Com dias no aparelho o repositório não propaga (§6.3); o
            // que chega aqui é o "sem nada para mostrar": vira diálogo.
            _estado.update { it.copy(erro = e.paraErro()) }
        }
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        val id = cicloId ?: return
        iniciarColetaViagem(id)
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun iniciarColetaViagem(id: UUID) {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            repositorio.observarViagem(id)
                .capturarErroDeLeitura {
                    _estado.update {
                        it.copy(carregando = false, leituraFalhou = true, erro = ERRO_LER_DADOS)
                    }
                }
                .collect { viagem -> _estado.update { it.copy(viagem = viagem, carregando = false) } }
        }
    }

    /** "Excluir viagem" do menu: pede confirmação antes. */
    fun pedirExcluir() {
        if (_estado.value.viagem == null || _estado.value.excluindo) return
        _estado.update { it.copy(confirmandoExcluir = true) }
    }

    fun cancelarExcluir() {
        _estado.update { it.copy(confirmandoExcluir = false) }
    }

    /** "Excluir viagem" do diálogo. Falha → diálogo de erro (§6.3.1). */
    fun confirmarExcluir() {
        val id = cicloId ?: return
        if (_estado.value.excluindo) return
        _estado.update { it.copy(confirmandoExcluir = false, excluindo = true) }
        viewModelScope.launch {
            try {
                repositorio.apagarViagem(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(excluindo = false, erro = e.paraErro()) }
                return@launch
            }
            _estado.update { it.copy(excluindo = false, concluido = true) }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        /** Argumento da rota `viagem/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"
    }
}
