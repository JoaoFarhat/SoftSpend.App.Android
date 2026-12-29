package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.QuemPagou
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A soma local do "a reembolsar" (a mesma conta do `a_reembolsar` do servidor). */
class ReembolsoDaViagemTest {

    private val diaId = UUID.randomUUID()

    private fun gasto(valor: String, quemPagou: QuemPagou?, apagado: Boolean = false) =
        GastosDia(diaId = diaId, valor = BigDecimal(valor), titulo = "Gasto", categoria = Categoria.OUTROS)
            .copy(pagoPor = quemPagou?.valorServidor, deletadoEm = if (apagado) Instant.EPOCH else null)

    private fun assertSoma(esperado: String, gastos: List<GastosDia>) {
        val soma = ReembolsoDaViagem.aReembolsar(gastos)
        assertEquals("esperava $esperado, veio $soma", 0, BigDecimal(esperado).compareTo(soma))
    }

    @Test fun somaSoOsDoProprioBolso() {
        assertSoma(
            "37.80",
            listOf(
                gasto("25.30", QuemPagou.PROPRIO),
                gasto("12.50", QuemPagou.PROPRIO),
                gasto("100", QuemPagou.EMPRESA),
                gasto("200", QuemPagou.ADIANTAMENTO),
                gasto("40", null),
            ),
        )
    }

    /** Gasto em euros entra pelo valor em reais, nunca pelo valor original. */
    @Test fun gastoEmOutraMoedaEntraPeloValorEmReais() {
        val emEuro = gasto("55", QuemPagou.PROPRIO)
            .copy(moedaOriginal = "EUR", valorOriginal = BigDecimal("10"), cotacao = BigDecimal("5.5"))
        assertSoma("65", listOf(emEuro, gasto("10", QuemPagou.PROPRIO)))
    }

    @Test fun gastoApagadoNaoEntra() {
        assertSoma("25", listOf(gasto("25", QuemPagou.PROPRIO), gasto("90", QuemPagou.PROPRIO, apagado = true)))
    }

    @Test fun semGastoDoProprioBolsoDaZero() {
        assertSoma("0", emptyList())
        assertSoma(
            "0",
            listOf(gasto("100", QuemPagou.EMPRESA), gasto("200", QuemPagou.ADIANTAMENTO), gasto("40", null)),
        )
    }

    /** Marca que o app não conhece (ou em minúsculas) é "não informado": não entra. */
    @Test fun marcaDesconhecidaNaoEntra() {
        val desconhecida = gasto("30", null).copy(pagoPor = "proprio")
        assertSoma("0", listOf(desconhecida))
    }

    // MARK: A versão para o Gasto do domínio (a da tela)

    private fun doDominio(valor: String, quemPagou: QuemPagou?) =
        gastoDeTeste(valor = BigDecimal(valor), diaId = diaId).copy(quemPagou = quemPagou)

    private fun assertSomaDominio(esperado: String, gastos: List<Gasto>) {
        val soma = ReembolsoDaViagem.aReembolsar(gastos)
        assertEquals("esperava $esperado, veio $soma", 0, BigDecimal(esperado).compareTo(soma))
    }

    @Test fun dominioSomaSoOsDoProprioBolso() {
        assertSomaDominio(
            "37.80",
            listOf(
                doDominio("25.30", QuemPagou.PROPRIO),
                doDominio("12.50", QuemPagou.PROPRIO),
                doDominio("100", QuemPagou.EMPRESA),
                doDominio("200", QuemPagou.ADIANTAMENTO),
                doDominio("40", null),
            ),
        )
        assertSomaDominio("0", listOf(doDominio("100", QuemPagou.EMPRESA)))
        assertSomaDominio("0", emptyList())
    }

    @Test fun dominioGastoEmOutraMoedaEntraPeloValorEmReais() {
        val emEuro = doDominio("55", QuemPagou.PROPRIO)
            .copy(moedaOriginal = "EUR", valorOriginal = BigDecimal("10"), cotacao = BigDecimal("5.5"))
        assertSomaDominio("65", listOf(emEuro, doDominio("10", QuemPagou.PROPRIO)))
    }

