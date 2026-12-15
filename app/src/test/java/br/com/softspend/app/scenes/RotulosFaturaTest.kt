package br.com.softspend.app.scenes

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Test

/** Os textos falados pelos botões repetidos da conferência, iguais aos do iPhone. */
class RotulosFaturaTest {
    private val valor = BigDecimal("23.90")

    @Test fun marcarDesmarcadaDizCompraEValor() {
        assertEquals("Marcar compra Uber, R$ 23,90", RotulosFatura.marcar("UBER", valor, marcada = false))
    }

    @Test fun marcarMarcadaDizDesmarcarCompraEValor() {
        assertEquals("Desmarcar compra Uber, R$ 23,90", RotulosFatura.marcar("UBER", valor, marcada = true))
    }

    @Test fun confirmarDizCompraEValor() {
        assertEquals("Confirmar compra Uber, R$ 23,90", RotulosFatura.confirmar("UBER", valor))
    }

    @Test fun desvincularDizCompraEValor() {
        assertEquals("Desvincular compra Uber, R$ 23,90", RotulosFatura.desvincular("UBER", valor))
    }

    @Test fun vincularDeNovoDizCompraEValor() {
        assertEquals("Vincular de novo compra Uber, R$ 23,90", RotulosFatura.vincularDeNovo("UBER", valor))
    }

    @Test fun tituloLongoEValorComCentavos() {
        val descricao = "SUPERMERCADO BOM PRECO AVENIDA CENTRAL"
        val valorLongo = BigDecimal("1234.56")
        val compra = "compra Supermercado Bom Preco Avenida Central, R$ 1.234,56"

        assertEquals("Marcar $compra", RotulosFatura.marcar(descricao, valorLongo, marcada = false))
        assertEquals("Confirmar $compra", RotulosFatura.confirmar(descricao, valorLongo))
        assertEquals("Desvincular $compra", RotulosFatura.desvincular(descricao, valorLongo))
        assertEquals("Vincular de novo $compra", RotulosFatura.vincularDeNovo(descricao, valorLongo))
    }
}
