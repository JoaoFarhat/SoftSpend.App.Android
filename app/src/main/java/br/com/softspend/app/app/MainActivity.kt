package br.com.softspend.app.app

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import br.com.softspend.app.tema.SoftSpendTema

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SoftSpendTema {
                val app = application as SoftSpendApp
                NavegacaoApp(
                    authService = app.authService,
                    aoAbrirComSessao = { app.prepararSync() },
                )
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // O tema claro/escuro muda sem recriar (uiMode no configChanges do
        // manifesto); repetir o edge-to-edge troca a cor dos ícones da barra
        // do sistema para acompanhar o tema novo.
        enableEdgeToEdge()
    }
}
