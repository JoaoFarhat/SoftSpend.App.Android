package br.com.softspend.app.app

import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.scenes.RegistrarGastoActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * O toque no bloco "Registrar gasto" das Configurações rápidas
 * (docs/open-finance-e-atalhos-android.md §4.5), com um `TileService` falso:
 * passa sempre pelo `unlockAndRun` e abre a [RegistrarGastoActivity] — com
 * `PendingIntent` na API 34 e com `Intent` (e `NEW_TASK`) na 33.
 */
@RunWith(RobolectricTestRunner::class)
class RegistrarGastoTileTest {

    /** O `TileService` falso: registra o desbloqueio e o que foi aberto. */
    private class BlocoFalso(private val desbloqueia: Boolean = true) : PortaDoBloco {
        var pediuDesbloqueio = 0
        var pendingIntent: PendingIntent? = null
        var intent: Intent? = null

        override fun desbloquearEExecutar(acao: () -> Unit) {
            pediuDesbloqueio++
            // Com a tela travada, o sistema só roda a ação depois do desbloqueio.
            if (desbloqueia) acao()
        }

        override fun abrirComPendingIntent(pendingIntent: PendingIntent) {
            this.pendingIntent = pendingIntent
        }

        override fun abrirComIntent(intent: Intent) {
            this.intent = intent
        }
    }

    private val contexto = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test @Config(sdk = [34])
    fun api34AbreComPendingIntentDepoisDoDesbloqueio() {
        val bloco = BlocoFalso()
        tocarNoBloco(contexto, bloco)

        assertEquals(1, bloco.pediuDesbloqueio)
        assertNull(bloco.intent)
        val pendente = bloco.pendingIntent!!
        val aberto = shadowOf(pendente).savedIntent
        assertEquals(RegistrarGastoActivity::class.java.name, aberto.component?.className)
        assertTrue(shadowOf(pendente).isActivityIntent)
        assertTrue(shadowOf(pendente).flags and PendingIntent.FLAG_IMMUTABLE != 0)
        // Nenhum dado vai junto: a tela não lê nada do Intent.
        assertNull(aberto.extras)
        assertNull(aberto.data)
    }

    @Test @Config(sdk = [33])
    fun api33AbreComIntentDepoisDoDesbloqueio() {
        val bloco = BlocoFalso()
        tocarNoBloco(contexto, bloco)

        assertEquals(1, bloco.pediuDesbloqueio)
        assertNull(bloco.pendingIntent)
        val aberto = bloco.intent!!
        assertEquals(RegistrarGastoActivity::class.java.name, aberto.component?.className)
        assertTrue(aberto.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(aberto.extras)
    }

    /** Sem o desbloqueio, nada abre (o formulário nunca fica por cima da tela travada). */
    @Test @Config(sdk = [34])
    fun semDesbloqueioNaoAbre() {
        val bloco = BlocoFalso(desbloqueia = false)
        tocarNoBloco(contexto, bloco)
        assertEquals(1, bloco.pediuDesbloqueio)
        assertNull(bloco.pendingIntent)
        assertNull(bloco.intent)
    }
}
