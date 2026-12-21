package br.com.softspend.app.scenes

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.services.PedidorDeDesbloqueio
import br.com.softspend.app.services.ResultadoBiometria
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RegistrarGastoPrivacidadeTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val app = contexto.applicationContext as SoftSpendApp
    private val pedidoFalso: PedidorDeDesbloqueio = { ResultadoBiometria.Desbloqueou }
    private var ativoAntes = false

    @Before fun preparar() {
        ativoAntes = app.bloqueio.ativo.value
    }

    @After fun limpar() {
        app.bloqueio.ligarPedido(pedidoFalso)
        app.bloqueio.desligar()
        if (ativoAntes) {
            runBlocking { app.bloqueio.ligarComConfirmacao() }
        }
        app.bloqueio.desligarPedido(pedidoFalso)
    }

    @Test fun comBloqueioLigadoAJanelaFicaSegura() {
        ligarBloqueio()

        ActivityScenario.launch(RegistrarGastoActivity::class.java).use { cenario ->
            cenario.onActivity { atividade ->
                assertTrue(temFlagSecure(atividade))
            }
        }
    }

    @Test fun semBloqueioAJanelaNaoFicaSegura() {
        app.bloqueio.desligar()

        ActivityScenario.launch(RegistrarGastoActivity::class.java).use { cenario ->
            cenario.onActivity { atividade ->
                assertFalse(temFlagSecure(atividade))
            }
        }
    }

    @Test fun trocarBloqueioComAJanelaAbertaReaplicaAFlag() {
        ligarBloqueio()

        ActivityScenario.launch(RegistrarGastoActivity::class.java).use { cenario ->
            cenario.onActivity { atividade -> assertTrue(temFlagSecure(atividade)) }

            app.bloqueio.desligar()
            instrumentacao.waitForIdleSync()
            cenario.onActivity { atividade -> assertFalse(temFlagSecure(atividade)) }

            ligarBloqueio()
            instrumentacao.waitForIdleSync()
            cenario.onActivity { atividade -> assertTrue(temFlagSecure(atividade)) }
        }
    }

    private fun ligarBloqueio() {
        app.bloqueio.ligarPedido(pedidoFalso)
        runBlocking {
            assertEquals(ResultadoBiometria.Desbloqueou, app.bloqueio.ligarComConfirmacao())
        }
    }

    private fun temFlagSecure(atividade: RegistrarGastoActivity): Boolean =
        atividade.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}
