package br.com.softspend.app.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var receiverDoRelogio: BroadcastReceiver? = null

    /** O pedido em andamento: um segundo aviso espera a mesma resposta (um pedido só). */
    private var pedidoPendente: CompletableDeferred<Boolean>? = null

    /**
     * O pedido de `POST_NOTIFICATIONS` (Android 13+, fase 6a): registrado
     * antes do `STARTED`, como o `ActivityResult` exige. Quem decide se e
     * quando pedir é o `AvisosDeDiaria` (uma vez só, no primeiro aviso).
     */
    private val pedirNotificacao = registerForActivityResult(ActivityResultContracts.RequestPermission()) { permitiu ->
        pedidoPendente?.complete(permitiu)
        pedidoPendente = null
    }

    private val pedidor: suspend () -> Boolean = {
        withContext(Dispatchers.Main.immediate) {
            val deferred = pedidoPendente ?: CompletableDeferred<Boolean>().also { novo ->
                pedidoPendente = novo
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pedirNotificacao.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    novo.complete(false)
                    pedidoPendente = null
                }
            }
            deferred.await()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SoftSpendApp
        receiverDoRelogio = app.relogio.registrar(this)
        app.notificacoes.ligarPedido(pedidor)
        val arranqueAlternativo = ArranquesAlternativos.encontrar(this, intent)
        setContent {
            if (arranqueAlternativo != null) {
                arranqueAlternativo.conteudo()
            } else {
                // O tema de Perfil e ajustes: trocar lá vale na hora, no app inteiro (§7.8).
                val preferencia by app.container.guardaTema.tema.collectAsState()
                SoftSpendTema(
                    escuro = when (preferencia) {
                        PreferenciaTema.claro -> false
                        PreferenciaTema.escuro -> true
                        PreferenciaTema.automatico -> isSystemInDarkTheme()
                    },
                ) {
                    NavegacaoApp(
                        authService = app.authService,
                        container = app.container,
                        aoAbrirComSessao = { app.prepararSync() },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // A virada do dia com o app aberto (docs/telas-android.md §2.2).
        (application as SoftSpendApp).relogio.atualizar()
    }

    override fun onDestroy() {
        receiverDoRelogio?.let { unregisterReceiver(it) }
        receiverDoRelogio = null
        (application as SoftSpendApp).notificacoes.desligarPedido(pedidor)
        // A tela morreu com o pedido aberto: quem esperava desiste sem marcar
        // "pedida" (a resposta, se vier, vai para a próxima tela).
        pedidoPendente?.cancel()
        pedidoPendente = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // O tema claro/escuro muda sem recriar (uiMode no configChanges do
        // manifesto); repetir o edge-to-edge troca a cor dos ícones da barra
        // do sistema para acompanhar o tema novo.
        enableEdgeToEdge()
    }
}
