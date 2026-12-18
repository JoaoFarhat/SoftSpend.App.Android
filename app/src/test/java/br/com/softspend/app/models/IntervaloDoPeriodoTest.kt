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

    @Test fun vinteENoveDeFevereiroEmAnoSem29DevolveNull() {
        assertNull(intervaloDoPeriodo("29/02 - 02/03", criadoEm2027, fuso))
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
            intervaloDoPeriodo("28/12 - 03/01", criadoEm2027, fuso),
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