    @Test fun temMarcaComQualquerMarca() {
        assertEquals(false, ReembolsoDaViagem.temMarca(emptyList()))
        assertEquals(false, ReembolsoDaViagem.temMarca(listOf(doDominio("10", null))))
        assertEquals(true, ReembolsoDaViagem.temMarca(listOf(doDominio("10", null), doDominio("5", QuemPagou.ADIANTAMENTO))))
    }

    // MARK: ehMeu (quem lançou na viagem compartilhada)

    private val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val convidado = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)

    private fun viagemDeReembolso(papel: String, membros: List<MembroDaViagem>) =
        viagemDeTeste(titulo = "Lisboa", ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 2))
            .copy(papel = papel, membros = membros)

    private fun compartilhada(papel: String) = viagemDeReembolso(papel, listOf(dono, convidado))

    private fun gastoDaViagem(lancadoPor: String?, backendId: Long? = 900) =
        gastoDeTeste(diaId = diaId).copy(lancadoPor = lancadoPor, backendId = backendId)

    @Test fun ehMeuComparaLancadoPorComMeuId() {
        val doConvidado = compartilhada(PapelNaViagem.CONVIDADO)
        val daDona = compartilhada(PapelNaViagem.DONO)
        assertTrue(ReembolsoDaViagem.ehMeu(gastoDaViagem("conv-1"), doConvidado, meuId = "conv-1"))
        assertFalse(ReembolsoDaViagem.ehMeu(gastoDaViagem("dono-1"), doConvidado, meuId = "conv-1"))
        assertTrue(ReembolsoDaViagem.ehMeu(gastoDaViagem("dono-1"), daDona, meuId = "dono-1"))
    }

    @Test fun ehMeuSemLancadoPorDependeDeBackendIdEPapel() {
        val doConvidado = compartilhada(PapelNaViagem.CONVIDADO)
        val daDona = compartilhada(PapelNaViagem.DONO)

        assertTrue(ReembolsoDaViagem.ehMeu(gastoDaViagem(null, backendId = null), doConvidado, meuId = "conv-1"))
        assertFalse(ReembolsoDaViagem.ehMeu(gastoDaViagem(null, backendId = 900), doConvidado, meuId = "conv-1"))
        assertTrue(ReembolsoDaViagem.ehMeu(gastoDaViagem(null, backendId = 900), daDona, meuId = "dono-1"))
    }

    /** Sem o id da conta, a comparação não arrisca na viagem compartilhada; na não compartilhada, o gasto é meu. */
    @Test fun ehMeuComMeuIdNuloSoContaViagemNaoCompartilhada() {
        val gastoAntigo = gastoDaViagem(null, backendId = 900)
        val naoCompartilhada = viagemDeReembolso(PapelNaViagem.DONO, listOf(dono))

        assertTrue(ReembolsoDaViagem.ehMeu(gastoAntigo, naoCompartilhada, meuId = null))
        assertFalse(ReembolsoDaViagem.ehMeu(gastoAntigo, compartilhada(PapelNaViagem.DONO), meuId = null))
        assertFalse(ReembolsoDaViagem.ehMeu(gastoAntigo, compartilhada(PapelNaViagem.CONVIDADO), meuId = null))
    }

    /** O convidado saiu e a viagem voltou a ser só da dona, mas o gasto continua tendo sido lançado por ele. */
    @Test fun ehMeuNaoContaGastoDeConvidadoQueSaiu() {
        val soDaDona = viagemDeReembolso(PapelNaViagem.DONO, listOf(dono))
        assertFalse(ReembolsoDaViagem.ehMeu(gastoDaViagem("conv-1"), soDaDona, meuId = "dono-1"))
    }

    @Test fun rotulosSaoOsDoRelatorio() {
        assertEquals("Do próprio bolso", QuemPagou.PROPRIO.rotulo)
        assertEquals("Cartão da empresa", QuemPagou.EMPRESA.rotulo)
        assertEquals("Adiantamento", QuemPagou.ADIANTAMENTO.rotulo)
        assertEquals(QuemPagou.EMPRESA, QuemPagou.deValorServidor("EMPRESA"))
        assertEquals(null, QuemPagou.deValorServidor(""))
        assertEquals(null, QuemPagou.deValorServidor(null))
    }
}
