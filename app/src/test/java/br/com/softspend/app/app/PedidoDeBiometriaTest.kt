package br.com.softspend.app.app

import androidx.fragment.app.FragmentActivity
import br.com.softspend.app.services.ResultadoBiometria
import br.com.softspend.app.services.SondaDeAberturaDoPedido
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowLooper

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

    @Test fun descarteDepoisDaChecagemDeResumedNaoAbrePrompt() {
        val controlador = Robolectric.buildActivity(AtividadeDeTeste::class.java).setup()
        ShadowLooper.idleMainLooper()
        val main = ShadowLooper.shadowMainLooper()
        val estavaPausada = main.isPaused
        ShadowLooper.pauseMainLooper()
        try {
            val pedido = PedidoDeBiometria(controlador.get())
            val sonda = SondaDeAberturaDoPedido(automatico = false)
            val resultado = AtomicReference<ResultadoBiometria?>()
            val falha = AtomicReference<Throwable?>()
            val terminou = CountDownLatch(1)
            thread(isDaemon = true) {
                try {
                    resultado.set(runBlocking { pedido.pedir(sonda) })
                } catch (erro: Throwable) {
                    falha.set(erro)
                } finally {
                    terminou.countDown()
                }
            }

            esperarPedidoChegarNaMain()
            sonda.descartar()
            ShadowLooper.idleMainLooper()

            assertTrue("o pedido não terminou", terminou.await(1, TimeUnit.SECONDS))
            assertNull(falha.get())
            assertNull(resultado.get())
            assertNull(ShadowBiometricPrompt.getCurrentPrompt())
        } finally {
            if (!estavaPausada) ShadowLooper.unPauseMainLooper()
            controlador.destroy()
        }
    }

    private fun esperarPedidoChegarNaMain() {
        val main = ShadowLooper.shadowMainLooper()
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (main.isIdle && System.nanoTime() < limite) {
            Thread.sleep(5)
        }
        assertFalse("o pedido não chegou à thread principal", main.isIdle)
    }
}
