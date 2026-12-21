package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.scenes.ConfirmarGastoView
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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

/**
 * Regressão da escala dupla na fonte grande: um `sp` já acompanha a fonte do
 * aparelho, então o valor em destaque continua pedido como 38sp (não 76sp)
 * quando a fonte está em 200%. A largura é a do Início num celular de 360dp:
 * 16dp da tela + 16dp internos da passagem de cada lado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ValorMonetarioTest {
    @get:Rule val regra = createComposeRule()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun desenhar(conteudo: @Composable () -> Unit) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    conteudo()
                }
            }
        }
        regra.waitForIdle()
    }

    private fun layoutDe(matcher: SemanticsMatcher): TextLayoutResult {
        val no = regra.onNode(matcher, useUnmergedTree = true).assertExists().fetchSemanticsNode()
        val acao = no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertNotNull("nó sem GetTextLayoutResult: $no", acao)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("GetTextLayoutResult recusado em $no", acao!!(layouts))
        assertEquals("esperava um layout de texto em $no", 1, layouts.size)
        return layouts.single()
    }

    private fun afirmarSemCorteETamanhoPedido(matcher: SemanticsMatcher, tamanho: TextUnit) {
        val layout = layoutDe(matcher)
        assertEquals(tamanho, layout.layoutInput.style.fontSize)
        assertFalse(
            "texto cortado: size=${layout.size}, parágrafo=${layout.multiParagraph.width}x${layout.multiParagraph.height}, " +
                "intrínseca=${layout.multiParagraph.maxIntrinsicWidth}",
            layout.hasVisualOverflow,
        )
    }

    private fun desenharPassagem(hoje: LocalDate = d(5), diaria: BigDecimal = BigDecimal("12345.67")) {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10), diaria = diaria)
        val resumo = ResumoViagem(viagem, hoje)
        desenhar {
            CartaoPassagem(
                resumo = resumo,
                destino = viagem.titulo,
                periodo = "1 a 10 de julho",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }

    @Test fun destaqueEmFonte200Pede38spENaoCorta() {
        desenhar {
            ValorMonetario(
                BigDecimal("12345.67"),
                destaque = true,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
        }

        afirmarSemCorteETamanhoPedido(hasContentDescription("R$ 12.345,67"), 38.sp)
    }

    @Test fun livreHojeNoCartaoEmFonte200Pede38spENaoCorta() {
        desenharPassagem()

        afirmarSemCorteETamanhoPedido(hasContentDescription("R$ 12.345,67"), 38.sp)
    }

    @Test fun codigoDaPassagemEmFonte200Pede30spENaoCorta() {
        desenharPassagem()

        val layout = layoutDe(hasText("CUI"))
        assertEquals(30.sp, layout.layoutInput.style.fontSize)
        assertFalse(layout.didOverflowHeight)
        // O Robolectric devolve a largura máxima no parágrafo mesmo sem corte
        // (a VarreduraDeAcessibilidade documenta a limitação); a intrínseca é a medida real.
        assertTrue(layout.multiParagraph.maxIntrinsicWidth <= layout.size.width + 0.5f)
    }

    @Test fun contagemDaPassagemEmFonte200Pede38spENaoCorta() {
        desenharPassagem(hoje = LocalDate.of(2026, 6, 29), diaria = BigDecimal("450"))

        afirmarSemCorteETamanhoPedido(hasText("2 dias"), 38.sp)
    }

    @Test fun valorDoLancarEmFonte200Pede38spENaoCorta() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10))
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val relogio = RelogioDoDia(
            relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
            fuso = { ZoneId.of("America/Sao_Paulo") },
        )
        val vm = LancarGastoViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        desenhar {
            ConfirmarGastoView(vm = vm, rotuloVoltar = "Cancelar", aoVoltar = {})
        }
        regra.onNode(hasContentDescription("Valor em reais"), useUnmergedTree = true).performTextInput("12.345,67")
        regra.waitForIdle()

        afirmarSemCorteETamanhoPedido(hasContentDescription("Valor em reais"), 38.sp)
    }
}
