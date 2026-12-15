package br.com.softspend.app.services

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** P1 de docs/tratamento-erros-rede.md: sorteio injetado no backoff da fila. */
class EstadoDeSyncTest {

    private val agora: Instant = Instant.parse("2026-09-01T15:00:00Z")
    private val sorteioMaximo: () -> Double = { 0.2 }

    @Test fun sorteioZeroMantemABase() {
        assertEquals(Duration.ofSeconds(120), esperaDaFalha(1, semSorteio))
        assertEquals(Duration.ofSeconds(3600), esperaDaFalha(6, semSorteio))
    }

    @Test fun sorteioMaximoAcrescentaVintePorCentoAntesDoTeto() {
        assertEquals(Duration.ofSeconds(144), esperaDaFalha(1, sorteioMaximo))
        assertEquals(Duration.ofSeconds(2304), esperaDaFalha(5, sorteioMaximo))
        assertEquals(Duration.ofSeconds(3600), esperaDaFalha(6, sorteioMaximo))
    }

    private fun esperaDaFalha(numero: Int, sorteio: () -> Double): Duration {
        var estado = EstadoSync.sucesso()
        repeat(numero) {
            estado = EstadoSync.falha(estado, "x", agora, sorteio)
        }
        return Duration.between(agora, checkNotNull(estado.proximaTentativaEm))
    }
}
