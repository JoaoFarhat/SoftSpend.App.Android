package br.com.softspend.app.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import br.com.softspend.app.scenes.BloqueioView
import br.com.softspend.app.services.BloqueioDoApp
import kotlinx.coroutines.launch

/**
 * Envelope de uma entrada do app com a cortina do bloqueio. O [conteudo] fica
 * sempre composto (nada digitado se perde) e, ao trancar, o primeiro pedido de
 * desbloqueio sai sozinho uma vez; cancelou, a pessoa toca em "Desbloquear".
 */
@Composable
fun ConteudoComBloqueio(
    bloqueio: BloqueioDoApp,
    pedido: PedidoDeBiometria,
    aoVoltar: () -> Unit,
    aoSair: () -> Unit,
    conteudo: @Composable () -> Unit,
) {
    val trancado by bloqueio.trancado.collectAsState()
    val escopo = rememberCoroutineScope()
    LaunchedEffect(trancado) {
        if (trancado && bloqueio.devePedirSozinho()) bloqueio.desbloquear(pedido.pedir)
    }
    BloqueioView(
        trancado = trancado,
        aoDesbloquear = { escopo.launch { bloqueio.desbloquear(pedido.pedir) } },
        aoVoltar = aoVoltar,
        aoSair = aoSair,
        conteudo = conteudo,
    )
}
