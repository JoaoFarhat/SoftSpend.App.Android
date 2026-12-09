package br.com.softspend.app.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import br.com.softspend.app.scenes.BloqueioView
import br.com.softspend.app.services.Biometria
import br.com.softspend.app.services.ResultadoBiometria
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * `FragmentActivity` (e não só `ComponentActivity`) por causa do
 * `BiometricPrompt` do bloqueio do app, que vive num fragmento.
 */
class MainActivity : FragmentActivity() {
    private var receiverDoRelogio: BroadcastReceiver? = null

    /** O pedido de desbloqueio aberto: a tela morreu, quem esperava recebe "cancelou". */
    private var desbloqueioPendente: CancellableContinuation<ResultadoBiometria?>? = null
    private var promptAberto: BiometricPrompt? = null

    /**
     * Quem pede a digital, o rosto ou a senha ao [BloqueioDoApp][br.com.softspend.app.services.BloqueioDoApp]
     * (a cortina e o Perfil). `null` = a tela não está em `RESUMED` e nada abriu.
     */
    private val pedidorDeDesbloqueio: suspend () -> ResultadoBiometria? = {
        withContext(Dispatchers.Main.immediate) {
            if (!Biometria.celularTemTrava(this@MainActivity)) {
                ResultadoBiometria.SemTrava
            } else {
                suspendCancellableCoroutine<ResultadoBiometria?> { continuacao ->
                    val prompt = Biometria.pedir(this@MainActivity) { resultado ->
                        promptAberto = null
                        desbloqueioPendente = null
                        if (continuacao.isActive) continuacao.resume(resultado)
                    }
                    if (prompt == null) {
                        continuacao.resume(null)
                    } else {
                        promptAberto = prompt
                        desbloqueioPendente = continuacao
                        continuacao.invokeOnCancellation {
                            runCatching { prompt.cancelAuthentication() }
                        }
                    }
                }
            }
        }
    }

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
        app.bloqueio.ligarPedido(pedidorDeDesbloqueio)
        // A miniatura nos recentes segue o "Bloquear o app" e muda na hora
        // (o primeiro valor chega aqui mesmo, antes do primeiro quadro).
        lifecycleScope.launch {
            app.bloqueio.ativo.collect { ativo -> PrivacidadeRecentes.aplicar(this@MainActivity, esconder = ativo) }
        }
        val arranqueAlternativo = ArranquesAlternativos.encontrar(this, intent)
        setContent {
            if (arranqueAlternativo != null) {
                arranqueAlternativo.conteudo()
            } else {
                // O tema de Perfil e ajustes: trocar lá vale na hora, no app inteiro (§7.8).
                val preferencia by app.container.guardaTema.tema.collectAsState()
                val trancado by app.bloqueio.trancado.collectAsState()
                val escopo = rememberCoroutineScope()
                SoftSpendTema(
                    escuro = when (preferencia) {
                        PreferenciaTema.claro -> false
                        PreferenciaTema.escuro -> true
                        PreferenciaTema.automatico -> isSystemInDarkTheme()
                    },
                ) {
                    // A cortina por cima da navegação, sem tirá-la da composição.
                    BloqueioView(
                        trancado = trancado,
                        aoDesbloquear = { escopo.launch { app.bloqueio.desbloquear() } },
                        aoVoltar = { moveTaskToBack(true) },
                        // O `logout()` desliga o bloqueio (a cortina abre) e a navegação vai para "Entrar".
                        aoSair = { app.authService.logout() },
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
    }

    override fun onStart() {
        super.onStart()
        // Partida a frio com sessão, ou volta depois de mais de 30 s: tranca.
        (application as SoftSpendApp).bloqueio.aoComecar()
    }

    override fun onResume() {
        super.onResume()
        val app = application as SoftSpendApp
        // A virada do dia com o app aberto (docs/telas-android.md §2.2).
        app.relogio.atualizar()
        // Acabou de trancar: pede uma vez sozinho (o pedido só abre em `RESUMED`).
        if (app.bloqueio.devePedirSozinho()) {
            lifecycleScope.launch { app.bloqueio.desbloquear() }
        }
    }

    override fun onStop() {
        // O `onStop` causado pelo próprio pedido (a senha do celular no Android 8 a 10) não conta.
        (application as SoftSpendApp).bloqueio.aoParar()
        super.onStop()
    }

    override fun onDestroy() {
        receiverDoRelogio?.let { unregisterReceiver(it) }
        receiverDoRelogio = null
        val app = application as SoftSpendApp
        app.notificacoes.desligarPedido(pedidor)
        app.bloqueio.desligarPedido(pedidorDeDesbloqueio)
        // A tela morreu com o pedido aberto: quem esperava recebe "cancelou" (continua trancado).
        desbloqueioPendente?.takeIf { it.isActive }?.resume(ResultadoBiometria.Cancelou)
        desbloqueioPendente = null
        promptAberto?.let { runCatching { it.cancelAuthentication() } }
        promptAberto = null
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
