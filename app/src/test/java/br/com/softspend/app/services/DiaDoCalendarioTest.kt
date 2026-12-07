package br.com.softspend.app.services

import br.com.softspend.app.models.DiaSoftexResponse
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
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
    }

    @Test fun respostaSemDataLocalUsaAData() {
        val data = Instant.parse("2026-07-21T12:00:00Z")
        val semDataLocal = DiaSoftexResponse(id = 1, data = data, saldo = BigDecimal.TEN)
        assertEquals(data, semDataLocal.dataNoAparelho(ZoneOffset.UTC))
        val comDataLocal = semDataLocal.copy(dataLocal = "2026-07-22")
        assertEquals(Instant.parse("2026-07-22T03:00:00Z"), comDataLocal.dataNoAparelho(saoPaulo))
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
