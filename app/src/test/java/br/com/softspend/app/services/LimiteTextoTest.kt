package br.com.softspend.app.services

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Corte do título no limite do servidor (`max_length` 100), sem partir emoji ao meio. */
class LimiteTextoTest {

    @Test fun cemLetrasFicamIguais() {
        val cem = "a".repeat(100)
        assertEquals(cem, LimiteTexto.cortarTitulo(cem))
    }

    @Test fun centoEUmaLetrasViramCem() {
        assertEquals("a".repeat(100), LimiteTexto.cortarTitulo("a".repeat(101)))
    }

    @Test fun corteNaoParteEmojiAoMeio() {
        val letras = "a".repeat(99)
        val cortado = LimiteTexto.cortarTitulo(letras + "😀" + "b")

        assertEquals(letras + "😀", cortado)
        assertEquals(100, cortado.codePointCount(0, cortado.length))
    }

    @Test fun corteNaoParteBandeira() {
        val letras = "a".repeat(99)
        val cortado = LimiteTexto.cortarTitulo(letras + "🇧🇷")

        assertEquals(letras, cortado)
        assertTrue(cortado.codePointCount(0, cortado.length) <= LimiteTexto.TITULO_MAXIMO)
    }

    @Test fun corteVoltaParaOComecoDaSegundaBandeira() {
        val letras = "a".repeat(97)
        val cortado = LimiteTexto.cortarTitulo(letras + "🇧🇷🇺🇸")

        assertEquals(letras + "🇧🇷", cortado)
        assertTrue(cortado.codePointCount(0, cortado.length) <= LimiteTexto.TITULO_MAXIMO)
    }

    @Test fun corteNaoParteFamiliaComZwj() {
        val letras = "a".repeat(97)
        val cortado = LimiteTexto.cortarTitulo(letras + "👨\u200D👩\u200D👧")

        assertEquals(letras, cortado)
        assertTrue(cortado.codePointCount(0, cortado.length) <= LimiteTexto.TITULO_MAXIMO)
    }

    @Test fun corteNaoParteAcentoSeparado() {
        val letras = "a".repeat(99)
        val cortado = LimiteTexto.cortarTitulo(letras + "e\u0301")

        assertEquals(letras, cortado)
        assertTrue(cortado.codePointCount(0, cortado.length) <= LimiteTexto.TITULO_MAXIMO)
    }

    @Test fun noventaEOitoMaisJoinhaComPeleFicaIgual() {
        val titulo = "a".repeat(98) + "👍🏽"

        assertEquals(titulo, LimiteTexto.cortarTitulo(titulo))
    }

    @Test fun noventaENoveMaisJoinhaComPeleCortaAntesDoJoinha() {
        val letras = "a".repeat(99)
        val cortado = LimiteTexto.cortarTitulo(letras + "👍🏽")

        assertEquals(letras, cortado)
        assertTrue(cortado.codePointCount(0, cortado.length) <= LimiteTexto.TITULO_MAXIMO)
    }

    @Test fun tituloAntigoJaPartidoSaiIgual() {
        val partido = "a".repeat(99) + "🇧"

        assertEquals(partido, LimiteTexto.cortarTitulo(partido))
    }

    @Test fun recuoEmZeroCortaPorPontosComoAntes() {
        val cortado = LimiteTexto.cortarTitulo("e" + "\u0301".repeat(100))

        assertEquals("e" + "\u0301".repeat(99), cortado)
        assertEquals(LimiteTexto.TITULO_MAXIMO, cortado.codePointCount(0, cortado.length))
    }

    @Test fun tituloAparaEspacosDasPontas() {
        assertEquals("abc", LimiteTexto.titulo("  abc  "))
    }

    @Test fun tituloAparaAntesDeCortar() {
        val letras = "a".repeat(98)
        assertEquals(letras, LimiteTexto.titulo("     $letras     "))
    }

    @Test fun tetoDeValorEhOMaximoDoServidor() {
        assertEquals(BigDecimal("99999999.99"), LimiteValor.MAXIMO)
    }
}
