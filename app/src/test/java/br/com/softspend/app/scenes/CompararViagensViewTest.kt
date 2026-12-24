package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.ComparacaoViagensViewModel
import br.com.softspend.app.viewmodels.ModeloComparacaoViagens
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "Comparar viagens" (fase 11b, docs/telas-dividir-e-comparar.md §2.1–§2.4):
 * estado vazio, gráfico e tabela, destaque com as porcentagens, erro com
 * "Tentar de novo", aviso das incompletas, tema escuro e fonte em 200%.
 * Hoje é 05/07/2026 em São Paulo; as viagens são de junho (encerradas).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompararViagensViewTest {
    @get:Rule val regra = createComposeRule()

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )
    private val hoje = LocalDate.of(2026, 7, 5)
    private val repo = FakeRepositorioViagens()

    private fun junho(n: Int) = LocalDate.of(2026, 6, n)

    /** Viagem encerrada com os [gastos] no primeiro dia; [gastoTotal] diferente da soma = incompleta. */
    private fun viagem(
        titulo: String,
        ida: LocalDate,
        volta: LocalDate = ida,
        gastos: List<Pair<Categoria, String>> = listOf(Categoria.ALIMENTACAO to "100"),
        gastoTotal: String? = null,
    ): Viagem {
        val base = viagemDeTeste(titulo = titulo, ida = ida, volta = volta, diaria = BigDecimal("100"))
        val soma = gastos.fold(BigDecimal.ZERO) { acc, (_, v) -> acc.add(BigDecimal(v)) }
        return base.copy(
            gastoTotal = gastoTotal?.let { BigDecimal(it) } ?: soma,
            dias = base.dias.mapIndexed { i, dia ->
                if (i != 0) dia else dia.copy(
                    gastos = gastos.map { (cat, v) -> gastoDeTeste(valor = BigDecimal(v), diaId = dia.id).copy(categoria = cat) },
                )
            },
        )
    }

    /** Duas viagens: Fortaleza (a mais recente) dividida 42/30/28 e Recife só com alimentação. */
    private fun duasViagens(): List<Viagem> = listOf(
        viagem(
            titulo = "Fortaleza, CE",
            ida = junho(10),
            volta = junho(16),
            gastos = listOf(
                Categoria.ALIMENTACAO to "588",
                Categoria.TRANSPORTE to "420",
                Categoria.LAZER to "392",
            ),
        ),
        viagem(titulo = "Recife, PE", ida = junho(1), volta = junho(2)),
    )

    private fun desenhar(escuro: Boolean = false, fontScale: Float = 1f, aoVoltar: () -> Unit = {}): ComparacaoViagensViewModel {
        val vm = ComparacaoViagensViewModel(repo, relogio)
        regra.setContent {
            SoftSpendTema(escuro = escuro) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    CompararViagensView(vm = vm, aoVoltar = aoVoltar)
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    /** O modelo que a tela recebe, para conferir os textos sem repetir a regra aqui. */
    private fun modelo() = ModeloComparacaoViagens.montar(repo.viagens.value, hoje)

    @Test fun umaViagemMostraOVazioEVerViagensVolta() {
        repo.viagens.value = listOf(viagem(titulo = "Recife, PE", ida = junho(1)))
        var voltou = false
        desenhar { voltou = true }

        regra.onNodeWithText("Comparar viagens").assertIsDisplayed()
        regra.onNodeWithText("Compare suas viagens").assertIsDisplayed()
        regra.onNodeWithText("Encerre pelo menos 2 viagens com gastos para ver uma ao lado da outra.").assertIsDisplayed()
        regra.onNodeWithText("Ver viagens").performScrollTo().performClick()
        assertTrue("\"Ver viagens\" devia voltar", voltou)
    }

    @Test fun voltarDaBarraVolta() {
        repo.viagens.value = duasViagens()
        var voltou = false
        desenhar { voltou = true }
        regra.onNode(hasContentDescription("Voltar")).performClick()
        assertTrue(voltou)
    }

    @Test fun duasViagensMostramOGraficoEAsDuasLinhas() {
        repo.viagens.value = duasViagens()
        desenhar()
        val viagens = modelo().viagens
        assertEquals(2, viagens.size)

        regra.onNodeWithTag(TAG_GRAFICO_COMPARACAO).assertExists()
        for (viagem in viagens) {
            regra.onNode(hasContentDescription(viagem.descricaoAcessivel)).performScrollTo().assertIsDisplayed()
        }
        // Nada de estado vazio nem de porcentagens antes de tocar.
        regra.onNodeWithText("Compare suas viagens").assertDoesNotExist()
        regra.onNodeWithText(viagens[0].textoPorcentagens).assertDoesNotExist()
    }

    @Test fun tocarNaLinhaMostraAsPorcentagensETocarDeNovoTira() {
        repo.viagens.value = duasViagens()
        desenhar()
        val fortaleza = modelo().viagens.first()
        assertEquals("Alimentação 42% · Transporte 30% · Lazer 28%", fortaleza.textoPorcentagens)
        val linha = regra.onNode(hasContentDescription(fortaleza.descricaoAcessivel))

        linha.performScrollTo().assertIsNotSelected().performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Alimentação 42% · Transporte 30% · Lazer 28%").assertExists()
        regra.onNode(hasContentDescription("Divisão de Fortaleza: Alimentação 42% · Transporte 30% · Lazer 28%"))
            .assertExists()
        linha.assertIsSelected()

        linha.performScrollTo().performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Alimentação 42% · Transporte 30% · Lazer 28%").assertDoesNotExist()
        linha.assertIsNotSelected()
    }

    @Test fun linhaLeAFraseInteiraEComoBotao() {
        repo.viagens.value = duasViagens()
        desenhar()
        val fortaleza = modelo().viagens.first()
        assertEquals(
            "Fortaleza, 7 dias, total R\$ 1.400,00, média R\$ 200,00 por dia, 1 dia acima da diária. " +
                "Maior categoria: Alimentação, 42%.",
            fortaleza.descricaoAcessivel,
        )
        regra.onNode(hasContentDescription(fortaleza.descricaoAcessivel) and hasClickAction()).assertExists()
    }

    @Test fun erroMostraAFraseETentarDeNovoLeDeNovo() {
        repo.viagens.value = duasViagens()
        repo.erroNaLeitura = IllegalStateException("banco fechado")
        desenhar()

        regra.onNodeWithText(ComparacaoViagensViewModel.MENSAGEM_ERRO_LEITURA).assertIsDisplayed()
        assertEquals(1, repo.chamadasObservarViagens)
        regra.onNodeWithText("Tentar de novo").performScrollTo().performClick()
        regra.waitForIdle()

        assertEquals(2, repo.chamadasObservarViagens)
        regra.onNodeWithText(ComparacaoViagensViewModel.MENSAGEM_ERRO_LEITURA).assertDoesNotExist()
        regra.onNodeWithTag(TAG_GRAFICO_COMPARACAO).assertExists()
    }

    @Test fun viagemIncompletaFicaDeForaComAviso() {
        repo.viagens.value = duasViagens() +
            viagem(titulo = "Natal, RN", ida = junho(20), volta = junho(22), gastoTotal = "999")
        desenhar()

        regra.onNodeWithText(
            "1 viagem ficou de fora porque os dados dela ainda não estão completos neste celular.",
        ).assertIsDisplayed()
        assertEquals(2, modelo().viagens.size)
        regra.onNode(hasContentDescription("Natal", substring = true)).assertDoesNotExist()
    }

    @Test fun temaEscuroComFonte200PorCentoNaoQuebraNemEncolheToque() {
        repo.viagens.value = duasViagens()
        desenhar(escuro = true, fontScale = 2f)
        val fortaleza = modelo().viagens.first()

        regra.onNodeWithTag(TAG_GRAFICO_COMPARACAO).assertExists()
        regra.onNode(hasContentDescription(fortaleza.descricaoAcessivel)).performScrollTo().performClick()
        regra.waitForIdle()
        regra.onNodeWithText(fortaleza.textoPorcentagens).assertExists()
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assertTrue("Alvo de toque com $h de altura (< 48dp): $n", h >= 48.dp)
        }
    }

    @Test fun onzeViagensMostramDezLinhasComRolagemDoGrafico() {
        repo.viagens.value = (1..11).map { viagem(titulo = "Cidade $it, SP", ida = junho(it)) }
        desenhar(fontScale = 2f)
        val viagens = modelo().viagens
        assertEquals(10, viagens.size)
        regra.onNodeWithTag(TAG_GRAFICO_COMPARACAO).assertExists()
        regra.onNode(hasContentDescription(viagens.last().descricaoAcessivel)).performScrollTo().assertIsDisplayed()
    }

    private fun layoutDeTexto(no: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.single()
    }

    /** Com a letra em 200%, o título usa até duas linhas e o total desce, alinhado à esquerda. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun fonte200TituloLongoApareceInteiroComTotalEmbaixo() {
        val titulo = "São José dos Campos"
        val total = "R$ 1.234,56"
        repo.viagens.value = listOf(
            viagem(
                titulo = titulo,
                ida = junho(10),
                volta = junho(12),
                gastos = listOf(Categoria.ALIMENTACAO to "1234.56"),
            ),
            viagem(titulo = "Recife, PE", ida = junho(1), volta = junho(2)),
        )
        desenhar(fontScale = 2f)
        val saoJose = modelo().viagens.first { it.titulo == titulo }
        val dentroDaLinha = hasAnyAncestor(hasContentDescription(saoJose.descricaoAcessivel))
        regra.onNode(hasContentDescription(saoJose.descricaoAcessivel)).performScrollTo().assertIsDisplayed()

        val tituloNaLinha = regra.onNode(hasText(titulo) and dentroDaLinha, useUnmergedTree = true)
            .assertIsDisplayed()
        val totalNaLinha = regra.onNode(hasText(total) and dentroDaLinha, useUnmergedTree = true)
            .assertIsDisplayed()

        val layout = layoutDeTexto(tituloNaLinha.fetchSemanticsNode())
        assertFalse("título cortado na fonte 200%", layout.multiParagraph.didExceedMaxLines)
        val caixaTitulo = tituloNaLinha.fetchSemanticsNode().boundsInRoot
        val caixaTotal = totalNaLinha.fetchSemanticsNode().boundsInRoot
        assertTrue("o total não está embaixo do título", caixaTotal.top >= caixaTitulo.bottom - 0.5f)
        assertTrue(
            "o total não está alinhado à esquerda do título",
            abs(caixaTotal.left - caixaTitulo.left) <= 1f,
        )
    }
}
