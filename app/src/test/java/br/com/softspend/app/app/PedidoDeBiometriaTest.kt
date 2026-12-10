package br.com.softspend.app.app

import androidx.fragment.app.FragmentActivity
import br.com.softspend.app.services.SondaDeAberturaDoPedido
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt

@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class PedidoDeBiometriaTest {

    class AtividadeDeTeste : FragmentActivity()

    @Test fun atividadeSoEmCreatedDevolveNullNaHora() = runBlocking {
        val controlador = Robolectric.buildActivity(AtividadeDeTeste::class.java).create()
        try {
            val resultado = withTimeout(1_000) {
                PedidoDeBiometria(controlador.get()).pedir(SondaDeAberturaDoPedido(automatico = true))
            }

            assertNull(resultado)
        } finally {
            controlador.destroy()
        }
    }

    @Test fun sondaDescartadaComAtividadeResumedDevolveNullSemAbrirPrompt() = runBlocking {
        val controlador = Robolectric.buildActivity(AtividadeDeTeste::class.java).setup()
        try {
            val sonda = SondaDeAberturaDoPedido(automatico = true)
            sonda.descartar()

            val resultado = withTimeout(1_000) {
                PedidoDeBiometria(controlador.get()).pedir(sonda)
            }

            assertNull(resultado)
            assertNull(ShadowBiometricPrompt.getCurrentPrompt())
        } finally {
            controlador.destroy()
        }
    }
}
