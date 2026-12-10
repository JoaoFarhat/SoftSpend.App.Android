package br.com.softspend.app.app

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import br.com.softspend.app.scenes.TextosBloqueio
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioEmMemoria
import br.com.softspend.app.services.PedidorDeDesbloqueio
import br.com.softspend.app.services.ResultadoBiometria
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O envelope da cortina (`app/ConteudoComBloqueio.kt`): um erro síncrono do
 * pedido biométrico não pode subir pela corrotina da composição e derrubar a entrada.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ConteudoComBloqueioTest {

    @get:Rule val regra = createComposeRule()

    @Test fun erroDoPedidoNaoDerrubaAEntradaTrancada() {
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(ativo = true), agora = { 0L }, temSessao = { true })
        bloqueio.aoComecar()
        var pedidos = 0
        val pedidorQuebrado: PedidorDeDesbloqueio = {
            pedidos++
            throw IllegalStateException("fragmento com estado já salvo")
        }

        regra.setContent {
            SoftSpendTema {
                ConteudoComBloqueio(
                    bloqueio = bloqueio,
                    pedir = pedidorQuebrado,
                    aoVoltar = {},
                    aoSair = {},
                ) {
                    Text("Conteúdo protegido")
                }
            }
        }

        regra.waitUntil(5_000) { pedidos == 1 }
        regra.waitForIdle()
        regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()
        assertTrue(bloqueio.trancado.value)
        assertFalse(bloqueio.pedindo)

        regra.onNodeWithText(TextosBloqueio.BOTAO).performClick()
        regra.waitUntil(5_000) { pedidos == 2 }
        regra.waitForIdle()

        assertTrue(bloqueio.trancado.value)
        assertFalse(bloqueio.pedindo)
        assertEquals(2, pedidos)
    }
}
