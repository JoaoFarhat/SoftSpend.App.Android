package br.com.softspend.app.debug

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import br.com.softspend.app.app.ArranqueAlternativo

/** Ponte do `ServiceLoader`: o app principal só vê a interface genérica. */
class ArranqueDeCapturas : ArranqueAlternativo {
    private var ativo = false

    override fun preparar(activity: ComponentActivity, intent: Intent): Boolean {
        ativo = ModoDemo.preparar(activity, intent.getStringExtra("demo"))
        return ativo
    }

    @Composable
    override fun conteudo() {
        if (ativo) ModoDemo.conteudo()
    }
}
