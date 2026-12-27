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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FalhaDeLeituraTest {
    @get:Rule val regra = createComposeRule()

    private val aviso = "Não foi possível ler suas viagens agora."
    private val tentarDeNovo = "Tentar de novo"
    private val regiaoEducada = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val ehBotao = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test fun avisoTemRegiaoAoVivoEducada() {
        desenhar()

        regra.onNode(hasText(aviso) and regiaoEducada).assertIsDisplayed()
    }

    @Test fun tentarDeNovoEhBotaoETocaUmaVez() {
        var toques = 0
        desenhar(aoTentarDeNovo = { toques++ })

        regra.onNode(ehBotao and hasText(tentarDeNovo)).assertIsDisplayed().performClick()
        regra.waitForIdle()

        assertEquals(1, toques)
    }

    @Test fun fonte200AvisoApareceInteiroEBotaoSegueCom48dpOuMais() {
        desenhar(fontScale = 2f)

        val texto = regra.onNodeWithText(aviso).assertIsDisplayed()
        val layout = layoutDe(texto.fetchSemanticsNode())
        assertFalse("o aviso ficou cortado na fonte 200%", layout.cortado())

        val botao = regra.onNode(ehBotao and hasText(tentarDeNovo)).assertIsDisplayed().fetchSemanticsNode()
        val altura = with(regra.density) { botao.size.height.toDp() }
        assertTrue("botão com $altura de altura (< 48dp)", altura >= 48.dp)
    }

    private fun desenhar(aoTentarDeNovo: () -> Unit = {}, fontScale: Float = 1f) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    FalhaDeLeitura(aoTentarDeNovo = aoTentarDeNovo)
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

    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)
}
