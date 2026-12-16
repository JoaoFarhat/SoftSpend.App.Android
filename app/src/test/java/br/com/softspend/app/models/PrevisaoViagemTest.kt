package br.com.softspend.app.models

import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Regras 1 a 5 da previsão do fim da viagem (docs/telas-android.md §4.1). */
class PrevisaoViagemTest {

    private fun d(dia: Int): LocalDate = LocalDate.of(2026, 7, dia)
    private fun bd(valor: String) = BigDecimal(valor)

    /** Dias 1..[fim], completos; gastos omitidos entram como zero já na fábrica. */
    private fun dias(fim: Int, gastos: Map<Int, String> = emptyMap()): List<Pair<LocalDate, BigDecimal>> =
        (1..fim).map { d(it) to bd(gastos[it] ?: "0") }

    private fun assertValor(esperado: String, atual: BigDecimal?) {
        assertNotNull(atual)
        assertEquals(0, bd(esperado).compareTo(atual!!))
    }

    @Test fun primeiroDiaNaoTemPrevisao() {
        assertNull(previsaoDoFim(dias(4, mapOf(1 to "100")), total = bd("1000"), hoje = d(1)))
    }

    @Test fun segundoDiaComUmDiaFechado() {
        // Média 100; hoje e os dois dias que faltam entram pela média: previsão 400.
        assertValor("600", previsaoDoFim(dias(4, mapOf(1 to "100")), bd("1000"), d(2)))
    }

    @Test fun hojeSemGastoDaMesmaPrevisaoQueHojeAbaixoDaMedia() {
        val semGastoHoje = previsaoDoFim(dias(4, mapOf(1 to "100")), bd("1000"), d(2))
        val abaixoDaMedia = previsaoDoFim(dias(4, mapOf(1 to "100", 2 to "30")), bd("1000"), d(2))
        assertNotNull(semGastoHoje)
        assertNotNull(abaixoDaMedia)
        assertEquals(0, semGastoHoje!!.compareTo(abaixoDaMedia!!))
    }

    @Test fun hojeAcimaDaMediaEntraPeloValorReal() {
        // 100 fechados + 150 reais hoje + 100 + 100 pela média: previsão 450.
        assertValor("550", previsaoDoFim(dias(4, mapOf(1 to "100", 2 to "150")), bd("1000"), d(2)))
    }

    @Test fun gastoLancadoEmDiaFuturoContaQuandoPassaDaMedia() {
        // 100 fechados + 100 hoje + 100 amanhã + 180 reais no último dia: previsão 480.
        assertValor("520", previsaoDoFim(dias(4, mapOf(1 to "100", 4 to "180")), bd("1000"), d(2)))
    }

    @Test fun gastoLancadoEmDiaFuturoAbaixoDaMediaNaoDerrubaAPrevisao() {
        val semGastoFuturo = previsaoDoFim(dias(4, mapOf(1 to "100")), bd("1000"), d(2))
        val abaixoDaMedia = previsaoDoFim(dias(4, mapOf(1 to "100", 4 to "30")), bd("1000"), d(2))
        assertNotNull(semGastoFuturo)
        assertNotNull(abaixoDaMedia)
        assertEquals(0, semGastoFuturo!!.compareTo(abaixoDaMedia!!))
    }

    @Test fun diaFechadoSemGastoContaZeroNaMedia() {
        // O dia 2 está ausente de propósito: média (100 + 0) / 2 = 50; previsão 200.
        val esparsos = listOf(d(1) to bd("100"), d(3) to bd("0"), d(4) to bd("0"))
        assertValor("800", previsaoDoFim(esparsos, bd("1000"), d(3)))
    }

    @Test fun ultimoDiaTemPrevisao() {
        val gastos = mapOf(1 to "100", 2 to "100", 3 to "100")
        assertValor("600", previsaoDoFim(dias(4, gastos), bd("1000"), d(4)))
    }

    @Test fun totalZeroOuNegativoNaoTemPrevisao() {
        assertNull(previsaoDoFim(dias(4, mapOf(1 to "100")), bd("0"), d(2)))
        assertNull(previsaoDoFim(dias(4, mapOf(1 to "100")), bd("-1"), d(2)))
    }

    @Test fun viagemAntesDeComecarEEncerradaNaoTemPrevisao() {
        val dias = dias(4, mapOf(1 to "100"))
        assertNull(previsaoDoFim(dias, bd("1000"), d(1).minusDays(1)))
        assertNull(previsaoDoFim(dias, bd("1000"), d(5)))
        assertNull(previsaoDoFim(emptyList(), bd("1000"), d(2)))
    }

    @Test fun textosDeSobraFaltaEZero() {
        assertEquals(
            "No ritmo atual, você termina com R$ 210 sobrando.",
            frasePrevisao(bd("210")),
        )
        assertEquals(
            "No ritmo atual, você passa R$ 90 do total.",
            frasePrevisao(bd("-90")),
        )
        assertEquals(
            "No ritmo atual, você gasta o total certinho.",
            frasePrevisao(bd("0")),
        )
        assertEquals(
            "No ritmo atual, você gasta o total certinho.",
            frasePrevisao(bd("0.49")),
        )
    }

    @Test fun arredondamentoDe49CentavosViraCertinho() {
        // Média (300 + 366,34) / 2 e um dia pela média: previsão 999,51, saldo 0,49 → 0.
        val gastos = mapOf(1 to "300", 2 to "366.34")
        val saldo = previsaoDoFim(dias(3, gastos), bd("1000"), d(3))
        assertValor("0", saldo)
        assertEquals("No ritmo atual, você gasta o total certinho.", frasePrevisao(saldo!!))
    }

    @Test fun resumoCalculaOSaldoPrevistoDurante() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(4), total = bd("1000"))
        val primeiro = viagem.dias.first()
        val comGasto = viagem.copy(
            dias = viagem.dias.map {
                if (it.id == primeiro.id) it.copy(gastos = listOf(gastoDeTeste(valor = bd("100"), diaId = it.id))) else it
            },
        )
        assertValor("600", ResumoViagem(comGasto, d(2)).saldoPrevisto)
    }

    @Test fun resumoAntesEEncerradaNaoTemSaldoPrevisto() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(4), total = bd("1000"))
        assertNull(ResumoViagem(viagem, d(1).minusDays(1)).saldoPrevisto)
        assertNull(ResumoViagem(viagem, d(5)).saldoPrevisto)
    }
}
