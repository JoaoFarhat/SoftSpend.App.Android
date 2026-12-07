package br.com.softspend.app.services

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * O `tituloDoGasto` do iOS (`RegistroApplePayTests`: `estabelecimentoVazioViraCompraNoCartao`
 * e `tituloCortadoEm60Caracteres`), que a fatura e as compras sem viagem reaproveitam.
 */
class TituloDoGastoTest {

    @Test fun estabelecimentoVazioViraCompraNoCartao() {
        assertEquals("Compra no cartão", TituloDoGasto.formatar("   "))
        assertEquals("Compra no cartão", TituloDoGasto.formatar(""))
    }

    @Test fun tituloCortadoEm60Caracteres() {
        assertEquals(60, TituloDoGasto.formatar("A".repeat(80)).length)
    }

    @Test fun espacosDasPontasERepetidosSaem() {
        assertEquals("Padaria do Zé", TituloDoGasto.formatar("  Padaria   do\tZé  "))
    }

    @Test fun maiusculasViramTitulo() {
        assertEquals("Uber Trip", TituloDoGasto.formatar("UBER   TRIP"))
    }

    @Test fun corteNaoDeixaEspacoNoFim() {
        val texto = "b".repeat(59) + " cauda"
        assertEquals("b".repeat(59), TituloDoGasto.formatar(texto))
    }
}
