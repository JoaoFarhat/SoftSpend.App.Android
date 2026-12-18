package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para Lançar / Editar gasto: os
 * textos do §7.5, a faixa da diária, a fonte em 200% e a semântica (chip
 * escolhido com `selected`, "Categoria" como cabeçalho, a câmera decorativa).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfirmarGastoViewTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    /** 1 a 10/07, diária 450, com R$ 100 já gastos hoje (dia 5). */
    private fun viagem(): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(10))
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(5)) dia.copy(gastos = listOf(gastoDeTeste(titulo = "Padaria", valor = BigDecimal("100"), diaId = dia.id))) else dia
            },
        )
    }

    private fun vm(repo: FakeRepositorioViagens, viagem: Viagem, gastoId: String? = null): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        val args = mutableMapOf<String, Any?>(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())
        if (gastoId != null) args[LancarGastoViewModel.ARG_GASTO_ID] = gastoId
        return LancarGastoViewModel(repo, relogio, SavedStateHandle(args))
    }

    private fun desenhar(vm: LancarGastoViewModel, fontScale: Float = 1f, aoVoltar: () -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    LancarGastoView(vm = vm, aoVoltar = aoVoltar)
                }
            }
        }
        regra.waitForIdle()
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }
    private val ehRodinha = SemanticsMatcher("é indicador de progresso") {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null
    }

    @Test fun novoGastoMostraOsTextosDoIos() {
        desenhar(vm(FakeRepositorioViagens(), viagem()))
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        regra.onNodeWithText("Novo gasto").assertIsDisplayed()
        regra.onNode(hasContentDescription("Valor em reais")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Descrição")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasContentDescription("Data, 5 de julho")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Categoria") and ehCabecalho).performScrollTo().assertIsDisplayed()
        for (nome in listOf("Alimentação", "Transporte", "Lazer", "Compras", "Outros")) {
            regra.onNodeWithText(nome).performScrollTo().assertIsDisplayed()
        }
        regra.onNode(hasText("Alimentação") and isSelected()).assertExists()
        regra.onNodeWithText("Salvar gasto").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test fun erroNaPrimeiraLeituraMostraTentarDeNovoSemRodinha() {
        val base = FakeRepositorioViagens()
        val v = viagem()
        base.viagens.value = listOf(v)
        val quebrado = object : Repositorio by base {
            override fun observarViagem(cicloId: UUID): Flow<Viagem?> = flow {
                throw IllegalStateException("página corrompida")
            }
        }
        val vmQuebrado = LancarGastoViewModel(
            quebrado,
            relogio,
            SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to v.id.toString())),
        )

        desenhar(vmQuebrado)

        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Salvar gasto").assertDoesNotExist()
        assertTrue(regra.onAllNodes(ehRodinha).fetchSemanticsNodes().isEmpty())
    }

    @Test fun faixaDaDiariaHojeAindaSobraEPassa() {
        val vm = vm(FakeRepositorioViagens(), viagem())
        desenhar(vm)
        vm.mudarValor("50")
        regra.waitForIdle()
        regra.onNodeWithText("Hoje ainda sobra R$ 300,00 depois deste").performScrollTo().assertIsDisplayed()
        vm.mudarValor("400")
        regra.waitForIdle()
        regra.onNodeWithText("Passa R$ 50,00 da diária").performScrollTo().assertIsDisplayed()
    }

    @Test fun valorAcimaDoTetoAvisa() {
        val vm = vm(FakeRepositorioViagens(), viagem())
        desenhar(vm)
        vm.mudarValor("100.000.000,00")
        regra.waitForIdle()
        regra.onNodeWithText("O valor máximo é R$ 99.999.999,99").performScrollTo().assertIsDisplayed()
    }

    @Test fun preencherESalvarFecha() {
        val repo = FakeRepositorioViagens()
        var voltou = false
        desenhar(vm(repo, viagem())) { voltou = true }
        regra.onNode(hasContentDescription("Valor em reais")).performTextInput("43,10")
        regra.onNode(hasContentDescription("Descrição")).performScrollTo().performTextInput("Almoço")
        regra.onNodeWithText("Transporte").performScrollTo().performClick()
        regra.onNodeWithText("Salvar gasto").performClick()
        regra.waitUntil(30_000) { voltou }
        assertEquals("Almoço", repo.gastosGravados.single().titulo)
    }

    @Test fun falhaAoSalvarMostraOAvisoNoFormulario() {
        val repo = FakeRepositorioViagens()
        val vm = vm(repo, viagem())
        desenhar(vm)
        vm.mudarTitulo("Almoço")
        vm.mudarValor("43,10")
        repo.erroNaProximaEscrita = IllegalStateException("x")
        regra.onNodeWithText("Salvar gasto").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Não foi possível salvar o gasto. Tente novamente.").performScrollTo().assertIsDisplayed()
    }

    @Test fun editarMostraOStatusEOBotaoDeEditar() {
        val v = viagem()
        val gasto = v.dias.first { it.data == d(5) }.gastos.single()
        desenhar(vm(FakeRepositorioViagens(), v, gasto.id.toString()))
        regra.onNodeWithText("Editar gasto").assertIsDisplayed()
        regra.onNodeWithText("Salvar alterações").assertIsDisplayed()
        regra.onNode(hasContentDescription("Data, 5 de julho")).performScrollTo().assertIsDisplayed()
    }

    @Test fun cancelarFechaSemPerguntar() {
        var voltou = false
        desenhar(vm(FakeRepositorioViagens(), viagem())) { voltou = true }
        regra.onNodeWithText("Cancelar").performClick()
        regra.waitForIdle()
        assertTrue(voltou)
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        desenhar(vm(FakeRepositorioViagens(), viagem()), fontScale = 2f)
        regra.onNodeWithText("Salvar gasto").assertIsDisplayed()
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }

    @Test fun simbolosDecorativosNaoAparecemNaArvore() {
        desenhar(vm(FakeRepositorioViagens(), viagem()))
        // Quem fala é o campo ("Valor em reais") e a linha da data; o "R$" e os textos dela ficam fora.
        assertTrue(regra.onAllNodes(hasText("R$")).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodes(hasText("Domingo, 05/07")).fetchSemanticsNodes().isEmpty())
        // A mesma data existe na árvore sem os textos soltos: só a frase da linha inteira.
        regra.onNode(hasContentDescription("Data, 5 de julho") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }
}
