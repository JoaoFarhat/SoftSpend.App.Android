package br.com.softspend.app.services

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Porta do `ValorDaCompraTests` do iOS (docs/open-finance-e-atalhos-android.md
 * §4.7), menos `moedaEstrangeira` (D4: o campo só aceita reais; os símbolos de
 * outra moeda caem como lixo em [recusas]).
 */
class ValorDaCompraTest {

    private fun assertValor(esperado: String, texto: String) {
        val valor = ValorDaCompra.interpretar(texto)
            ?: throw AssertionError("\"$texto\" deveria valer $esperado, veio null")
        assertEquals("\"$texto\"", 0, BigDecimal(esperado).compareTo(valor))
    }

    private fun assertRecusa(texto: String) = assertNull("\"$texto\" deveria ser recusado", ValorDaCompra.interpretar(texto))

    @Test fun formatosAceitos() {
        assertValor("12.34", "R$ 12,34")
        assertValor("12.34", "12,34")
        assertValor("12.34", "12.34")
        assertValor("1234.56", "1.234,56")
        assertValor("1234", "1.234")
        assertValor("1.5", "1,5")
        assertValor("12.5", "12,5")
        assertValor("1234.56", "1234,56")
    }

    @Test fun separadorComTresDigitosEhMilhar() {
        assertValor("1234", "1,234")
        assertValor("12345", "12,345")
        assertValor("1234", "1.234")
        assertValor("12345", "12.345")
        assertValor("99999", "99,999")
        assertValor("99999", "99.999")
    }

    @Test fun zeroAntesDoSeparadorSegueDecimal() {
        assertValor("0.5", "0,500")
        assertValor("0.5", "0.500")
        assertEquals(BigDecimal("0.50"), ValorDaCompra.interpretar("0,500"))
        assertEquals(BigDecimal("0.50"), ValorDaCompra.interpretar("0.500"))
    }

    @Test fun formatoInglesComVirgulaEPonto() {
        assertValor("1234.56", "R$1,234.56")
        assertValor("1234.56", "1,234.56")
        assertValor("12345", "R$ 12,345.00")
        assertValor("1234.56", "R$ 1.234,56")
        assertValor("1234.56", "-1,234.56")
    }

    @Test fun virgulasRepetidasSaoMilhar() {
        // "1,234,567" é 1.234.567: passa do teto.
        assertRecusa("1,234,567")
        assertValor("0.99", "R$ 0,99")
    }

    @Test fun sinalNegativoViraPositivo() {
        assertValor("12.34", "-12,34")
        assertValor("5", "-R$ 5,00")
    }

    @Test fun tracoNoMeioEhLixo() {
        assertRecusa("12-34")
        assertRecusa("--12")
        assertRecusa("12,34-")
    }

    @Test fun espacosEMoeda() {
        assertValor("9.9", "R$ 9,90")
        assertValor("8", "R$ 8,00")
        assertValor("8", "BRL 8,00")
        assertValor("8", " 8 ")
        assertValor("8", "R$ 8,00")
    }

    @Test fun recusas() {
        assertRecusa("0")
        assertRecusa("0,00")
        assertRecusa("abc")
        assertRecusa("")
        assertRecusa("   ")
        assertRecusa("R$")
        assertRecusa("US$ 10,00")
        assertRecusa("€ 5")
        assertRecusa("12 reais")
    }

    @Test fun pontosQueNaoFormamMilhar() {
        assertRecusa("1.234.5")
        assertRecusa("12.3.4")
        assertRecusa("1,2,3.4.5")
        assertRecusa("12.")

        assertValor("99999", "99.999")
        assertValor("12.34", "12.34")
    }

    @Test fun teto() {
        assertValor("100000", "R$ 100.000,00")
        assertRecusa("R$ 100.001,00")
        assertRecusa("999999,99")
    }

    /** Sai sempre com 2 casas (o `NSDecimalRound(..., 2, .plain)` do iOS). */
    @Test fun arredondaEmDuasCasas() {
        assertEquals(BigDecimal("12.35"), ValorDaCompra.interpretar("12,3456"))
        assertEquals(BigDecimal("8.00"), ValorDaCompra.interpretar("8"))
        // Menos de meio centavo arredonda para zero: recusado, não vira R$ 0,00.
        assertRecusa("0,001")
    }
}
