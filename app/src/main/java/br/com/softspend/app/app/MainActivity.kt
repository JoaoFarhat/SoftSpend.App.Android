package br.com.softspend.app.app

import android.content.BroadcastReceiver
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema

class MainActivity : ComponentActivity() {
    private var receiverDoRelogio: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SoftSpendApp
        receiverDoRelogio = app.relogio.registrar(this)
        setContent {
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

    override fun onResume() {
        super.onResume()
        // A virada do dia com o app aberto (docs/telas-android.md §2.2).
        (application as SoftSpendApp).relogio.atualizar()
    }

    override fun onDestroy() {
        receiverDoRelogio?.let { unregisterReceiver(it) }
        receiverDoRelogio = null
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
