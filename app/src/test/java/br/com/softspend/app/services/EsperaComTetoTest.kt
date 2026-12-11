package br.com.softspend.app.services

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EsperaComTetoTest {

    @Test fun operacaoDentroDoTetoDevolveQuandoElaTermina() = runTest {
        val inicio = testScheduler.currentTime

        EsperaComTeto.esperar(5.seconds) {
            backgroundScope.launch { delay(1.seconds) }
        }

        assertEquals(1_000L, testScheduler.currentTime - inicio)
    }

    @Test fun operacaoAlemDoTetoDevolveNoTetoESegueAtivaAteTerminar() = runTest {
        var terminou = false
        var operacao: Job? = null
        val inicio = testScheduler.currentTime

        EsperaComTeto.esperar(5.seconds) {
            backgroundScope.launch {
                delay(30.seconds)
                terminou = true
            }.also { operacao = it }
        }

        assertEquals(5_000L, testScheduler.currentTime - inicio)
        val job = operacao!!
        assertTrue(job.isActive)
        assertFalse(terminou)

        advanceTimeBy(25.seconds)
        runCurrent()

        assertEquals(30_000L, testScheduler.currentTime - inicio)
        assertTrue(terminou)
        assertTrue(job.isCompleted)
    }

    @Test fun cancelarAEsperaNaoCancelaAOperacao() = runTest {
        var terminou = false
        var operacao: Job? = null
        val esperando = launch {
            EsperaComTeto.esperar(30.seconds) {
                backgroundScope.launch {
                    delay(30.seconds)
                    terminou = true
                }.also { operacao = it }
            }
        }
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()

        esperando.cancelAndJoin()

        val job = operacao!!
        assertTrue(job.isActive)
        assertFalse(terminou)

        advanceTimeBy(29.seconds)
        runCurrent()

        assertTrue(terminou)
        assertTrue(job.isCompleted)
    }

    @Test fun operacaoQueFalhaNaoDerrubaAEspera() = runTest {
        val escopoDaOperacao = CoroutineScope(
            backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]),
        )
        var falhou = false
        var operacao: Job? = null
        val inicio = testScheduler.currentTime

        EsperaComTeto.esperar(5.seconds) {
            escopoDaOperacao.async {
                delay(1.seconds)
                falhou = true
                throw IllegalStateException("falha simulada")
            }.also { operacao = it }
        }

        assertEquals(1_000L, testScheduler.currentTime - inicio)
        assertTrue(falhou)
        assertTrue(operacao!!.isCompleted)
    }
}
