package br.com.softspend.app.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import br.com.softspend.app.scenes.BloqueioView
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.PedidorDeDesbloqueio
import br.com.softspend.app.services.ResultadoBiometria
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * Envelope de uma entrada do app com a cortina do bloqueio. O [conteudo] fica
 * sempre composto (nada digitado se perde) e, ao trancar, o primeiro pedido de
 * desbloqueio sai sozinho uma vez; cancelou, a pessoa toca em "Desbloquear".
 */
@Composable
fun ConteudoComBloqueio(
    bloqueio: BloqueioDoApp,
    pedir: PedidorDeDesbloqueio,
    aoVoltar: () -> Unit,
    aoSair: () -> Unit,
    conteudo: @Composable () -> Unit,
) {
    val trancado by bloqueio.trancado.collectAsState()
    val escopo = rememberCoroutineScope()
    LaunchedEffect(trancado) {
        if (trancado && bloqueio.devePedirSozinho()) desbloquearSemDerrubar(bloqueio, pedir, automatico = true)
    }
    BloqueioView(
        trancado = trancado,
        aoDesbloquear = { escopo.launch { desbloquearSemDerrubar(bloqueio, pedir) } },
        aoVoltar = aoVoltar,
        aoSair = aoSair,
        conteudo = conteudo,
    )
}

private suspend fun desbloquearSemDerrubar(
    bloqueio: BloqueioDoApp,
    pedir: PedidorDeDesbloqueio,
    automatico: Boolean = false,
): ResultadoBiometria? =
    try {
        if (automatico) bloqueio.desbloquearSozinho(pedir) else bloqueio.desbloquear(pedir)
    } catch (cancelamento: CancellationException) {
        throw cancelamento
    } catch (_: Exception) {
        null
    }
