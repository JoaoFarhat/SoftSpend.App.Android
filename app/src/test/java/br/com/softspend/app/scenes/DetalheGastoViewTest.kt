package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para o Detalhe do gasto: os textos
 * do §7.6 (linhas, confirmação de apagar, "Gasto não encontrado", "Não deu
 * certo"), a fonte em 200% e a semântica (nome como cabeçalho, linhas num nó).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetalheGastoViewTest {
    @get:Rule val regra = createComposeRule()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun viagem(comFoto: Boolean = true, status: SyncStatus = SyncStatus.SYNCED): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val gasto = gastoDeTeste(
            titulo = "Almoço", valor = BigDecimal("80"), diaId = base.dias[1].id,
            comComprovante = comFoto, syncStatus = status,
        )
        return base.copy(dias = base.dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it })
    }

    private fun Viagem.gasto() = dias[1].gastos.single()

    private fun desenhar(
        repo: FakeRepositorioViagens,
        gastoId: String,
        fontScale: Float = 1f,
        aoVoltar: () -> Unit = {},
        irPara: (String) -> Unit = {},
    ): DetalheGastoViewModel {
        val vm = DetalheGastoViewModel(repo, SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId)))
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    DetalheGastoView(vm = vm, aoVoltar = aoVoltar, irPara = irPara)
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }

    @Test fun mostraNomeValorEAsQuatroLinhas() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())

        regra.onNode(hasText("Almoço") and ehCabecalho).assertIsDisplayed()
        regra.onNode(hasContentDescription("R$ 80,00")).assertIsDisplayed()
        // Cada linha é um nó só, "rótulo valor".
        regra.onNode(hasText("Data") and hasText("02/07", substring = true)).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Categoria") and hasText("Alimentação")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Comprovante") and hasText("anexado")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Envio") and hasText("Enviado")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Apagar gasto").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Editar").assertIsDisplayed()
    }

    @Test fun semFotoEAguardandoEnvio() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comFoto = false, status = SyncStatus.PENDING)
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())
        regra.onNode(hasText("Comprovante") and hasText("sem foto")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Envio") and hasText("Aguardando envio")).performScrollTo().assertIsDisplayed()
    }

    @Test fun editarAbreOLancarDoGasto() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        var rota = ""
        desenhar(repo, v.gasto().id.toString(), irPara = { rota = it })
        regra.onNodeWithText("Editar").performClick()
        assertEquals("lancar/${v.id}/${v.gasto().id}", rota)
    }

    @Test fun apagarPedeConfirmacaoEVolta() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        var voltou = false
        desenhar(repo, v.gasto().id.toString(), aoVoltar = { voltou = true })

        regra.onNodeWithText("Apagar gasto").performScrollTo().performClick()
        regra.onNodeWithText("Apagar este gasto?").assertIsDisplayed()
        regra.onNodeWithText("Almoço, R$ 80,00. O gasto sai da viagem.").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()

        // O botão do diálogo é o último "Apagar gasto" da árvore.
        regra.onAllNodesWithText("Apagar gasto").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        regra.waitUntil(30_000) { voltou }
        assertEquals(listOf(v.gasto().id), repo.gastosApagados)
    }

    @Test fun apagarComFalhaMostraNaoDeuCerto() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val vm = desenhar(repo, v.gasto().id.toString())
        repo.erroNaProximaEscrita = IllegalStateException("x")
        vm.pedirApagar()
        vm.confirmarApagar()
        regra.waitForIdle()
        regra.onNodeWithText("Não deu certo").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível apagar o gasto. Tente novamente.").assertIsDisplayed()
        regra.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test fun gastoApagadoMostraNaoEncontrado() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())
        repo.viagens.value = listOf(v.copy(dias = v.dias.map { it.copy(gastos = emptyList()) }))
        regra.waitForIdle()
        regra.onNodeWithText("Gasto não encontrado").assertIsDisplayed()
        assertTrue("sem gasto não há Editar", regra.onAllNodesWithText("Editar").fetchSemanticsNodes().isEmpty())
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString(), fontScale = 2f)
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }
}
