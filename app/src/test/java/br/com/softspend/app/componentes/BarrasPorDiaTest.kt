package br.com.softspend.app.componentes

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.tema.SoftSpendTema
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
class BarrasPorDiaTest {
    @get:Rule val regra = createComposeRule()

    private val ehBotao = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val rolagemHorizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
    private val rotuloDoToque = "Ver o total do dia"

    private fun rotuloDeToque(rotulo: String) = SemanticsMatcher("toque \"$rotulo\"") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == rotulo
    }

    @Test fun umDiaCabeExatamenteEm48dp() {
        assertTrue(barrasCabemSemRolar(48.dp, 1))
    }

    @Test fun umDiaNaoCabeEm47Virgula9dp() {
        assertFalse(barrasCabemSemRolar(47.9.dp, 1))
    }

    @Test fun seteDiasCabemExatamenteEm372dp() {
        assertTrue(barrasCabemSemRolar(372.dp, 7))
    }

    @Test fun seteDiasNaoCabemEm371dp() {
        assertFalse(barrasCabemSemRolar(371.dp, 7))
    }

    @Test fun dezDiasCabemExatamenteEm534dp() {
        assertTrue(barrasCabemSemRolar(534.dp, 10))
    }

    @Test fun zeroDiasCabemSemRolar() {
        assertTrue(barrasCabemSemRolar(0.dp, 0))
    }

    @Test fun tresDiasTemTresBotoesComDescricaoEAcaoDoDia() {
        val dias = diasDeExemplo()
        desenhar(dias)

        regra.onAllNodes(ehBotao).assertCountEquals(3)
        for (dia in dias) {
            regra.onNode(
                ehBotao and hasContentDescription(textoAcessivelBarra(dia)) and rotuloDeToque(rotuloDoToque),
            ).assertIsDisplayed()
        }
    }

    @Test fun trintaDiasRolamDeLadoECadaBarraSegueBotaoComDescricaoEAcao() {
        val dias = diasDeExemplo(30)
        desenhar(dias)

        regra.onAllNodes(rolagemHorizontal).assertCountEquals(1)
        val eixo = regra.onNode(rolagemHorizontal)
            .fetchSemanticsNode()
            .config[SemanticsProperties.HorizontalScrollAxisRange]
        assertTrue(eixo.maxValue() > 0f)

        regra.onAllNodes(ehBotao).assertCountEquals(dias.size)
        for (dia in dias) {
            regra.onNode(
                ehBotao and hasContentDescription(textoAcessivelBarra(dia)) and rotuloDeToque(rotuloDoToque),
            ).assertExists()
        }
    }

    @Test fun tocarNumaBarraChamaAoTocarUmaVezComAqueleDia() {
        val dias = diasDeExemplo()
        var toques = 0
        var tocado: DiaResumo? = null
        desenhar(dias) { dia ->
            toques++
            tocado = dia
        }

        regra.onNode(hasContentDescription(textoAcessivelBarra(dias[1]))).performClick()
        regra.waitForIdle()

        assertEquals(1, toques)
        assertSame(dias[1], tocado)
    }

    private fun desenhar(dias: List<DiaResumo>, aoTocar: (DiaResumo) -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                BarrasPorDia(dias = dias, aoTocar = aoTocar)
            }
        }
        regra.waitForIdle()
    }

    private fun diasDeExemplo(quantidade: Int = 3): List<DiaResumo> {
        val inicio = LocalDate.of(2026, 7, 21)
        return List(quantidade) { indice ->
            DiaResumo(
                data = inicio.plusDays(indice.toLong()),
                gasto = when (indice) {
                    0 -> BigDecimal("50")
                    1 -> BigDecimal("130")
                    else -> BigDecimal.ZERO
                },
                diaria = BigDecimal("100"),
                ehHoje = indice == 1,
                futuro = indice >= 2,
            )
        }
    }
}
