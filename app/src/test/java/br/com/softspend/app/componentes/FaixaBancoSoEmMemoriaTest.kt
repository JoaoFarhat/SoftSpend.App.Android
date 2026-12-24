package br.com.softspend.app.componentes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import br.com.softspend.app.services.BANCO_PASSAGEIRO_MENSAGEM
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
 * A faixa do banco só em memória: os quatro casos do texto, a região ao vivo
 * educada e a frase inteira com a fonte do aparelho em 200%.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FaixaBancoSoEmMemoriaTest {
    @get:Rule val regra = createComposeRule()

    private val regiaoEducada = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val semEspaco = "Sem espaço no celular; libere espaço e abra de novo"

    @Test fun textoSemAvisoQuandoNadaEstaLigado() {
        assertNull(textoDaFaixaDoBanco(semEspaco = false, passageiro = false))
    }

    @Test fun textoDeSemEspacoQuandoSoFaltaEspaco() {
        assertEquals(semEspaco, textoDaFaixaDoBanco(semEspaco = true, passageiro = false))
    }

    @Test fun textoDoPassageiroQuandoSoAberturaPassageira() {
        assertEquals(BANCO_PASSAGEIRO_MENSAGEM, textoDaFaixaDoBanco(semEspaco = false, passageiro = true))
    }

    @Test fun textoDoPassageiroVenceQuandoOsDoisEstaoLigados() {
        assertEquals(BANCO_PASSAGEIRO_MENSAGEM, textoDaFaixaDoBanco(semEspaco = true, passageiro = true))
    }

    @Test fun faixaMostraOTextoComRegiaoAoVivoEducada() {
        desenhar(BANCO_PASSAGEIRO_MENSAGEM)

        regra.onNode(hasText(BANCO_PASSAGEIRO_MENSAGEM) and regiaoEducada).assertIsDisplayed()
    }

    @Test fun semTextoNaoHaNoDaFaixa() {
        desenhar(null)

        regra.onNodeWithText(BANCO_PASSAGEIRO_MENSAGEM).assertDoesNotExist()
        regra.onNodeWithText(semEspaco).assertDoesNotExist()
        regra.onAllNodes(regiaoEducada).assertCountEquals(0)
    }

    @Test fun iconeFicaEscondidoDoTalkBack() {
        desenhar(BANCO_PASSAGEIRO_MENSAGEM)

        val escondido = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        regra.onAllNodes(escondido, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun fonte200FraseApareceInteira() {
        desenhar(BANCO_PASSAGEIRO_MENSAGEM, fontScale = 2f)

        val interacao = regra.onNodeWithText(BANCO_PASSAGEIRO_MENSAGEM).assertIsDisplayed()
        val layout = layoutDe(interacao.fetchSemanticsNode())
        assertFalse("a frase ficou cortada na fonte 200%", layout.cortado())
    }

    private fun desenhar(texto: String?, fontScale: Float = 1f) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    FaixaBancoSoEmMemoria(texto)
                }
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
