package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O `if` do cabeçalho do Detalhe da viagem: "A reembolsar" e/ou "Quem está na
 * viagem" aparecem só quando devem, e o reembolso fica acima da lista.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CabecalhoDetalheViagemTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-09-02T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )
    private val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val euConvidado = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)

    private fun viagemBase(): Viagem =
        viagemDeTeste(titulo = "Lisboa", ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 3))
            .copy(backendId = 42, membros = listOf(dono))

    /** Um gasto comum, sem marca de "Quem pagou" — não pode ligar o reembolso sozinho. */
    private fun comGastoSemMarca(viagem: Viagem): Viagem {
        val dia = viagem.dias.first()
        val gastos = listOf(gastoDeTeste(titulo = "Mercado", valor = BigDecimal("30"), diaId = dia.id))
        return viagem.copy(dias = viagem.dias.map { if (it.id == dia.id) it.copy(gastos = gastos) else it })
    }

    /** Um gasto de R$ 12,50 do próprio bolso e um de R$ 80 no cartão da empresa. */
    private fun comGastosMarcados(viagem: Viagem): Viagem {
        val dia = viagem.dias.first()
        val gastos = listOf(
            gastoDeTeste(titulo = "Almoço", valor = BigDecimal("12.50"), diaId = dia.id)
                .copy(quemPagou = QuemPagou.PROPRIO),
            gastoDeTeste(titulo = "Táxi", valor = BigDecimal("80"), diaId = dia.id)
                .copy(quemPagou = QuemPagou.EMPRESA),
        )
        return viagem.copy(dias = viagem.dias.map { if (it.id == dia.id) it.copy(gastos = gastos) else it })
    }

    private fun desenhar(viagem: Viagem, meuId: String = dono.id) {
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
            usuarioId = { meuId },
        )
        val lista = TodosGastosViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(TodosGastosViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        regra.setContent {
            SoftSpendTema { DetalheViagemView(vm = vm, lista = lista, aoVoltar = {}) }
        }
        regra.waitForIdle()
    }

    private fun existe(texto: String) =
        regra.onAllNodes(hasText(texto, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun topo(texto: String) = regra.onNodeWithText(texto).fetchSemanticsNode().boundsInRoot.top

    @Test fun viagemSoDoDonoSemMarcaNaoMostraReembolsoNemParticipantes() {
        desenhar(comGastoSemMarca(viagemBase()))

        assertTrue(!existe("A reembolsar"))
        assertTrue(!existe("Quem está na viagem"))
    }

    @Test fun viagemSoDoDonoComMarcaMostraReembolsoSemParticipantes() {
        desenhar(comGastosMarcados(viagemBase()))

        regra.onNodeWithText("A reembolsar: R$ 12,50").assertIsDisplayed()
        assertTrue(!existe("Quem está na viagem"))
    }

    @Test fun viagemCompartilhadaSemMarcaMostraParticipantesESairSemReembolso() {
        val viagem = comGastoSemMarca(viagemBase())
            .copy(papel = PapelNaViagem.CONVIDADO, membros = listOf(dono, euConvidado))
        desenhar(viagem, meuId = euConvidado.id)

        regra.onNodeWithText("Quem está na viagem").assertIsDisplayed()
        regra.onNodeWithText("Sair da viagem").assertIsDisplayed()
        assertTrue(!existe("A reembolsar"))
    }

    @Test fun viagemCompartilhadaComMarcaMostraReembolsoAcimaDosParticipantes() {
        val viagem = comGastosMarcados(viagemBase())
            .copy(papel = PapelNaViagem.CONVIDADO, membros = listOf(dono, euConvidado))
        desenhar(viagem, meuId = euConvidado.id)

        regra.onNodeWithText("A reembolsar: R$ 12,50").assertIsDisplayed()
        regra.onNodeWithText("Quem está na viagem").assertIsDisplayed()
        assertTrue(topo("A reembolsar: R$ 12,50") < topo("Quem está na viagem"))
    }
}
