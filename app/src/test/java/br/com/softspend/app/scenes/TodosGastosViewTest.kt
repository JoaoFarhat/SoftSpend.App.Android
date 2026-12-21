package br.com.softspend.app.scenes

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para Todos os gastos e o Detalhe da
 * viagem: os textos do §7.7 (busca, chips, cabeçalho do dia, vazios, menu
 * "Ações da viagem" e o excluir), a fonte em 200% e a semântica (cabeçalho do
 * dia num nó, a linha com a frase inteira, o chip escolhido com `selected`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodosGastosViewTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    /** Cuiabá, 1 a 10/07 (diária 450), com "Almoço" R$ 80 sem foto no dia 3. */
    private fun viagem(): Viagem {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(10))
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(3)) {
                    dia.copy(gastos = listOf(gastoDeTeste(titulo = "Almoço", valor = BigDecimal("80"), diaId = dia.id, comComprovante = false)))
                } else {
                    dia
                }
            },
        )
    }

    /** A leitura do Início emite a viagem e quebra como o SQLite; a releitura volta ao repositório bom. */
    private class RepositorioComInicioQuebrado(
        private val base: Repositorio,
        private val viagem: Viagem,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> {
            chamadas++
            if (chamadas > 1) return base.observarViagemDoInicio(hoje)
            return flow {
                emit(viagem)
                throw SQLiteException("página corrompida")
            }
        }
    }

    /** As duas primeiras leituras da viagem (Detalhe e lista) quebram; as releituras voltam ao repositório bom. */
    private class RepositorioComViagemQuebrada(
        private val base: Repositorio,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarViagem(cicloId: UUID): Flow<Viagem?> {
            chamadas++
            if (chamadas > 2) return base.observarViagem(cicloId)
            return flow { throw SQLiteException("página corrompida") }
        }
    }

    private fun lista(repo: Repositorio, vararg args: Pair<String, String?>) =
        TodosGastosViewModel(repo, relogio, SavedStateHandle(mapOf(*args)))

    private fun desenharRaiz(repo: Repositorio, fontScale: Float = 1f, irPara: (String) -> Unit = {}): TodosGastosViewModel {
        val vm = lista(repo)
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    TodosGastosView(vm = vm, raiz = true, irPara = irPara)
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }

    @Test fun raizMostraOsTextosDoIos() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem()) }
        desenharRaiz(repo)
        regra.onNode(hasText("Gastos") and ehCabecalho).assertIsDisplayed()
        regra.onNodeWithText("Cuiabá · 1 a 10 de julho").assertIsDisplayed()
        regra.onNode(hasContentDescription("Buscar gasto ou local")).assertIsDisplayed()
        regra.onNode(hasText("Todos") and isSelected()).assertIsDisplayed()
        regra.onNodeWithText("Sem foto (1)").assertIsDisplayed()
        regra.onNode(hasContentDescription("Filtrar por categoria")).assertExists()
        // Cabeçalho do dia: um nó, cabeçalho, com a frase do iOS.
        regra.onNode(hasContentDescription("Sexta, 3: R$ 80,00 de R$ 450") and ehCabecalho).assertExists()
        // A linha: uma frase só.
        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto") and hasClickAction()).assertExists()
    }

    @Test fun tocarNaLinhaAbreODetalheDoGasto() {
        val v = viagem()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        var rota = ""
        desenharRaiz(repo) { rota = it }
        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto")).performClick()
        assertEquals("gasto/${v.dias[2].gastos.single().id}", rota)
    }

    @Test fun vazioSemGastos() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagemDeTeste(ida = d(1), volta = d(10))) }
        desenharRaiz(repo)
        regra.onNodeWithText("Nenhum gasto aqui").assertIsDisplayed()
    }

    @Test fun falhaDeLeituraMostraTentarDeNovoSemVazioNemGastosVelhos() {
        val v = viagem()
        val base = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        desenharRaiz(RepositorioComInicioQuebrado(base, v))

        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Nenhum gasto aqui").assertDoesNotExist()
        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto")).assertDoesNotExist()
        regra.onNode(hasContentDescription("Buscar gasto ou local")).assertDoesNotExist()

        regra.onNodeWithText("OK").performClick()
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()

        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto")).assertExists()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    @Test fun buscaSemResultadoMostraNenhumGastoEncontrado() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem()) }
        desenharRaiz(repo)
        regra.onNode(hasContentDescription("Buscar gasto ou local")).performTextInput("hotel")
        regra.waitForIdle()
        regra.onNodeWithText("Nenhum gasto encontrado").assertIsDisplayed()
        regra.onNode(hasContentDescription("Limpar busca")).performClick()
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto")).assertExists()
    }

    @Test fun semFotoFicaEscolhidoETocarDeNovoVolta() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem()) }
        desenharRaiz(repo)
        regra.onNodeWithText("Sem foto (1)").performClick()
        regra.waitForIdle()
        regra.onNode(hasText("Sem foto (1)") and isSelected()).assertExists()
        regra.onNodeWithText("Sem foto (1)").performClick()
        regra.waitForIdle()
        regra.onNode(hasText("Todos") and isSelected()).assertExists()
    }

    @Test fun menuDeCategoria() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem()) }
        desenharRaiz(repo)
        regra.onNode(hasContentDescription("Filtrar por categoria")).performClick()
        regra.onNodeWithText("Todas as categorias").assertIsDisplayed()
        regra.onNodeWithText("Lazer").performClick()
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Categoria, Lazer") and isSelected()).assertExists()
        regra.onNodeWithText("Nenhum gasto aqui").assertIsDisplayed()
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem()) }
        desenharRaiz(repo, fontScale = 2f)
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }

    // region Detalhe da viagem

    private fun desenharDetalhe(
        repo: Repositorio,
        v: Viagem,
        aoVoltar: () -> Unit = {},
        irPara: (String) -> Unit = {},
    ): Pair<DetalheViagemViewModel, TodosGastosViewModel> {
        val args = mapOf(DetalheViagemViewModel.ARG_CICLO_ID to v.id.toString())
        val vm = DetalheViagemViewModel(repo, SavedStateHandle(args))
        val lista = TodosGastosViewModel(repo, relogio, SavedStateHandle(args))
        regra.setContent {
            SoftSpendTema { DetalheViagemView(vm = vm, lista = lista, aoVoltar = aoVoltar, irPara = irPara) }
        }
        regra.waitForIdle()
        return vm to lista
    }

    @Test fun detalheDaViagemTemTituloSubtituloEMenu() {
        val v = viagem()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        var rota = ""
        desenharDetalhe(repo, v, irPara = { rota = it })
        regra.onNode(hasText("Gastos") and ehCabecalho).assertIsDisplayed()
        regra.onNodeWithText("Cuiabá · 1 a 10 de julho").assertIsDisplayed()
        regra.onNode(hasContentDescription("Voltar")).assertIsDisplayed()
        assertEquals(listOf(v.id), repo.viagensAbertas)

        regra.onNode(hasContentDescription("Ações da viagem")).performClick()
        for (item in listOf("Lançar gasto", "Importar fatura do cartão", "Fechar viagem e PDF", "Editar viagem", "Excluir viagem")) {
            regra.onNodeWithText(item).assertIsDisplayed()
        }
        regra.onNodeWithText("Lançar gasto").performClick()
        assertEquals("lancar/${v.id}", rota)
    }

    /** "Importar fatura do cartão" (docs/comprovante-android.md §9) abre a tela da fatura daquela viagem. */
    @Test fun menuDaViagemAbreImportarFatura() {
        val v = viagem()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        var rota = ""
        desenharDetalhe(repo, v, irPara = { rota = it })
        regra.onNode(hasContentDescription("Ações da viagem")).performClick()
        regra.onNodeWithText("Importar fatura do cartão").performClick()
        assertEquals("importar_fatura/${v.id}", rota)
    }

    @Test fun excluirViagemPedeConfirmacaoEVolta() {
        val v = viagem()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        var voltou = false
        desenharDetalhe(repo, v, aoVoltar = { voltou = true })
        regra.onNode(hasContentDescription("Ações da viagem")).performClick()
        regra.onNodeWithText("Excluir viagem").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Excluir Cuiabá?").assertIsDisplayed()
        regra.onNodeWithText("A viagem e todos os gastos dela serão apagados.").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        regra.onNodeWithText("Excluir viagem").performClick()
        regra.waitUntil(30_000) { voltou }
        assertTrue(repo.viagens.value.isEmpty())
    }

    @Test fun falhaDeLeituraNoDetalheMostraTentarDeNovoERecomecaAsDuasLeituras() {
        val v = viagem()
        val base = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        val (vm, lista) = desenharDetalhe(RepositorioComViagemQuebrada(base), v)

        assertTrue(vm.estado.value.leituraFalhou)
        assertTrue(lista.estado.value.leituraFalhou)
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNode(hasContentDescription("Ações da viagem")).assertDoesNotExist()
        regra.onNodeWithText("Nenhum gasto aqui").assertDoesNotExist()

        regra.onAllNodesWithText("OK").onFirst().performClick()
        regra.waitForIdle()
        if (regra.onAllNodesWithText("OK").fetchSemanticsNodes().isNotEmpty()) {
            regra.onAllNodesWithText("OK").onFirst().performClick()
            regra.waitForIdle()
        }
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()

        assertFalse(vm.estado.value.leituraFalhou)
        assertFalse(lista.estado.value.leituraFalhou)
        assertEquals(v.id, vm.estado.value.viagem?.id)
        regra.onNode(hasContentDescription("Ações da viagem")).assertExists()
        regra.onNode(hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto")).assertExists()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    // endregion
}
