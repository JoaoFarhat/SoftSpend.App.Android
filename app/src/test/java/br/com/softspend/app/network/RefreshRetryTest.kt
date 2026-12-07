package br.com.softspend.app.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Casos de `SoftSpendTests/RefreshRetryTests.swift` e do `decidirApos401`. */
class RefreshRetryTest {
    private fun erroServidor(status: Int) = APIError.ServerError("x", "-", status)

    @Test fun esperasPadraoSao1sE3s() {
        assertEquals(listOf(1.seconds, 3.seconds), esperasRefreshTransitorio)
    }

    @Test fun classificaErrosTransitorios() {
        assertTrue(ehFalhaTransitoriaDeRefresh(InterruptedIOException("timeout")))
        assertTrue(ehFalhaTransitoriaDeRefresh(UnknownHostException("sem rede")))
        assertTrue(ehFalhaTransitoriaDeRefresh(erroServidor(500)))
        assertTrue(ehFalhaTransitoriaDeRefresh(erroServidor(503)))
        assertFalse(ehFalhaTransitoriaDeRefresh(erroServidor(401)))
        assertFalse(ehFalhaTransitoriaDeRefresh(erroServidor(403)))
        assertFalse(ehFalhaTransitoriaDeRefresh(erroServidor(422)))
        assertFalse(ehFalhaTransitoriaDeRefresh(erroServidor(429)))
        assertFalse(ehFalhaTransitoriaDeRefresh(APIError.Authentication()))
        assertFalse(ehFalhaTransitoriaDeRefresh(SerializationException("corpo estranho")))
        assertFalse(ehFalhaTransitoriaDeRefresh(CancellationException("cancelou")))
    }

    @Test fun so429CancelamentoEContaTrocadaNaoDeslogam() {
        assertFalse(deveDeslogarAposFalhaDeRefresh(erroServidor(429)))
        assertFalse(deveDeslogarAposFalhaDeRefresh(APIError.ServerError("daily_ai_limit", "-", 429)))
        assertFalse(deveDeslogarAposFalhaDeRefresh(CancellationException("cancelou")))
        assertFalse(deveDeslogarAposFalhaDeRefresh(APIError.SessaoTrocada()))
        assertFalse(deveDeslogarAposFalhaDeRefresh(APIError.LoginIlegivel()))

        assertTrue(deveDeslogarAposFalhaDeRefresh(erroServidor(401)))
        assertTrue(deveDeslogarAposFalhaDeRefresh(erroServidor(403)))
        assertTrue(deveDeslogarAposFalhaDeRefresh(erroServidor(500)))
        assertTrue(deveDeslogarAposFalhaDeRefresh(IOException("sem rede")))
        assertTrue(deveDeslogarAposFalhaDeRefresh(APIError.Authentication()))
    }

    @Test fun so401ComLogout401Renova() {
        assertTrue(deveRenovarToken(401, logout401 = true))
        assertFalse(deveRenovarToken(401, logout401 = false))
        assertFalse(deveRenovarToken(403, logout401 = true))
    }

    private class Registro {
        var chamadas = 0
        val esperas = mutableListOf<Duration>()
    }

    private fun <T> repetir(r: Registro, operacao: suspend () -> T): T = runBlocking {
        repetindoSeTransitorio(listOf(1.seconds, 3.seconds), dormir = { r.esperas.add(it) }) {
            r.chamadas++
            operacao()
        }
    }

    @Test fun repeteEmFalhaDeRede() {
        val r = Registro()
        val valor = repetir(r) { if (r.chamadas < 3) throw IOException("sem rede") else 42 }
        assertEquals(42, valor)
        assertEquals(3, r.chamadas)
        assertEquals(listOf(1.seconds, 3.seconds), r.esperas)
    }

    @Test fun repeteEm500() {
        val r = Registro()
        val valor = repetir(r) { if (r.chamadas == 1) throw erroServidor(500) else "ok" }
        assertEquals("ok", valor)
        assertEquals(2, r.chamadas)
        assertEquals(listOf(1.seconds), r.esperas)
    }

    @Test fun naoRepeteEm401Ou403() {
        for (status in listOf(401, 403)) {
            val r = Registro()
            val e = esperarErro<APIError.ServerError> { repetir(r) { throw erroServidor(status) } }
            assertEquals(status, e.statusCode)
            assertEquals(1, r.chamadas)
            assertTrue(r.esperas.isEmpty())
        }
    }

    @Test fun desisteApos3Tentativas() {
        val r = Registro()
        val e = esperarErro<APIError.ServerError> { repetir(r) { throw erroServidor(503) } }
        assertEquals(503, e.statusCode)
        assertEquals(3, r.chamadas)
        assertEquals(listOf(1.seconds, 3.seconds), r.esperas)
    }

    @Test fun sucessoDePrimeiraNaoEspera() {
        val r = Registro()
        assertEquals(1, repetir(r) { 1 })
        assertEquals(1, r.chamadas)
        assertTrue(r.esperas.isEmpty())
    }

    @Test fun subDoJWTLeOPayloadSemConferirAssinatura() {
        assertEquals("conta-a", subDoJWT(jwt("conta-a", "1")))
        assertEquals(null, subDoJWT("sem-pontos"))
        assertEquals(null, subDoJWT("a.b"))
        assertEquals(null, subDoJWT("a.!!!.c"))
        assertEquals(null, subDoJWT(jwt("", "1")))
    }

    @Test fun decidirApos401ComparaOTokenEnviadoComODoCofre() {
        val a1 = jwt("conta-a", "1")
        val a2 = jwt("conta-a", "2")
        val b1 = jwt("conta-b", "1")
        assertEquals(DecisaoApos401.Renovar, decidirApos401(a1, a1))
        assertEquals(DecisaoApos401.Renovar, decidirApos401(null, null))
        assertEquals(DecisaoApos401.ReenviarCom(a2), decidirApos401(a1, a2))
        assertEquals(DecisaoApos401.SessaoTrocada, decidirApos401(a1, b1))
        assertEquals(DecisaoApos401.SessaoTrocada, decidirApos401(a1, null))
        assertEquals(DecisaoApos401.SessaoTrocada, decidirApos401(null, a1))
        assertEquals(DecisaoApos401.SessaoTrocada, decidirApos401("opaco-1", "opaco-2"))
    }

    @Test fun tokenDoCabecalhoTiraOBearer() {
        assertEquals("abc", tokenDoCabecalho("Bearer abc"))
        assertEquals(null, tokenDoCabecalho("Basic abc"))
        assertEquals(null, tokenDoCabecalho(null))
    }
}
