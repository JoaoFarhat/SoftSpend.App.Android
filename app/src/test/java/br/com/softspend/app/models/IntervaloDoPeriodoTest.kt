package br.com.softspend.app.models

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntervaloDoPeriodoTest {
    private val fuso = ZoneId.of("America/Sao_Paulo")
    private val criadoEm2027 = Instant.parse("2027-06-15T12:00:00Z")

    @Test fun viagemDeJaneiroCriadaEmDezembroCaiNoAnoSeguinte() {
        assertEquals(
            LocalDate.of(2027, 1, 10) to LocalDate.of(2027, 1, 20),
            intervaloDoPeriodo("10/01 - 20/01", Instant.parse("2026-12-15T12:00:00Z"), fuso),
        )
    }

    @Test fun viagemDeDezembroCriadaEmJaneiroCaiNoAnoAnterior() {
        assertEquals(
            LocalDate.of(2026, 12, 20) to LocalDate.of(2026, 12, 28),
            intervaloDoPeriodo("20/12 - 28/12", Instant.parse("2027-01-05T12:00:00Z"), fuso),
        )
    }

    @Test fun viagemDeJulhoCriadaEmJulhoFicaNoMesmoAno() {
        assertEquals(
            LocalDate.of(2026, 7, 20) to LocalDate.of(2026, 7, 25),
            intervaloDoPeriodo("20/07 - 25/07", Instant.parse("2026-07-10T12:00:00Z"), fuso),
        )
    }

    @Test fun vinteENoveDeFevereiroCaiNoAnoBissextoMaisPerto() {
        assertEquals(
            LocalDate.of(2028, 2, 29) to LocalDate.of(2028, 3, 2),
            intervaloDoPeriodo("29/02 - 02/03", Instant.parse("2027-12-10T12:00:00Z"), fuso),
        )
    }

    @Test fun anoDaEscolhaEOLidoNoFuso() {
        val criadoNaVirada = Instant.parse("2027-01-01T02:30:00Z")
        assertEquals(
            LocalDate.of(2026, 12, 20) to LocalDate.of(2026, 12, 28),
            intervaloDoPeriodo("20/12 - 28/12", criadoNaVirada, fuso),
        )
        assertNull(intervaloDoPeriodo("29/02 - 02/03", criadoNaVirada, fuso))
    }

    @Test fun empateDeDistanciaEscolheOAnoMaisNovo() {
        assertEquals(
            LocalDate.of(2028, 3, 1) to LocalDate.of(2028, 3, 5),
            intervaloDoPeriodo("01/03 - 05/03", Instant.parse("2027-08-31T12:00:00Z"), fuso),
        )
    }

    @Test fun diaEMesComUmDigitoSaoAceitos() {
        assertEquals(
            LocalDate.of(2027, 2, 1) to LocalDate.of(2027, 2, 5),
            intervaloDoPeriodo("1/2 - 5/2", criadoEm2027, fuso),
        )
    }

    @Test fun fimAntesDoInicioViraParaOAnoSeguinte() {
        assertEquals(
            LocalDate.of(2027, 12, 28) to LocalDate.of(2028, 1, 3),
            intervaloDoPeriodo("28/12 - 03/01", Instant.parse("2027-12-15T12:00:00Z"), fuso),
        )
    }

    @Test fun trintaEUmDeFevereiroDevolveNull() {
        assertNull(intervaloDoPeriodo("31/02 - 02/03", criadoEm2027, fuso))
    }

    @Test fun periodoPorExtensoSoEncolheOMesNoMesmoAno() {
        assertEquals(
            "20 de janeiro a 5 de janeiro",
            periodoPorExtenso(LocalDate.of(2026, 1, 20), LocalDate.of(2027, 1, 5)),
        )
    }
}
