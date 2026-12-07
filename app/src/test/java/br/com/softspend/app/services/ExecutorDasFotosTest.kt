package br.com.softspend.app.services

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sair da câmera com uma foto em voo (revisão 1 da 5b): o `soltar()` encerra
 * o executor e o callback do CameraX chega depois. Ele não pode virar
 * `RejectedExecutionException`, e o `ImageProxy` tem de fechar (o callback roda).
 */
class ExecutorDasFotosTest {

    @Test fun ativoRodaNaThreadPropria() {
        val executor = ExecutorDasFotos()
        val pronta = CountDownLatch(1)
        var thread: Thread? = null
        executor.execute {
            thread = Thread.currentThread()
            pronta.countDown()
        }
        assertTrue(pronta.await(5, TimeUnit.SECONDS))
        assertNotSame(Thread.currentThread(), thread)
        executor.encerrar()
    }

    @Test fun depoisDeEncerrarRodaNaHoraSemRecusar() {
        val executor = ExecutorDasFotos()
        executor.encerrar()
        var thread: Thread? = null
        executor.execute { thread = Thread.currentThread() }
        assertSame(Thread.currentThread(), thread)
    }

    @Test fun filaQueRecusaRodaNaHora() {
        // O `shutdown` chegou entre a leitura da fila e o `execute`.
        val recusa = object : java.util.concurrent.AbstractExecutorService() {
            override fun execute(command: Runnable) {
                throw RejectedExecutionException("encerrado")
            }
            override fun shutdown() = Unit
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = true
            override fun isTerminated() = true
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val executor = ExecutorDasFotos(criar = { recusa })
        var rodou = 0
        executor.execute { rodou++ }
        assertEquals(1, rodou)
    }

    @Test fun encerrarNoMeioDeMuitasTarefasNaoPerdeNenhuma() {
        val executor = ExecutorDasFotos()
        val disparos: ExecutorService = Executors.newFixedThreadPool(4)
        val total = 400
        val rodadas = AtomicInteger()
        val todas = CountDownLatch(total)
        val erros = AtomicInteger()
        repeat(total) { i ->
            disparos.execute {
                try {
                    if (i == total / 2) executor.encerrar()
                    executor.execute {
                        rodadas.incrementAndGet()
                        todas.countDown()
                    }
                } catch (e: Exception) {
                    erros.incrementAndGet()
                    todas.countDown()
                }
            }
        }
        assertTrue(todas.await(10, TimeUnit.SECONDS))
        disparos.shutdown()
        assertEquals(0, erros.get())
        assertEquals(total, rodadas.get())
    }

    @Test fun dispararQueLancaViraFalha() {
        var falha: Exception? = null
        dispararFoto(falhou = { falha = it }) { throw RejectedExecutionException("encerrado") }
        assertTrue(falha is RejectedExecutionException)
    }

    @Test fun dispararQueDaCertoNaoChamaAFalha() {
        var falhou = false
        var tirou = false
        dispararFoto(falhou = { falhou = true }) { tirou = true }
        assertTrue(tirou)
        assertEquals(false, falhou)
    }
}
