package br.com.softspend.app.services

import br.com.softspend.app.models.Dia
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `EncurtarViagemTests` do iOS: a contagem do "Encurtar a viagem?" é o que o
 * `editarViagem` apagaria — gastos dos dias fora das novas datas. Os dois
 * casos de "já apagado" (`gastoJaApagadoNaoConta`, `diaJaApagadoNaoContaGastosDele`)
 * passam pelo repositório real, que é quem tira o apagado do domínio: estão no
 * `NovaViagemNoRepositorioTest`.
 */
class EncurtarViagemTest {

    private fun data(dia: Int): LocalDate = LocalDate.of(2026, 9, dia)

    private fun dia(d: Int, gastos: Int = 0): Dia {
        val id = UUID.randomUUID()
        return Dia(
            id = id, backendId = null, data = data(d), saldo = BigDecimal("100"),
            gastos = List(gastos) { gastoDeTeste(titulo = "Gasto", valor = BigDecimal("10"), diaId = id) },
        )
    }

    @Test fun semGastosNaoConta() {
        assertEquals(0, EncurtarViagem.gastosForaDoPeriodo(listOf(dia(2), dia(6)), data(1), data(4)))
    }

    @Test fun gastoDentroDoPeriodoNaoConta() {
        assertEquals(0, EncurtarViagem.gastosForaDoPeriodo(listOf(dia(3, gastos = 2)), data(1), data(4)))
    }

    @Test fun gastoForaDoPeriodoConta() {
        assertEquals(2, EncurtarViagem.gastosForaDoPeriodo(listOf(dia(2, gastos = 1), dia(6, gastos = 2)), data(1), data(4)))
    }

    @Test fun diaDaVoltaEDiaDaIdaContamComoDentro() {
        assertEquals(0, EncurtarViagem.gastosForaDoPeriodo(listOf(dia(1, gastos = 1), dia(4, gastos = 1)), data(1), data(4)))
    }

    /** Volta antes da ida: o `editarViagem` fica com 1 dia (a ida), como o `max(..., 1)` do iOS. */
    @Test fun voltaAntesDaIdaFicaSoComAIda() {
        assertEquals(1, EncurtarViagem.gastosForaDoPeriodo(listOf(dia(1, gastos = 1), dia(2, gastos = 1)), data(1), data(1).minusDays(3)))
    }
}
