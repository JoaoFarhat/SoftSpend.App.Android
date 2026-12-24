package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1 de docs/tratamento-erros-rede.md: sorteio injetado no backoff da fila; P4: a parada por erro de conteúdo. */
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

    // region P4: erro de conteúdo

    /** Caso 15: as falhas 1 e 2 por conteúdo têm backoff; a 3ª para sem prazo e com a frase. */
    @Test fun terceiraFalhaDeConteudoPara() {
        val primeira = EstadoSync.falha(EstadoSync.sucesso(), "Dados inválidos", agora, semSorteio, erroDeConteudo = true)
        assertEquals(SyncStatus.FAILED, primeira.syncStatus)
        assertEquals("Dados inválidos", primeira.syncError)
        assertEquals(1, primeira.tentativas)
        assertEquals(agora.plusSeconds(120), primeira.proximaTentativaEm)
        assertFalse(primeira.parou)

        val segunda = EstadoSync.falha(primeira, "Dados inválidos", agora, semSorteio, erroDeConteudo = true)
        assertEquals(2, segunda.tentativas)
        assertEquals(agora.plusSeconds(240), segunda.proximaTentativaEm)
        assertFalse(segunda.parou)

        val terceira = EstadoSync.falha(segunda, "Dados inválidos", agora, semSorteio, erroDeConteudo = true)
        assertEquals(SyncStatus.FAILED, terceira.syncStatus)
        assertEquals(SyncEngine.ERRO_PAROU_DE_ENVIAR, terceira.syncError)
        assertEquals(3, terceira.tentativas)
        assertNull(terceira.proximaTentativaEm)
        assertTrue(terceira.parou)
    }

    /** Sem o sinal de conteúdo (rede, 5xx...), nem a 10ª falha para. */
    @Test fun falhaComumNuncaPara() {
        var estado = EstadoSync.sucesso()
        repeat(10) { estado = EstadoSync.falha(estado, "x", agora, semSorteio) }
        assertEquals(10, estado.tentativas)
        assertEquals("x", estado.syncError)
        assertEquals(agora.plusSeconds(3600), estado.proximaTentativaEm)
        assertFalse(estado.parou)
    }

    /** Gasto com 3 ou mais falhas antes da versão (comuns): o próximo erro de conteúdo para na hora (aceito em §6). */
    @Test fun gastoComFalhasAntigasParaNoPrimeiroErroDeConteudo() {
        val antigo = EstadoSync(SyncStatus.FAILED.valor, "x", 5, agora.plusSeconds(3600))
        val depois = EstadoSync.falha(antigo, "Dados inválidos", agora, semSorteio, erroDeConteudo = true)
        assertTrue(depois.parou)
        assertEquals(6, depois.tentativas)
    }

    /** Caso 21: falha, falha, sucesso, falha, falha (todas de conteúdo) não para: o sucesso zera. */
    @Test fun sucessoNoMeioZeraAContagem() {
        var estado = EstadoSync.sucesso()
        repeat(2) { estado = EstadoSync.falha(estado, "x", agora, semSorteio, erroDeConteudo = true) }
        estado = EstadoSync.sucesso()
        repeat(2) { estado = EstadoSync.falha(estado, "x", agora, semSorteio, erroDeConteudo = true) }
        assertEquals(2, estado.tentativas)
        assertFalse(estado.parou)
    }

    /** `parou` exige `failed` com o marcador; "Tentar de novo" deixa `pending`, sem erro, tentativa nem prazo. */
    @Test fun parouEhOMarcadorComFailed() {
        assertFalse(EstadoSync(SyncStatus.PENDING.valor, SyncEngine.ERRO_PAROU_DE_ENVIAR, 3, null).parou)
        assertFalse(EstadoSync(SyncStatus.FAILED.valor, "outro", 3, null).parou)
        val deNovo = EstadoSync.tentarDeNovo()
        assertEquals(SyncStatus.PENDING, deNovo.syncStatus)
        assertNull(deNovo.syncError)
        assertEquals(0, deNovo.tentativas)
        assertNull(deNovo.proximaTentativaEm)
        assertFalse(deNovo.parou)
    }

    // endregion
}
