package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.rotuloDoPapel
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.ParticipantesDaViagem
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Viagem compartilhada no Detalhe da viagem: "Quem está na viagem" (dono
 * primeiro, nome de usuário, nunca e-mail), o dono com "Remover" e sem
 * "Sair", o convidado sem editar/apagar e com "Sair", os dois desligados sem
 * conexão, e a viagem só do dono sem nada novo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ParticipantesDaViagemViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val conectado = MutableStateFlow(true)

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val bia = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z"))
    private val caio = MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-21T10:00:00Z"))

    /** Chamadas ao servidor, como texto: "REMOVER 42 conv-1", "SAIR 42 conv-1". */
    private class ParticipantesFalsos : ParticipantesDaViagem {
        val chamadas = mutableListOf<String>()
        var falha: Exception? = null
        var aoSair: () -> Unit = {}

        override suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String) {
            falha?.let { throw it }
            chamadas += "REMOVER $cicloBackendId $userId"
        }

        override suspend fun sairDaViagem(cicloId: UUID, cicloBackendId: Long, meuId: String) {
            falha?.let { throw it }
            chamadas += "SAIR $cicloBackendId $meuId"
            aoSair()
        }
    }

    private val servidor = ParticipantesFalsos()

    private fun viagem(papel: String, membros: List<MembroDaViagem>, backendId: Long? = 42): Viagem =
        viagemDeTeste(titulo = "Lisboa", ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 3))
            .copy(backendId = backendId, papel = papel, membros = membros)

    private fun abrir(viagem: Viagem, meuId: String): DetalheViagemViewModel {
        repo.viagens.value = listOf(viagem)
        return DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
            usuarioId = { meuId },
            conectado = conectado,
            participantes = servidor,
        ).also { scheduler.advanceUntilIdle() }
    }

    // region Lista

    @Test fun listaComDonoPrimeiroEConvidadosPelaOrdemDeEntradaSemEmail() {
        // O servidor (ou o banco) pode trazer em qualquer ordem: a tela põe o dono primeiro.
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(caio, bia, dono)), meuId = dono.id)
        val lista = vm.estado.value.participantes

        assertEquals(listOf("ana", "bia", "caio"), lista.map { it.username })
        assertEquals(listOf("Dono", "Convidado", "Convidado"), lista.map { rotuloDoPapel(it.papel) })
        // O que a linha mostra é o nome de usuário e o papel: nada de e-mail.
        assertTrue(lista.none { "@" in it.username })
        assertEquals("Quem está na viagem", EstadoDetalheViagem.TITULO_PARTICIPANTES)
    }

    @Test fun viagemSemMembrosCarregadosNaoGanhaLinhaNova() {
        val vm = abrir(viagem(PapelNaViagem.DONO, emptyList()), meuId = dono.id)
        val estado = vm.estado.value
        assertTrue(estado.participantes.isEmpty())
        assertNull(estado.avisoSozinho)
        assertFalse(estado.podeSair)
        // Só do dono: o menu segue como antes.
        assertTrue(estado.podeEditar)
        assertTrue(estado.podeConvidar)
    }

    @Test fun listaComSoODonoMostraODonoEAExplicacao() {
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono)), meuId = dono.id)
        val estado = vm.estado.value
        assertEquals(listOf(dono), estado.participantes)
        assertEquals("Só você está nesta viagem.", estado.avisoSozinho)
        assertFalse(estado.podeRemover(dono))
        assertFalse(estado.podeSair)
        assertTrue(estado.podeEditar)
        assertTrue(estado.podeConvidar)
    }

    // endregion

    // region Dono

    @Test fun donoTemRemoverNosConvidadosENuncaSair() {
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono, bia, caio)), meuId = dono.id)
        val estado = vm.estado.value

        assertTrue(estado.podeEditar)
        assertFalse(estado.podeSair)
        assertFalse(estado.podeRemover(dono))
        assertTrue(estado.podeRemover(bia))
        assertTrue(estado.podeRemover(caio))
        assertTrue(estado.acoesDeMembrosLigadas)

        // Mesmo chamando direto, o dono não sai.
        vm.pedirSair()
        assertFalse(vm.estado.value.confirmandoSair)
    }

    @Test fun removerPedeConfirmacaoComONomeEChamaOServidor() {
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono, bia)), meuId = dono.id)

        vm.pedirRemover(bia)
        assertEquals(bia, vm.estado.value.confirmandoRemover)
        assertEquals("Remover bia da viagem?", vm.estado.value.tituloRemover)
        assertEquals("Os gastos que a pessoa lançou ficam nela.", EstadoDetalheViagem.TEXTO_REMOVER)

        vm.confirmarRemover()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("REMOVER 42 conv-1"), servidor.chamadas)
        assertNull(vm.estado.value.confirmandoRemover)
        assertFalse(vm.estado.value.mexendoNosMembros)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun cancelarRemoverNaoChamaOServidor() {
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono, bia)), meuId = dono.id)
        vm.pedirRemover(bia)
        vm.cancelarRemover()
        vm.confirmarRemover()
        scheduler.advanceUntilIdle()
        assertTrue(servidor.chamadas.isEmpty())
    }

    @Test fun falhaAoRemoverViraDialogo() {
        servidor.falha = APIError.ServerError("erro", "req-1", 500)
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono, bia)), meuId = dono.id)
        vm.pedirRemover(bia)
        vm.confirmarRemover()
        scheduler.advanceUntilIdle()
        assertNotNull(vm.estado.value.erro)
        assertFalse(vm.estado.value.mexendoNosMembros)
    }

    // endregion

    // region Convidado

    @Test fun convidadoNaoEditaNemApagaETemSair() {
        val vm = abrir(viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia)), meuId = bia.id)
        val estado = vm.estado.value

        assertFalse(estado.podeEditar)
        assertFalse(estado.podeConvidar)
        assertTrue(estado.podeSair)
        assertTrue(estado.participantes.none { estado.podeRemover(it) })

        // "Excluir viagem" não abre nem chamando direto.
        vm.pedirExcluir()
        assertFalse(vm.estado.value.confirmandoExcluir)
    }

    @Test fun sairPedeConfirmacaoChamaOServidorEVolta() {
        val v = viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia))
        servidor.aoSair = { repo.viagens.value = emptyList() }
        val vm = abrir(v, meuId = bia.id)

        vm.pedirSair()
        assertTrue(vm.estado.value.confirmandoSair)
        assertEquals("Sair da viagem?", EstadoDetalheViagem.TITULO_SAIR)
        assertEquals(
            "Você deixa de ver esta viagem. Os gastos que você lançou ficam nela.",
            EstadoDetalheViagem.TEXTO_SAIR,
        )

        vm.confirmarSair()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("SAIR 42 conv-1"), servidor.chamadas)
        assertTrue(vm.estado.value.concluido)
        // A viagem sumiu do aparelho (lista, Início e widget leem o mesmo banco).
        assertTrue(repo.viagens.value.none { it.id == v.id })
    }

    @Test fun sairComGastoAindaNaoEnviadoNaoSai() {
        repo.alteracoesNaoEnviadas = { 1 }
        val vm = abrir(viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia)), meuId = bia.id)
        vm.pedirSair()
        vm.confirmarSair()
        scheduler.advanceUntilIdle()

        assertTrue(servidor.chamadas.isEmpty())
        assertFalse(vm.estado.value.concluido)
        // Só aguardando envio: espera, sem gasto para abrir.
        assertEquals(SaidaBloqueada(EstadoDetalheViagem.AVISO_GASTOS_PENDENTES), vm.estado.value.saidaBloqueada)

        vm.saidaBloqueadaLida()
        assertNull(vm.estado.value.saidaBloqueada)
    }

    /**
     * Gasto recusado pelo servidor não sai do lugar sozinho: o aviso leva a ele
     * (corrigir ou apagar), e o convidado não fica preso na viagem.
     */
    @Test fun sairComGastoEmFalhaOfereceAbrirOGasto() {
        val base = viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia))
        val dia = base.dias.first()
        val aguardando = gastoDeTeste(titulo = "Táxi", diaId = dia.id, syncStatus = SyncStatus.PENDING)
        val recusado = gastoDeTeste(titulo = "Jantar", diaId = dia.id, syncStatus = SyncStatus.FAILED)
            .copy(syncError = "Valor inválido.")
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(aguardando, recusado)) else it })
        repo.alteracoesNaoEnviadas = { 2 }
        val vm = abrir(v, meuId = bia.id)

        vm.pedirSair()
        vm.confirmarSair()
        scheduler.advanceUntilIdle()

        assertTrue(servidor.chamadas.isEmpty())
        assertEquals(
            SaidaBloqueada(EstadoDetalheViagem.AVISO_GASTO_COM_FALHA, recusado.id),
            vm.estado.value.saidaBloqueada,
        )

        // Apagou o gasto e o envio terminou: agora sai.
        vm.saidaBloqueadaLida()
        repo.alteracoesNaoEnviadas = { 0 }
        vm.pedirSair()
        vm.confirmarSair()
        scheduler.advanceUntilIdle()
        assertEquals(listOf("SAIR 42 conv-1"), servidor.chamadas)
        assertTrue(vm.estado.value.concluido)
    }

    @Test fun falhaAoSairFicaNaTelaComDialogo() {
        servidor.falha = IOException("sem rede")
        val vm = abrir(viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia)), meuId = bia.id)
        vm.pedirSair()
        vm.confirmarSair()
        scheduler.advanceUntilIdle()
        assertFalse(vm.estado.value.concluido)
        assertNotNull(vm.estado.value.erro)
    }

    // endregion

    // region Sem conexão

    @Test fun semConexaoRemoverDoDonoFicaDesligado() {
        conectado.value = false
        val vm = abrir(viagem(PapelNaViagem.DONO, listOf(dono, bia)), meuId = dono.id)
        val estado = vm.estado.value

        assertFalse(estado.conectado)
        assertFalse(estado.acoesDeMembrosLigadas)
        assertTrue(estado.podeRemover(bia)) // o botão aparece, desligado
        assertEquals("Precisa de conexão.", EstadoDetalheViagem.AVISO_SEM_CONEXAO)

        vm.pedirRemover(bia)
        assertNull(vm.estado.value.confirmandoRemover)

        // A rede volta: liga sozinho.
        conectado.value = true
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.acoesDeMembrosLigadas)
        vm.pedirRemover(bia)
        assertEquals(bia, vm.estado.value.confirmandoRemover)
    }

    @Test fun semConexaoSairDoConvidadoFicaDesligado() {
        conectado.value = false
        val vm = abrir(viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia)), meuId = bia.id)

        assertTrue(vm.estado.value.podeSair)
        assertFalse(vm.estado.value.acoesDeMembrosLigadas)
        vm.pedirSair()
        assertFalse(vm.estado.value.confirmandoSair)
    }

    @Test fun conexaoCaiComODialogoAbertoNaoChamaOServidor() {
        val vm = abrir(viagem(PapelNaViagem.CONVIDADO, listOf(dono, bia)), meuId = bia.id)
        vm.pedirSair()
        conectado.value = false
        scheduler.advanceUntilIdle()
        vm.confirmarSair()
        scheduler.advanceUntilIdle()
        assertTrue(servidor.chamadas.isEmpty())
        assertFalse(vm.estado.value.concluido)
    }

    // endregion
}
