package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuemPagouTelasTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun viagem(): Viagem = viagemDeTeste(ida = d(1), volta = d(10))

    private fun viagemComGasto(quemPagou: QuemPagou?): Viagem {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(
            titulo = "Almoço",
            valor = BigDecimal("80"),
            diaId = dia.id,
            comComprovante = false,
        ).copy(quemPagou = quemPagou)
        return base.copy(
            dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it },
        )
    }

    private fun Viagem.gasto() = dias.first { it.data == d(5) }.gastos.single()

    private fun vmLancar(repo: FakeRepositorioViagens, viagem: Viagem, gastoId: String? = null): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        val args = mutableMapOf<String, Any?>(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())
        if (gastoId != null) args[LancarGastoViewModel.ARG_GASTO_ID] = gastoId
        return LancarGastoViewModel(repo, relogio, SavedStateHandle(args))
    }

    private fun desenharLancar(vm: LancarGastoViewModel, fontScale: Float = 1f) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    LancarGastoView(vm = vm, aoVoltar = {})
                }
            }
        }
        regra.waitUntil(5_000) { vm.estado.value.viagem != null }
        regra.waitForIdle()
    }

    private fun desenharDetalhe(repo: FakeRepositorioViagens, gastoId: String): DetalheGastoViewModel {
        val vm = DetalheGastoViewModel(
            repositorio = repo,
            salvo = SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId)),
            lerNotaSalva = { null },
            trabalho = Dispatchers.Unconfined,
            relogio = relogio,
        )
        regra.setContent {
            SoftSpendTema {
                DetalheGastoView(vm = vm, aoVoltar = {})
            }
        }
        regra.waitUntil(5_000) { !vm.estado.value.carregando }
        regra.waitForIdle()
        return vm
    }

    private fun SemanticsNode.selecionadoOuEmItemSelecionado(): Boolean {
        var atual: SemanticsNode? = this
        while (atual != null) {
            if (atual.config.getOrNull(SemanticsProperties.Selected) == true) return true
            atual = atual.parent
        }
        return false
    }

    private fun conferirSomenteCartaoSelecionadoNoMenu() {
        val esperado = mapOf(
            "Não informado" to false,
            "Do próprio bolso" to false,
            "Cartão da empresa" to true,
            "Adiantamento" to false,
        )
        for ((rotulo, selecionado) in esperado) {
            val achouSelecionado = regra.onAllNodesWithText(rotulo, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .any { it.selecionadoOuEmItemSelecionado() }
            assertEquals("selected de \"$rotulo\"", selecionado, achouSelecionado)
        }
    }

    private fun escolherCartaoDaEmpresa() {
        regra.onNode(hasContentDescription("Quem pagou, Não informado") and hasClickAction())
            .performScrollTo()
            .performClick()
        regra.onNodeWithText("Cartão da empresa").performClick()
        regra.waitForIdle()
    }

    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)

    @Test fun lancarAbreComNaoInformadoEOTextoDeAjuda() {
        val v = viagem()
        desenharLancar(vmLancar(FakeRepositorioViagens(), v))

        regra.onNode(hasContentDescription("Quem pagou, Não informado") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
        regra.onNodeWithText("Só o que você pagou do próprio bolso entra no total a reembolsar.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test fun escolherCartaoDaEmpresaAtualizaRotuloEMarcaSoEsseItem() {
        val v = viagem()
        desenharLancar(vmLancar(FakeRepositorioViagens(), v))

        escolherCartaoDaEmpresa()

        regra.onNode(hasContentDescription("Quem pagou, Cartão da empresa") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        regra.onNodeWithText("Não informado").assertIsDisplayed()
        conferirSomenteCartaoSelecionadoNoMenu()
    }

    @Test fun editarGastoProprioAbreEmDoProprioBolso() {
        val v = viagemComGasto(QuemPagou.PROPRIO)
        desenharLancar(vmLancar(FakeRepositorioViagens(), v, v.gasto().id.toString()))

        regra.onNode(hasContentDescription("Quem pagou, Do próprio bolso") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test fun salvandoDesligaOSeletor() {
        val repo = FakeRepositorioViagens()
        repo.segurarEscrita = CompletableDeferred()
        val v = viagem()
        val vm = vmLancar(repo, v)
        desenharLancar(vm)

        try {
            regra.onNode(hasContentDescription("Valor em reais")).performTextInput("43,10")
            regra.onNode(hasContentDescription("Descrição")).performScrollTo().performTextInput("Almoço")
            regra.onNodeWithText("Salvar gasto").performClick()
            regra.waitUntil(5_000) { vm.estado.value.rascunho.salvando }

            regra.onNode(hasContentDescription("Quem pagou, Não informado"))
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsNotEnabled()
        } finally {
            repo.segurarEscrita?.complete(Unit)
        }
    }

    @Test fun detalheMostraPagoComMarcaENadaSemMarca() {
        val v = viagemComGasto(QuemPagou.ADIANTAMENTO)
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        desenharDetalhe(repo, v.gasto().id.toString())

        regra.onNodeWithText("Pago: Adiantamento").performScrollTo().assertIsDisplayed()

        repo.viagens.value = listOf(
            v.copy(
                dias = v.dias.map { dia ->
                    dia.copy(gastos = dia.gastos.map { it.copy(quemPagou = null) })
                },
            ),
        )
        regra.waitForIdle()

        assertTrue(
            regra.onAllNodes(hasText("Pago:", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test fun fonte200CartaoDaEmpresaApareceSemCorte() {
        val v = viagem()
        desenharLancar(vmLancar(FakeRepositorioViagens(), v), fontScale = 2f)

        escolherCartaoDaEmpresa()

        val interacao = regra.onNode(hasText("Cartão da empresa"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        val no = interacao.fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val layout = layouts.singleOrNull()
        assertTrue("o texto não expôs o layout", layout != null)
        assertFalse("\"Cartão da empresa\" cortado na fonte 200%", layout!!.cortado())
    }
}
