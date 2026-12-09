package br.com.softspend.app.services

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `DiaDoCalendario` e `LimiteTexto` (os ajudantes do corpo dos pedidos do sync). */
class DiaDoCalendarioTest {
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val paris = ZoneId.of("Europe/Paris")

    @Test fun textoEhADataDeCalendarioNoFuso() {
        val instante = Instant.parse("2026-07-21T01:30:00Z")
        assertEquals("2026-07-20", DiaDoCalendario.texto(instante, saoPaulo))
        assertEquals("2026-07-21", DiaDoCalendario.texto(instante, paris))
    }

    @Test fun inicioDoDiaVoltaParaAMeiaNoiteDoFuso() {
        assertEquals(Instant.parse("2026-07-21T03:00:00Z"), DiaDoCalendario.inicioDoDia("2026-07-21", saoPaulo))
        assertEquals(Instant.parse("2026-07-20T22:00:00Z"), DiaDoCalendario.inicioDoDia("2026-07-21", paris))
    }

    @Test fun textoForaDoFormatoNaoDerrubaALeitura() {
        assertNull(DiaDoCalendario.inicioDoDia("2026-13-01", saoPaulo))
        assertNull(DiaDoCalendario.inicioDoDia("2026-02-30", saoPaulo))
        assertNull(DiaDoCalendario.inicioDoDia("21/07/2026", saoPaulo))
        assertNull(DiaDoCalendario.inicioDoDia("2026-7-1", saoPaulo))
        assertNull(DiaDoCalendario.inicioDoDia("2026-13-40"))
    }

    /**
     * Sem fuso explícito, `texto` e `inicioDoDia` usam o [FusoDoDia] (UTC) e
     * dão o mesmo resultado com o celular em qualquer fuso (docs/fuso-horario.md §4.2).
     */
    @Test fun padraoEhOFusoDoDiaEmQualquerFusoDoCelular() {
        val original = TimeZone.getDefault()
        try {
            for (fuso in listOf("America/Sao_Paulo", "Europe/Paris", "Pacific/Auckland", "Pacific/Honolulu")) {
                TimeZone.setDefault(TimeZone.getTimeZone(fuso))
                assertEquals(fuso, "2026-07-21", DiaDoCalendario.texto(Instant.parse("2026-07-21T00:00:00Z")))
                assertEquals(fuso, Instant.parse("2026-07-21T00:00:00Z"), DiaDoCalendario.inicioDoDia("2026-07-21"))
                assertNull(fuso, DiaDoCalendario.inicioDoDia("2026-13-40"))
            }
        } finally {
            TimeZone.setDefault(original)
        }
        assertEquals(ZoneOffset.UTC, FusoDoDia)
    }

    @Test fun tituloCortadoEm100PontosUnicodeSoComAsPontasAparadas() {
        assertEquals("Almoço", LimiteTexto.titulo("  Almoço \n"))
        val longo = "a".repeat(150)
        assertEquals(100, LimiteTexto.titulo(longo).length)
        // Emoji fora do BMP vale 1 ponto Unicode (2 chars em UTF-16): não é cortado ao meio.
        val comEmoji = "😀".repeat(101)
        assertEquals(100, LimiteTexto.titulo(comEmoji).codePointCount(0, LimiteTexto.titulo(comEmoji).length))
        // O espaço digitado entre palavras não é mexido.
        assertEquals("a  b", LimiteTexto.cortarTitulo("a  b"))
    }
}
