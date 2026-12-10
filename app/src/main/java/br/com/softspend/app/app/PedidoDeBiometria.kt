package br.com.softspend.app.app

import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import br.com.softspend.app.services.Biometria
import br.com.softspend.app.services.PedidorDeDesbloqueio
import br.com.softspend.app.services.ResultadoBiometria
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * O suporte ao `BiometricPrompt` de uma Activity: se ela ainda nem está
 * visível (`STARTED`), devolve `null` na hora; se já está visível, espera o
 * `RESUMED` (o prompt do sistema não abre antes), acompanha o pedido aberto e,
 * se a tela morrer no meio, responde "cancelou" para ninguém ficar esperando.
 * Um pedido descartado antes de abrir também devolve `null`. Vale para
 * qualquer entrada coberta pelo bloqueio — não só a `MainActivity`.
 */
class PedidoDeBiometria(private val atividade: FragmentActivity) {
    private var desbloqueioPendente: CancellableContinuation<ResultadoBiometria?>? = null
    private var promptAberto: BiometricPrompt? = null

    /** Pede ao sistema uma prova de digital, rosto ou senha; `null` = nenhum pedido abriu. */
    val pedir: PedidorDeDesbloqueio = { sonda ->
        if (!atividade.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            null
        } else {
            val descarte = sonda.descartado
            val (estado, descartado) = combine(atividade.lifecycle.currentStateFlow, descarte) { ciclo, foiDescartado ->
                ciclo to foiDescartado
            }.first { (ciclo, foiDescartado) ->
                foiDescartado || ciclo.isAtLeast(Lifecycle.State.RESUMED) || !ciclo.isAtLeast(Lifecycle.State.STARTED)
            }
            if (!descartado && estado.isAtLeast(Lifecycle.State.RESUMED) && sonda.automatico) {
                // Na partida a frio de uma entrada translúcida no Android 14, RESUMED
                // chega antes de a tarefa tomar o lugar da tela inicial. Se o prompt
                // abre nesse intervalo, o SystemUI vê o launcher por cima e cancela o
                // pedido sozinho. Não há callback pública de "transição terminou"; a
                // pequena espera evita abrir num prompt que o sistema derruba em seguida.
                delay(ESPERA_DA_TRANSICAO_MS)
            }
            if (descartado || descarte.value || !atividade.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                null
            } else {
                withContext(Dispatchers.Main.immediate) {
                    if (sonda.descartado.value) {
                        null
                    } else if (!Biometria.celularTemTrava(atividade)) {
                        ResultadoBiometria.SemTrava
                    } else {
                        suspendCancellableCoroutine<ResultadoBiometria?> { continuacao ->
                            desbloqueioPendente = continuacao
                            val prompt = try {
                                Biometria.pedir(atividade) { resultado ->
                                    promptAberto = null
                                    if (desbloqueioPendente === continuacao) desbloqueioPendente = null
                                    if (continuacao.isActive) continuacao.resume(resultado)
                                }
                            } catch (cancelamento: CancellationException) {
                                if (desbloqueioPendente === continuacao) desbloqueioPendente = null
                                throw cancelamento
                            } catch (_: Exception) {
                                null
                            }
                            if (prompt == null) {
                                if (desbloqueioPendente === continuacao) desbloqueioPendente = null
                                if (continuacao.isActive) continuacao.resume(null)
                            } else if (continuacao.isActive) {
                                sonda.marcarAberto()
                                promptAberto = prompt
                                continuacao.invokeOnCancellation {
                                    if (desbloqueioPendente === continuacao) desbloqueioPendente = null
                                    promptAberto = null
                                    runCatching { prompt.cancelAuthentication() }
                                }
                            } else {
                                runCatching { prompt.cancelAuthentication() }
                            }
                        }
                    }
                }
            }
        }
    }

    /** A tela morreu ou saiu: fecha o pedido e acorda quem esperava como cancelado. */
    fun cancelar() {
        desbloqueioPendente?.takeIf { it.isActive }?.resume(ResultadoBiometria.Cancelou)
        desbloqueioPendente = null
        promptAberto?.let { runCatching { it.cancelAuthentication() } }
        promptAberto = null
    }

    private companion object {
        const val ESPERA_DA_TRANSICAO_MS = 350L
    }
}
