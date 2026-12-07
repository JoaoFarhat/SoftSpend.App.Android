package br.com.softspend.app.services

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Base da divisão da viagem com amigos (`AcertoViagemTests.swift` do iOS,
 * `services/AcertoViagem.kt`): a partilha em centavos (`dividirIgual`), o que
 * cada um tem a pagar ou a receber (`saldos`) e as transferências que zeram a
 * conta (`acerto`).
 *
 * Dinheiro se compara por `compareTo` ([assertValor]): o `equals` do
 * [BigDecimal] olha a escala (`5` ≠ `5.00`) e reprovaria casos que no iOS dão
 * `["A": 5, "B": 5]`.
 */
class AcertoViagemTest {

    private fun dec(s: String) = BigDecimal(s)

    private fun soma(partes: Map<String, BigDecimal>): BigDecimal =
        partes.values.fold(BigDecimal.ZERO) { acc, p -> acc.add(p) }

    /** Mapa de dinheiro igual pelo valor, não pela escala (o `==` do iOS). */
    private fun assertDinheiroMap(esperado: Map<String, String>, atual: Map<String, BigDecimal>) {
        assertEquals("mapas diferentes: $atual", esperado.size, atual.size)
        for ((id, valor) in esperado) assertValor(valor, atual[id])
    }

    private data class TransEsperada(val de: String, val para: String, val valor: String)

    private fun t(de: String, para: String, valor: String) = TransEsperada(de, para, valor)

    private fun assertTransferencias(
        esperado: List<TransEsperada>,
        atual: List<AcertoViagem.Transferencia>,
    ) {
        assertEquals("transferências diferentes: $atual", esperado.size, atual.size)
        for ((e, a) in esperado.zip(atual)) {
            assertEquals(e.de, a.de)
            assertEquals(e.para, a.para)
            assertValor(e.valor, a.valor)
        }
    }

    // MARK: dividirIgual

    /** 100,00 em 3 partes não fecha em centavos: o 1 centavo de resto vai para o primeiro da ordem recebida — 33,34 / 33,33 / 33,33. */
    @Test fun cemReaisEntreTres() {
        val partes = AcertoViagem.dividirIgual(dec("100"), listOf("A", "B", "C"))
        assertDinheiroMap(mapOf("A" to "33.34", "B" to "33.33", "C" to "33.33"), partes)
        assertValor("100", soma(partes))
    }

    /** Resto é o valor todo: 1 centavo entre dois fica com o primeiro e o segundo recebe 0,00 — a soma continua exata. */
    @Test fun umCentavoEntreDois() {
        assertDinheiroMap(
            mapOf("A" to "0.01", "B" to "0.00"),
            AcertoViagem.dividirIgual(dec("0.01"), listOf("A", "B")),
        )
    }

    /** O resto vai para os primeiros **na ordem recebida**, não na ordem do id: com ["C", "A", "B"] os centavos a mais são de C e de A. */
    @Test fun restoVaiParaOsPrimeirosNaOrdemRecebida() {
        assertDinheiroMap(
            mapOf("C" to "0.02", "A" to "0.02", "B" to "0.01"),
            AcertoViagem.dividirIgual(dec("0.05"), listOf("C", "A", "B")),
        )
    }

    /** Sem ninguém para dividir, não há partes. Id repetido conta uma vez — o mapa não comportaria duas partes para o mesmo id. */
    @Test fun idsVaziosOuRepetidos() {
        assertTrue(AcertoViagem.dividirIgual(dec("50"), emptyList()).isEmpty())
        assertDinheiroMap(
            mapOf("A" to "5", "B" to "5"),
            AcertoViagem.dividirIgual(dec("10"), listOf("A", "A", "B")),
        )
    }

    /** Valor negativo também fecha: -100 ÷ 3 = -33,34 / -33,33 / -33,33 (o centavo a mais é do primeiro, agora para baixo). */
    @Test fun valorNegativoDivideEFecha() {
        val partes = AcertoViagem.dividirIgual(dec("-100"), listOf("A", "B", "C"))
        assertDinheiroMap(mapOf("A" to "-33.34", "B" to "-33.33", "C" to "-33.33"), partes)
        assertValor("-100", soma(partes))
    }

    // MARK: saldos

    /** A paga 90 dividido entre os três: o saldo é o que pagou menos a parte dele — A +60 (tem a receber), B −30 e C −30 (têm a pagar). */
    @Test fun saldoEhOPagoMenosAParte() {
        val gasto = AcertoViagem.GastoDividido(
            valor = dec("90"), pagoPor = "A",
            partes = AcertoViagem.dividirIgual(dec("90"), listOf("A", "B", "C")),
        )
        assertDinheiroMap(mapOf("A" to "60", "B" to "-30", "C" to "-30"), AcertoViagem.saldos(listOf(gasto)))
    }

