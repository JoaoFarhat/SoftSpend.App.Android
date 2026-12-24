package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.EstadoEnvio
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.SyncEngine
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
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
 * Caso 23 do §7 de docs/tratamento-erros-rede.md (P4): o detalhe do gasto que
 * parou de enviar mostra "Não foi possível enviar este gasto" e os botões
 * "Tentar de novo" e "Apagar", inteiros com a fonte em 200%; cada botão chama
 * a ação certa e "Apagar" pede a confirmação de hoje.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetalheGastoParouDeEnviarViewTest {
    @get:Rule val regra = createComposeRule()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun viagem(status: SyncStatus = SyncStatus.FAILED, erro: String? = SyncEngine.ERRO_PAROU_DE_ENVIAR): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val gasto = gastoDeTeste(
            titulo = "Almoço", valor = BigDecimal("80"), diaId = base.dias[1].id, comComprovante = false, syncStatus = status,
        ).copy(syncError = erro)
        return base.copy(dias = base.dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it })
    }

    private fun Viagem.gasto() = dias[1].gastos.single()

    private fun desenhar(repo: FakeRepositorioViagens, v: Viagem, fontScale: Float = 1f, aoVoltar: () -> Unit = {}) {
        val vm = DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to v.gasto().id.toString())),
            trabalho = Dispatchers.Unconfined,
            relogio = RelogioDoDia(
                relogio = Clock.fixed(Instant.parse("2026-07-02T12:00:00Z"), ZoneId.of("UTC")),
                fuso = { ZoneId.of("America/Sao_Paulo") },
            ),
        )
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    DetalheGastoView(vm = vm, aoVoltar = aoVoltar)
                }
            }
        }
        regra.waitForIdle()
    }

    @Test fun estadoEnvioDoGastoParado() {
        assertEquals(EstadoEnvio.ParouDeEnviar, viagem().gasto().estadoEnvio)
    }

    @Test fun mostraAFraseEOsDoisBotoesInteirosComFonteEmDobro() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v, fontScale = 2f)

        regra.onNode(hasText("Envio") and hasText(SyncEngine.ERRO_PAROU_DE_ENVIAR)).performScrollTo().assertIsDisplayed()
        for (texto in listOf(SyncEngine.ERRO_PAROU_DE_ENVIAR, "Tentar de novo", "Apagar")) {
            val no = regra.onNodeWithText(texto, useUnmergedTree = true).performScrollTo().fetchSemanticsNode()
            assertFalse("\"$texto\" ficou cortado na fonte 200%", layoutDe(no).cortado())
        }
        // Os dois botões têm alvo de toque de 48 dp e cabem na largura da tela.
        val larguraDaTela = with(regra.density) { 360.dp.roundToPx() }
        for (texto in listOf("Tentar de novo", "Apagar")) {
            val botao = regra.onNode(hasText(texto) and hasClickAction()).performScrollTo().fetchSemanticsNode()
            val altura = with(regra.density) { botao.size.height.toDp() }
            assertTrue("\"$texto\" com $altura de altura (< 48dp)", altura >= 48.dp)
            assertTrue("\"$texto\" passa da largura da tela", botao.boundsInRoot.right <= larguraDaTela + 0.5f)
        }
        // Nenhuma frase além das três: sem detalhe embaixo do rótulo.
        assertEquals(1, regra.onAllNodesWithText(SyncEngine.ERRO_PAROU_DE_ENVIAR, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun tentarDeNovoChamaORepositorio() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v)

        regra.onNode(hasText("Tentar de novo") and hasClickAction()).performScrollTo().performClick()
        regra.waitForIdle()

        assertEquals(listOf(v.gasto().id), repo.gastosTentadosDeNovo)
        assertTrue(repo.gastosApagados.isEmpty())
        // Voltou à fila: os botões saem e a linha mostra "Aguardando envio".
        regra.onNodeWithText("Tentar de novo").assertDoesNotExist()
        regra.onNode(hasText("Envio") and hasText("Aguardando envio")).performScrollTo().assertIsDisplayed()
    }

    @Test fun apagarPedeAConfirmacaoDeHoje() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        var voltou = false
        desenhar(repo, v, aoVoltar = { voltou = true })

        regra.onNode(hasText("Apagar") and hasClickAction()).performScrollTo().performClick()
        regra.onNodeWithText("Apagar este gasto?").assertIsDisplayed()
        regra.onNodeWithText("Almoço, R$ 80,00. O gasto sai da viagem.").assertIsDisplayed()
        assertTrue("apagou sem confirmar", repo.gastosApagados.isEmpty())

        // O botão do diálogo é o último "Apagar gasto" da árvore.
        regra.onAllNodesWithText("Apagar gasto").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        regra.waitUntil(30_000) { voltou }
        assertEquals(listOf(v.gasto().id), repo.gastosApagados)
        assertTrue(repo.gastosTentadosDeNovo.isEmpty())
    }

    @Test fun falhaComumNaoMostraOsBotoes() {
        val repo = FakeRepositorioViagens()
        val v = viagem(erro = "Não foi possível enviar. O app tenta de novo sozinho.")
        repo.viagens.value = listOf(v)
        desenhar(repo, v)

        regra.onNode(hasText("Envio") and hasText("Falha ao enviar")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertDoesNotExist()
        regra.onNodeWithText("Apagar").assertDoesNotExist()
    }

    private fun layoutDe(no: SemanticsNode): TextLayoutResult {
        val acao = no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertNotNull("nó sem GetTextLayoutResult: $no", acao)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("GetTextLayoutResult recusado", acao!!(layouts))
        return layouts.single()
    }

    /** Mesma medição da varredura de acessibilidade (o `hasVisualOverflow` não é confiável no Robolectric). */
    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)
}
