package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/**
 * §9.6 de `docs/telas-android.md`: gasto apagado em outro aparelho com a tela
 * aberta vira "Gasto não encontrado"; apagar com falha mostra "Não deu certo";
 * apagar pede confirmação e não apaga duas vezes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetalheGastoViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun viagemComGasto(): Pair<Viagem, UUID> {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("80"), diaId = base.dias[1].id)
        return base.copy(dias = base.dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it }) to gasto.id
    }

    private fun abrir(gastoId: UUID): DetalheGastoViewModel =
        DetalheGastoViewModel(repo, SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId.toString())))
            .also { scheduler.advanceUntilIdle() }

    @Test fun mostraOGastoComODiaEAViagem() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val e = abrir(id).estado.value
        assertFalse(e.carregando)
        assertEquals("Almoço", e.gasto?.gasto?.titulo)
        assertEquals(d(2), e.gasto?.dia?.data)
        assertEquals(viagem.id, e.gasto?.viagem?.id)
    }

    @Test fun gastoInexistenteNaoEncontrado() {
        repo.viagens.value = listOf(viagemComGasto().first)
        val e = abrir(UUID.randomUUID()).estado.value
        assertFalse(e.carregando)
        assertNull(e.gasto)
    }

    /** O sync apagou o gasto (404 em outro aparelho) com a tela aberta. */
    @Test fun gastoApagadoEmOutroAparelhoDuranteATela() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        assertNotNull(vm.estado.value.gasto)

        repo.viagens.value = listOf(viagem.copy(dias = viagem.dias.map { it.copy(gastos = emptyList()) }))
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.gasto)
    }

    @Test fun apagarPedeConfirmacaoAntes() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.pedirApagar()
        assertTrue(vm.estado.value.confirmandoApagar)
        assertTrue(repo.gastosApagados.isEmpty())

        vm.cancelarApagar()
        assertFalse(vm.estado.value.confirmandoApagar)
        assertTrue(repo.gastosApagados.isEmpty())
    }

    @Test fun apagarComSucessoVolta() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.pedirApagar()
        vm.confirmarApagar()
        scheduler.advanceUntilIdle()
        assertEquals(listOf(id), repo.gastosApagados)
        assertTrue(vm.estado.value.concluido)
        assertFalse(vm.estado.value.apagando)
    }

    @Test fun apagarComFalhaMostraNaoDeuCerto() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroNaProximaEscrita = IllegalStateException("falhou")
        vm.pedirApagar()
        vm.confirmarApagar()
        scheduler.advanceUntilIdle()

        val erro = vm.estado.value.erro!!
        assertEquals("Não deu certo", erro.titulo)
        assertEquals("Não foi possível apagar o gasto. Tente novamente.", erro.mensagem)
        assertFalse(vm.estado.value.concluido)
        assertFalse("o botão volta a funcionar", vm.estado.value.apagando)

        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun apagandoNaoApagaDuasVezes() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.segurarEscrita = CompletableDeferred()
        vm.pedirApagar()
        vm.confirmarApagar()
        vm.confirmarApagar()
        vm.pedirApagar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.apagando)
        assertFalse("não reabre a confirmação enquanto apaga", vm.estado.value.confirmandoApagar)

        repo.segurarEscrita!!.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.gastosApagados.size)
    }
}
