package br.com.softspend.app.app

import android.app.Activity
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A miniatura dos recentes muda de jeito no Android 13: abaixo dele entra o
 * `FLAG_SECURE`; nele e acima só o `setRecentsScreenshotEnabled` recebe a
 * escolha — e o valor é o avesso do `esconder`.
 */
@RunWith(RobolectricTestRunner::class)
class PrivacidadeRecentesTest {

    class AtividadeDeTeste : Activity() {
        val valoresDaMiniatura = mutableListOf<Boolean>()

        override fun setRecentsScreenshotEnabled(enabled: Boolean) {
            valoresDaMiniatura += enabled
        }
    }

    @Test
    @Config(sdk = [26])
    fun antesDoAndroid13FlagSecureLigaEDesliga() {
        comAtividade { atividade ->
            PrivacidadeRecentes.aplicar(atividade, esconder = true)
            assertTrue(temFlagSecure(atividade))

            PrivacidadeRecentes.aplicar(atividade, esconder = false)
            assertFalse(temFlagSecure(atividade))
            assertTrue(atividade.valoresDaMiniatura.isEmpty())
        }
    }

    @Test
    @Config(sdk = [33])
    fun noAndroid13SoAMiniaturaRecebeAEscolha() {
        comAtividade { atividade ->
            PrivacidadeRecentes.aplicar(atividade, esconder = true)
            assertFalse(temFlagSecure(atividade))
            assertEquals(listOf(false), atividade.valoresDaMiniatura)

            PrivacidadeRecentes.aplicar(atividade, esconder = false)
            assertFalse(temFlagSecure(atividade))
            assertEquals(listOf(false, true), atividade.valoresDaMiniatura)
        }
    }

    private fun comAtividade(acao: (AtividadeDeTeste) -> Unit) {
        val controlador = Robolectric.buildActivity(AtividadeDeTeste::class.java).setup()
        try {
            acao(controlador.get())
        } finally {
            controlador.destroy()
        }
    }

    private fun temFlagSecure(atividade: Activity): Boolean =
        atividade.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}
