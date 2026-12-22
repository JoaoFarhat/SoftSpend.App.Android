package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.ParticipantesDaViagem
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tela do Detalhe da viagem compartilhada: a lista "Quem está na viagem" na
 * ordem certa, o "Remover" do dono, o "Sair" do convidado (fora do menu do
 * dono), os dois desligados sem conexão com "Precisa de conexão." e a viagem
 * só do dono sem nada novo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetalheViagemCompartilhadaViewTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-09-02T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )
    private val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val bia = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z"))

    private class SemServidor : ParticipantesDaViagem {
        val chamadas = mutableListOf<String>()
        override suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String) {
            chamadas += "REMOVER $userId"
        }
        override suspend fun sairDaViagem(cicloId: UUID, cicloBackendId: Long, meuId: String) {
            chamadas += "SAIR $meuId"
        }
    }

    private val servidor = SemServidor()

    /** As rotas pedidas pela tela ("gasto/{id}"). */
    private val rotas = mutableListOf<String>()

    private fun desenhar(
        papel: String,
        membros: List<MembroDaViagem>,
        meuId: String,
        conectado: Boolean = true,
        mudar: (Viagem) -> Viagem = { it },
        naoEnviados: Int = 0,
    ) {
        val viagem: Viagem = mudar(
            viagemDeTeste(titulo = "Lisboa", ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 3))
                .copy(backendId = 42, papel = papel, membros = membros),
        )
        val repo = FakeRepositorioViagens().apply {
            viagens.value = listOf(viagem)
            alteracoesNaoEnviadas = { naoEnviados }
        }
        val vm = DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
            usuarioId = { meuId },
            conectado = MutableStateFlow(conectado),
            participantes = servidor,
        )
        val lista = TodosGastosViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(TodosGastosViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        regra.setContent {
            SoftSpendTema { DetalheViagemView(vm = vm, lista = lista, aoVoltar = {}, irPara = { rotas += it }) }
        }
        regra.waitForIdle()
    }

    private fun existe(texto: String) =
        regra.onAllNodes(hasText(texto), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun abrirMenu() {
        regra.onNodeWithContentDescription("Ações da viagem").performClick()
        regra.waitForIdle()
    }

    @Test fun donoVeAListaNaOrdemComRemoverESemSair() {
        desenhar(PapelNaViagem.DONO, listOf(bia, dono), meuId = dono.id)

        regra.onNodeWithText("Quem está na viagem").assertIsDisplayed()
        val nomes = regra.onAllNodes(hasText("ana").or(hasText("bia")), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { it.boundsInRoot.top to it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() }
            .sortedBy { it.first }
            .map { it.second }
        assertEquals(listOf("ana", "bia"), nomes)
        assertTrue(existe("Dono"))
        assertTrue(existe("Convidado"))

        regra.onNodeWithContentDescription("Remover bia").assertIsEnabled()
        assertTrue(regra.onAllNodes(hasContentDescription("Remover ana")).fetchSemanticsNodes().isEmpty())
        assertTrue(!existe("Sair da viagem"))

        abrirMenu()
        assertTrue(existe("Editar viagem"))
        assertTrue(existe("Excluir viagem"))
        assertTrue(!existe("Sair da viagem"))
    }

    @Test fun donoClicaRemoverEConfirma() {
        desenhar(PapelNaViagem.DONO, listOf(dono, bia), meuId = dono.id)
        regra.onNodeWithContentDescription("Remover bia").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Remover bia da viagem?").assertIsDisplayed()
        regra.onNodeWithText("Os gastos que a pessoa lançou ficam nela.").assertIsDisplayed()
        regra.onNodeWithText("Remover").performClick()
        regra.waitForIdle()
        assertEquals(listOf("REMOVER conv-1"), servidor.chamadas)
    }

    @Test fun convidadoNaoTemEditarNemExcluirETemSair() {
        desenhar(PapelNaViagem.CONVIDADO, listOf(dono, bia), meuId = bia.id)

        regra.onNodeWithText("Quem está na viagem").assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Remover ana")).fetchSemanticsNodes().isEmpty())
        regra.onNodeWithText("Sair da viagem").assertIsEnabled()

        abrirMenu()
        assertTrue(!existe("Editar viagem"))
        assertTrue(!existe("Excluir viagem"))
    }

    @Test fun convidadoSaiComConfirmacao() {
        desenhar(PapelNaViagem.CONVIDADO, listOf(dono, bia), meuId = bia.id)
        regra.onNodeWithText("Sair da viagem").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Você deixa de ver esta viagem. Os gastos que você lançou ficam nela.").assertIsDisplayed()
        // O botão do diálogo (o da lista fica atrás dele).
        regra.onAllNodes(hasText("Sair da viagem")).onLast().performClick()
        regra.waitForIdle()
        assertEquals(listOf("SAIR conv-1"), servidor.chamadas)
    }

    @Test fun sairComGastoEmFalhaAbreOGastoEmVezDePrender() {
        var recusadoId: UUID? = null
        desenhar(
            PapelNaViagem.CONVIDADO, listOf(dono, bia), meuId = bia.id, naoEnviados = 1,
            mudar = { v ->
                val dia = v.dias.first()
                val recusado = gastoDeTeste(titulo = "Jantar", diaId = dia.id, syncStatus = SyncStatus.FAILED)
                    .copy(syncError = "Valor inválido.")
                recusadoId = recusado.id
                v.copy(dias = v.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(recusado)) else it })
            },
        )
        regra.onNodeWithText("Sair da viagem").performClick()
        regra.waitForIdle()
        regra.onAllNodes(hasText("Sair da viagem")).onLast().performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Ainda não dá para sair").assertIsDisplayed()
        regra.onNodeWithText(
            "Um gasto desta viagem não conseguiu ser enviado. Abra o gasto para corrigir ou apagar e saia depois.",
        ).assertIsDisplayed()
        regra.onNodeWithText("Abrir gasto").performClick()
        regra.waitForIdle()

        assertEquals(listOf("gasto/$recusadoId"), rotas)
        assertTrue(servidor.chamadas.isEmpty())
    }

    @Test fun semConexaoRemoverFicaDesligadoComAviso() {
        desenhar(PapelNaViagem.DONO, listOf(dono, bia), meuId = dono.id, conectado = false)
        regra.onNodeWithContentDescription("Remover bia").assertIsNotEnabled()
        regra.onNodeWithText("Precisa de conexão.").assertIsDisplayed()
    }

    @Test fun semConexaoSairFicaDesligadoComAviso() {
        desenhar(PapelNaViagem.CONVIDADO, listOf(dono, bia), meuId = bia.id, conectado = false)
        regra.onNodeWithText("Sair da viagem").assertIsNotEnabled()
        regra.onNodeWithText("Precisa de conexão.").assertIsDisplayed()
    }

    @Test fun viagemSemMembrosCarregadosNaoGanhaLinhaNova() {
        desenhar(PapelNaViagem.DONO, emptyList(), meuId = dono.id)
        assertTrue(!existe("Quem está na viagem"))
        assertTrue(!existe("Sair da viagem"))
        abrirMenu()
        assertTrue(existe("Editar viagem"))
    }

    @Test fun listaComSoODonoMostraAExplicacao() {
        desenhar(PapelNaViagem.DONO, listOf(dono), meuId = dono.id)
        regra.onNodeWithText("Quem está na viagem").assertIsDisplayed()
        regra.onNodeWithText("ana").assertIsDisplayed()
        regra.onNodeWithText("Só você está nesta viagem.").assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Remover ana")).fetchSemanticsNodes().isEmpty())
        assertTrue(!existe("Sair da viagem"))
        abrirMenu()
        assertTrue(existe("Editar viagem"))
    }
}
