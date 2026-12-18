package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.viagemDeTeste
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.2 de `docs/telas-android.md`: a separação agora/próximas/anteriores e a
 * próxima página pedida uma vez só na última linha.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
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

    /** A primeira leitura das viagens quebra como o SQLite; na seguinte o repositório volta ao normal. */
    private class RepositorioComViagensQuebradas(
        private val base: Repositorio,
        private val viagem: Viagem,
        private val emitirAntesDeQuebrar: Boolean,
    ) : Repositorio by base {
        var chamadasObservarViagens = 0

        override fun observarViagens(): Flow<List<Viagem>> {
            chamadasObservarViagens++
            if (chamadasObservarViagens > 1) return base.observarViagens()
            return flow {
                if (emitirAntesDeQuebrar) emit(listOf(viagem))
                throw SQLiteException("página corrompida")
            }
        }
    }

    /** Roda o trecho e garante que nenhuma exceção escapou do `viewModelScope`. */
    private fun semExcecaoEscapada(acao: () -> Unit) {
        val escapadas = CopyOnWriteArrayList<Throwable>()
        val anterior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, erro -> escapadas += erro }
        try {
            acao()
            scheduler.advanceUntilIdle()
            assertTrue(
                "exceção escapou do viewModelScope: " + escapadas.joinToString { it::class.simpleName.orEmpty() },
                escapadas.isEmpty(),
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(anterior)
        }
    }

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

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(titulo = "A", ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComViagensQuebradas(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = ViagensViewModel(quebrado, relogio)
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertFalse(estado.carregando)
            assertTrue(estado.leituraFalhou)
            assertEquals(ERRO_LER_DADOS, estado.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", estado.erro?.mensagem)

            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.agora?.id)
            assertEquals(2, quebrado.chamadasObservarViagens)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(titulo = "A", ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComViagensQuebradas(repo, viagem, emitirAntesDeQuebrar = true)
            val vm = ViagensViewModel(quebrado, relogio)
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertFalse(estado.carregando)
            assertTrue(estado.leituraFalhou)
            assertEquals(ERRO_LER_DADOS, estado.erro)
            assertEquals(viagem.id, estado.agora?.id)

            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.agora?.id)
            assertEquals(2, quebrado.chamadasObservarViagens)
        }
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
