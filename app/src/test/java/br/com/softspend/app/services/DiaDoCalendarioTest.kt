package br.com.softspend.app.services

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `DiaDoCalendario` e `LimiteTexto` (os ajudantes do corpo dos pedidos do sync).
 *
 * Os vetores de "gasto às 23h30" são os mesmos do `DiaDoCalendarioTests` do
 * iOS (docs/fuso-horario.md §6): os dois apps põem o gasto no mesmo dia.
 */
class DiaDoCalendarioTest {
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val lisboa = ZoneId.of("Europe/Lisbon")
    private val toquio = ZoneId.of("Asia/Tokyo")
    private val vinteEUm = LocalDate.of(2026, 7, 21)

    // MARK: - Gasto às 23h30 (vetores comuns aos dois apps)

    /** 23:30 de 21/07 em São Paulo (UTC−3) é 02:30Z de 22/07: o gasto é do dia 21, não do 22 do UTC. */
    @Test fun gastoAs23h30EmSaoPauloCaiNoDia21() {
        val instante = Instant.parse("2026-07-22T02:30:00Z")
        assertEquals(vinteEUm, DiaDoCalendario.diaDoInstante(instante, saoPaulo))
        assertEquals(LocalDate.of(2026, 7, 22), DiaDoCalendario.diaDoInstante(instante, ZoneOffset.UTC))
    }

    /** 23:30 de 21/07 em Lisboa (UTC+1 no verão) é 22:30Z de 21/07: dia 21. */
    @Test fun gastoAs23h30EmLisboaCaiNoDia21() {
        assertEquals(vinteEUm, DiaDoCalendario.diaDoInstante(Instant.parse("2026-07-21T22:30:00Z"), lisboa))
    }

    /** 23:30 de 21/07 em Tóquio (UTC+9) é 14:30Z de 21/07: dia 21. */
    @Test fun gastoAs23h30EmToquioCaiNoDia21() {
        assertEquals(vinteEUm, DiaDoCalendario.diaDoInstante(Instant.parse("2026-07-21T14:30:00Z"), toquio))
    }

    /** O mesmo instante cai em dias diferentes conforme o fuso de quem lança: por isso o fuso é sempre explícito. */
    @Test fun mesmoInstanteEmFusosDiferentes() {
        val instante = Instant.parse("2026-07-21T22:30:00Z")
        assertEquals(LocalDate.of(2026, 7, 21), DiaDoCalendario.diaDoInstante(instante, saoPaulo))
        assertEquals(LocalDate.of(2026, 7, 21), DiaDoCalendario.diaDoInstante(instante, lisboa))
        assertEquals(LocalDate.of(2026, 7, 22), DiaDoCalendario.diaDoInstante(instante, toquio))
    }

    // MARK: - Texto "yyyy-MM-dd" (Room e data_local)

    @Test fun textoEhADataSemFuso() {
        assertEquals("2026-07-21", DiaDoCalendario.texto(vinteEUm))
        assertEquals("0999-01-02", DiaDoCalendario.texto(LocalDate.of(999, 1, 2)))
    }

    @Test fun dataLeOTextoDeVolta() {
        assertEquals(vinteEUm, DiaDoCalendario.data("2026-07-21"))
        assertEquals(vinteEUm, DiaDoCalendario.data(DiaDoCalendario.texto(vinteEUm)))
    }

    @Test fun textoForaDoFormatoNaoDerrubaALeitura() {
        assertNull(DiaDoCalendario.data(""))
        assertNull(DiaDoCalendario.data("hoje"))
        assertNull(DiaDoCalendario.data("+026-07-21"))
        assertNull(DiaDoCalendario.data("2026-02-29"))
        assertNull(DiaDoCalendario.data(" 2026-07-21"))
        assertNull(DiaDoCalendario.data("2026-13-01"))
        assertNull(DiaDoCalendario.data("2026-02-30"))
        assertNull(DiaDoCalendario.data("21/07/2026"))
        assertNull(DiaDoCalendario.data("2026-7-1"))
        assertNull(DiaDoCalendario.data("2026-13-40"))
        assertNull(DiaDoCalendario.data("2026-07-21T00:00:00Z"))
    }

    /** Tailandês e árabe com algarismos próprios não mudam o `"yyyy-MM-dd"` ASCII do fio e do Room. */
    @Test fun textoEDataNaoDependemDosAlgarismosDoLocale() {
        val original = Locale.getDefault()
        try {
            for (tag in listOf("th-TH-u-nu-thai", "ar-SA-u-nu-arab")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, "2026-07-21", DiaDoCalendario.texto(vinteEUm))
                assertEquals(tag, vinteEUm, DiaDoCalendario.data("2026-07-21"))
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    /** O texto e o `data` do fio não dependem do fuso do celular (docs/fuso-horario.md §3). */
    @Test fun textoEInstanteNoFioIguaisEmQualquerFusoDoCelular() {
        val original = TimeZone.getDefault()
        try {
            for (fuso in listOf("America/Sao_Paulo", "Europe/Paris", "Pacific/Auckland", "Pacific/Honolulu", "Asia/Tokyo")) {
                TimeZone.setDefault(TimeZone.getTimeZone(fuso))
                assertEquals(fuso, "2026-07-21", DiaDoCalendario.texto(vinteEUm))
                assertEquals(fuso, vinteEUm, DiaDoCalendario.data("2026-07-21"))
                assertEquals(fuso, Instant.parse("2026-07-21T00:00:00Z"), DiaDoCalendario.instanteNoFio(vinteEUm))
            }
        } finally {
            TimeZone.setDefault(original)
        }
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