    /** Quatro pessoas e cinco gastos misturados (iguais e só entre alguns): a soma dos saldos zera, porque tudo que entra por `pagoPor` sai pelas `partes`. */
    @Test fun saldosDeVariosGastosSomamZero() {
        val todos = listOf("ana", "bia", "caio", "duda")
        val gastos = listOf(
            AcertoViagem.GastoDividido(dec("40"), "ana", AcertoViagem.dividirIgual(dec("40"), todos)),
            AcertoViagem.GastoDividido(dec("30"), "bia", AcertoViagem.dividirIgual(dec("30"), listOf("ana", "bia", "caio"))),
            AcertoViagem.GastoDividido(dec("21"), "caio", AcertoViagem.dividirIgual(dec("21"), listOf("ana", "caio", "duda"))),
            AcertoViagem.GastoDividido(dec("12"), "duda", AcertoViagem.dividirIgual(dec("12"), listOf("bia", "duda"))),
            AcertoViagem.GastoDividido(dec("9"), "ana", AcertoViagem.dividirIgual(dec("9"), todos)),
        )
        val saldos = AcertoViagem.saldos(gastos)
        assertDinheiroMap(
            mapOf("ana" to "19.75", "bia" to "1.75", "caio" to "-8.25", "duda" to "-13.25"),
            saldos,
        )
        assertValor("0", soma(saldos))
    }

    /** Gasto cujas partes não somam o valor é recusado — 30 + 30 não é 90. */
    @Test fun partesQueNaoSomamOValorLancamErro() {
        val furado = AcertoViagem.GastoDividido(
            valor = dec("90"), pagoPor = "A",
            partes = mapOf("A" to dec("30"), "B" to dec("30")),
        )
        try {
            AcertoViagem.saldos(listOf(furado))
            fail("esperava ErroAcerto.PartesNaoSomamValor")
        } catch (e: ErroAcerto.PartesNaoSomamValor) {
            // esperado
        }
    }

    // MARK: acerto

    /** Saldos A +60, B −30, C −30: o maior credor recebe dos dois devedores — B antes de C (empate de dívida desfeito pela ordem do id). */
    @Test fun acertoDaViagemDeTres() {
        assertTransferencias(
            listOf(t("B", "A", "30"), t("C", "A", "30")),
            AcertoViagem.acerto(mapOf("A" to dec("60"), "B" to dec("-30"), "C" to dec("-30"))),
        )
    }

    /** Com 4 pessoas e dívidas e créditos desencontrados saem 3 transferências (nunca mais que n−1) e ninguém paga a si mesmo. */
    @Test fun acertoDeQuatroPessoas() {
        val saldos = mapOf(
            "ana" to dec("19.75"),
            "bia" to dec("1.75"),
            "caio" to dec("-8.25"),
            "duda" to dec("-13.25"),
        )
        val transferencias = AcertoViagem.acerto(saldos)
        assertTransferencias(
            listOf(t("duda", "ana", "13.25"), t("caio", "ana", "6.50"), t("caio", "bia", "1.75")),
            transferencias,
        )
        assertTrue(transferencias.size <= saldos.size - 1)
        assertTrue(transferencias.all { it.de != it.para })
    }

    /** O acerto é determinístico: a ordem interna do mapa não muda a lista — empates caem na ordem do id. */
    @Test fun acertoDaMesmaListaEmQualquerOrdemDoMapa() {
        val um = linkedMapOf("C" to dec("-30"), "A" to dec("60"), "B" to dec("-30"))
        val outro = linkedMapOf("B" to dec("-30"), "C" to dec("-30"), "A" to dec("60"))
        val esperado = listOf(t("B", "A", "30"), t("C", "A", "30"))
        assertTransferencias(esperado, AcertoViagem.acerto(um))
        assertTransferencias(esperado, AcertoViagem.acerto(outro))
        // Mesma entrada, mesma lista (escala e tudo): `equals` de data class basta aqui.
        assertEquals(AcertoViagem.acerto(um), AcertoViagem.acerto(um))
    }

    /** Sem dívida não há transferência — saldo zerado não entra na conta. */
    @Test fun acertoSemDividaDevolveVazio() {
        assertTrue(AcertoViagem.acerto(emptyMap()).isEmpty())
        assertTrue(AcertoViagem.acerto(mapOf("A" to BigDecimal.ZERO, "B" to BigDecimal.ZERO)).isEmpty())
    }
}
