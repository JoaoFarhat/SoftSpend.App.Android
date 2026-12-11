package br.com.softspend.app.models

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * O dia que vai e volta do servidor (docs/fuso-horario.md §3): o app guarda a
 * data de calendário e manda `data_local` = a data e `data` = `…T00:00:00Z`,
 * com o celular em qualquer fuso.
 */
class DiaSoftexDTOTest {
    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val fusos = listOf("America/Sao_Paulo", "Europe/Paris", "Pacific/Auckland", "Pacific/Honolulu")
    private val vinteEUm = LocalDate.of(2026, 7, 21)

    @After fun restaurarFuso() = TimeZone.setDefault(fusoOriginal)

    private fun emCadaFuso(bloco: (String) -> Unit) {
        for (fuso in fusos) {
            TimeZone.setDefault(TimeZone.getTimeZone(fuso))
            bloco(fuso)
        }
    }

    private fun resposta(data: String, dataLocal: String? = null) =
        DiaSoftexResponse(id = 1, data = Instant.parse(data), dataLocal = dataLocal, saldo = BigDecimal.TEN)

    /** Viagem criada no iPhone em Paris: `data` é a meia-noite de Paris, `data_local` o dia 21. */
    @Test fun comDataLocalGuardaAData() = emCadaFuso { fuso ->
        assertEquals(fuso, vinteEUm, resposta("2026-07-20T22:00:00Z", "2026-07-21").dataDoDia())
    }

    /** Servidor antigo, sem `data_local`: a heurística tira a data do instante. */
    @Test fun semDataLocalUsaAHeuristica() = emCadaFuso { fuso ->
        assertEquals(fuso, vinteEUm, resposta("2026-07-20T22:00:00Z").dataDoDia())
        assertEquals(fuso, vinteEUm, resposta("2026-07-21T03:00:00Z").dataDoDia())
        assertEquals(fuso, vinteEUm, resposta("2026-07-21T00:00:00Z").dataDoDia())
    }

    /** `data_local` ilegível cai na heurística, sem derrubar a leitura. */
    @Test fun dataLocalIlegivelUsaAHeuristica() {
        assertEquals(vinteEUm, resposta("2026-07-21T03:00:00Z", "2026-13-40").dataDoDia())
    }

    /** O pedido do lote: `data_local` = a data e `data` = a meia-noite UTC, em qualquer fuso. */
    @Test fun loteMandaADataEAMeiaNoiteUtc() = emCadaFuso { fuso ->
        val pedido = DiaLoteRequest.de("d1", vinteEUm)
        assertEquals(fuso, "2026-07-21", pedido.dataLocal)
        assertEquals(fuso, Instant.parse("2026-07-21T00:00:00Z"), pedido.data)
    }
}
