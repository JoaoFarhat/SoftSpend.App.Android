package br.com.softspend.app.componentes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import br.com.softspend.app.models.textoAlteracoesAguardando
import br.com.softspend.app.models.textoGastosSemFoto
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Os dois avisos do rodapé: a faixa "N alterações aguardando envio" e o
 * alerta "N gastos sem foto", inclusive o que o TalkBack fala de cada um.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvisosDoRodapeTest {
    @get:Rule val regra = createComposeRule()

    private val regiaoEducada = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val ehBotao = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val dicaDeAdicionar = "Adicionar as fotos"

    private fun rotuloDeToque(rotulo: String) = SemanticsMatcher("toque \"$rotulo\"") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == rotulo
    }

    @Test fun faixaComZeroNaoMontaNo() {
        desenharFaixa(0)

        regra.onAllNodes(hasText(textoAlteracoesAguardando(0)), useUnmergedTree = true).assertCountEquals(0)
        regra.onAllNodes(regiaoEducada).assertCountEquals(0)
    }

    @Test fun faixaComUmaMostraTextoComRegiaoAoVivoEducada() {
        desenharFaixa(1)

        regra.onNode(hasText("1 alteração aguardando envio") and regiaoEducada).assertIsDisplayed()
    }

    @Test fun faixaComFonte200MostraAFraseInteira() {
        val texto = textoAlteracoesAguardando(1)
        desenharFaixa(1, fontScale = 2f)

        val interacao = regra.onNodeWithText(texto).assertIsDisplayed()
        val layout = layoutDe(interacao.fetchSemanticsNode())
        assertFalse("a frase ficou cortada na fonte 200%", layout.cortado())
    }

    @Test fun alertaComZeroNaoMontaNo() {
        desenharAlerta(0)

        regra.onAllNodes(hasText(textoGastosSemFoto(0)), useUnmergedTree = true).assertCountEquals(0)
        regra.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test fun alertaComDoisEUmBotaoSoComDicaNaAcao() {
        val texto = textoGastosSemFoto(2)
        assertEquals("2 gastos sem foto", texto)
        desenharAlerta(2)

        regra.onAllNodes(ehBotao).assertCountEquals(1)
        val interacao = regra.onNode(
            ehBotao and hasContentDescription(texto) and rotuloDeToque(dicaDeAdicionar),
        ).assertIsDisplayed()
        val estado = interacao.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertNull("a dica não pode virar StateDescription", estado)
    }

    @Test fun tocarNoAlertaChamaAoAdicionarUmaVez() {
        var toques = 0
        desenharAlerta(2, aoAdicionar = { toques++ })

        regra.onNode(ehBotao and rotuloDeToque(dicaDeAdicionar)).performClick()
        regra.waitForIdle()

        assertEquals(1, toques)
    }

    private fun desenharFaixa(quantidade: Int, fontScale: Float = 1f) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    FaixaPendentes(quantidade)
                }
            }
        }
        regra.waitForIdle()
    }

    private fun desenharAlerta(quantidade: Int, aoAdicionar: () -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                AlertaPendencia(quantidade = quantidade, aoAdicionar = aoAdicionar)
            }
        }
        regra.waitForIdle()
    }

    private fun layoutDe(no: SemanticsNode): TextLayoutResult {
        val acao = no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertNotNull("nó sem GetTextLayoutResult: $no", acao)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("GetTextLayoutResult recusado", acao!!(layouts))
        assertEquals("esperava um layout de texto", 1, layouts.size)
        return layouts.single()
    }

    /** Mesma medição da varredura de acessibilidade (o `hasVisualOverflow` não é confiável no Robolectric). */
    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)
}
