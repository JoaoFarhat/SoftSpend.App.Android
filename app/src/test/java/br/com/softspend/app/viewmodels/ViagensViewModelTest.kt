package br.com.softspend.app.viewmodels

import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * §9.2 de `docs/telas-android.md`: a separação agora/próximas/anteriores e a
 * próxima página pedida uma vez só na última linha.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ViagensViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }

    @Before fun preparar() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        repo.viagens.value = emptyList()
    }

    @After fun limpar() = Dispatchers.resetMain()

    private fun vm(): ViagensViewModel {
        val vm = ViagensViewModel(repo, relogio)
        scheduler.advanceUntilIdle()
        return vm
    }

    private fun dia(n: Int) = LocalDate.of(2026, 7, n)

    @Test fun separaAgoraProximasEAnteriores() {
        val agora = viagemDeTeste(titulo = "A", ida = dia(1), volta = dia(10))
        val proxima = viagemDeTeste(titulo = "B", ida = dia(20), volta = dia(22))
        val anterior = viagemDeTeste(titulo = "C", ida = dia(1), volta = dia(2))
        repo.viagens.value = listOf(agora, proxima, anterior)
        val estado = vm().estado.value
        assertEquals(agora.id, estado.agora?.id)
        assertEquals(listOf(proxima.id), estado.proximas.map { it.id })
        assertEquals(listOf(anterior.id), estado.anteriores.map { it.id })
    }

    @Test fun viagemApagadaSomeDaLista() {
        // Sem outra viagem, a encerrada sozinha vira a do início (`cicloDoInicio`
        // cai no "senão a última encerrada"); com uma em andamento, ela fica em "Anteriores".
        val ativa = viagemDeTeste(titulo = "B", ida = dia(1), volta = dia(10))
        val viagem = viagemDeTeste(titulo = "A", ida = dia(1), volta = dia(2))
        repo.viagens.value = listOf(ativa, viagem)
        val vm = vm()
        assertEquals(ativa.id, vm.estado.value.agora?.id)
        assertEquals(listOf(viagem.id), vm.estado.value.anteriores.map { it.id })
        repo.viagens.value = listOf(ativa)
        scheduler.advanceUntilIdle()
        assertEquals(ativa.id, vm.estado.value.agora?.id)
        assertEquals(0, vm.estado.value.anteriores.size)
    }

    @Test fun carregarMaisViagensEncaminhaUmaVezPorChamada() {
        val vm = vm()
        vm.carregarMaisViagens()
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.chamadasCarregarMais)
    }

    @Test fun erroNaLeituraInicialMostraODialogo() {
        repo.erroNaProximaAtualizacao = APIError.ServerError("Servidor fora", "req-1", 500)
        val vm = vm()
        assertEquals("Servidor fora", vm.estado.value.erro?.mensagem)
        assertEquals("req-1", vm.estado.value.erro?.requestId)
    }

    @Test fun leituraInicialComSucessoNaoMostraErro() {
        val vm = vm()
        assertNull(vm.estado.value.erro)
    }

    @Test fun abrirViagemNaoTrocaADoInicio() {
        val agora = viagemDeTeste(titulo = "A", ida = dia(1), volta = dia(10))
        val outra = viagemDeTeste(titulo = "B", ida = dia(1), volta = dia(2))
        repo.viagens.value = listOf(agora, outra)
        val vm = vm()
        vm.abrirViagem(outra.id)
        scheduler.advanceUntilIdle()
        assertEquals(listOf(outra.id), repo.viagensAbertas)
        assertEquals(agora.id, vm.estado.value.agora?.id)
    }
}
