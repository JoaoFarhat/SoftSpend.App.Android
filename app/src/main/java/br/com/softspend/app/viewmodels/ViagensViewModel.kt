package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.GruposViagens
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import br.com.softspend.app.models.gruposViagens
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela de Viagens desenha (§7.2). */
data class EstadoViagens(
    val hoje: LocalDate,
    val agora: Viagem? = null,
    val proximas: List<Viagem> = emptyList(),
    val anteriores: List<Viagem> = emptyList(),
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    val erro: MensagemDeErro? = null,
)

/**
 * O ViewModel de Viagens. Separar agora/próximas/anteriores é o
 * [gruposViagens] puro; abrir uma viagem lê os dias dela no servidor sem
 * trocar a viagem do Início.
 */
class ViagensViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
) : ViewModel() {

    private val _estado = MutableStateFlow(EstadoViagens(hoje = relogio.hoje.value))
    val estado: StateFlow<EstadoViagens> = _estado.asStateFlow()

    private var leitura: Job? = null

    init {
        viewModelScope.launch {
            try {
                repositorio.atualizar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
        coletarViagens()
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        coletarViagens()
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun coletarViagens() {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            combine(repositorio.observarViagens(), relogio.hoje, repositorio.estadoDaLeitura) { v, h, l ->
                Triple(v, h, l)
            }.capturarErroDeLeitura {
                _estado.update {
                    it.copy(
                        erro = ERRO_LER_DADOS,
                        leituraFalhou = true,
                        carregando = false,
                    )
                }
            }.collect { (viagens, hoje, leitura) ->
                // O fuso só serve ao ano do `periodo` de viagem sem dias; lido na hora.
                val fuso = relogio.fusoAgora()
                val agora = cicloDoInicio(viagens, hoje, fuso)
                val grupos: GruposViagens = gruposViagens(viagens, agora, hoje, fuso)
                _estado.update {
                    it.copy(
                        hoje = hoje, agora = agora, proximas = grupos.proximas,
                        anteriores = grupos.anteriores, carregando = leitura.carregando,
                    )
                }
            }
        }
    }

    /** Abrir uma viagem lê os dias dela no servidor; **não** troca a do início. */
    fun abrirViagem(cicloId: UUID) {
        viewModelScope.launch {
            try {
                repositorio.abrirViagem(cicloId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
    }

    /** A última linha das "Anteriores" apareceu: carrega a próxima página (uma vez por página). */
    fun carregarMaisViagens() {
        viewModelScope.launch {
            try {
                repositorio.carregarMaisViagens()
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
