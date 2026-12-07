package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Os 14 casos de `InterpretadorComprovanteTests.swift` do iOS, com os mesmos
 * textos de entrada e saída, mais os 3 extras do §5.1 de
 * docs/comprovante-android.md e a ordem das categorias.
 */
class InterpretadorComprovanteTest {

    private fun d(texto: String) = BigDecimal(texto)
    private fun categoria(vararg linhas: String) = InterpretadorComprovante.inferirCategoria(linhas.toList())

    // region Categoria — palavra inteira (iOS)

    @Test fun impostoNaoCasaPosto() {
        // "impostos" não é "posto": a nota de farmácia ficava em Transporte.
        assertEquals(Categoria.COMPRAS, categoria("DROGASIL", "Valor aprox. impostos R$ 1,20"))
    }

    @Test fun mercadoLivreEhCompras() {
        assertEquals(Categoria.COMPRAS, categoria("Mercado Livre"))
        assertEquals(Categoria.COMPRAS, categoria("MERCADOLIVRE*LOJA"))
    }

    @Test fun uberlandiaNaoCasaUber() {
        assertEquals(Categoria.COMPRAS, categoria("Farmácia Uberlândia"))
    }

    @Test fun transporteCasaPalavraInteira() {
        assertEquals(Categoria.TRANSPORTE, categoria("UBER *TRIP"))
        assertEquals(Categoria.TRANSPORTE, categoria("Posto Ipiranga"))
    }

    @Test fun pluralComSEhAceito() {
        assertEquals(Categoria.ALIMENTACAO, categoria("Pizzas da Vila"))
        assertEquals(Categoria.ALIMENTACAO, categoria("Cafeteria Central"))
    }

    @Test fun showroomNaoCasaShow() {
        assertNull(categoria("Showroom Móveis"))
    }

    @Test fun nomesCompostosDeAlimentacaoCasam() {
        for (nome in listOf(
            "Pizzaria do Zé", "Pizzarias Reunidas", "Hipermercado Extra", "Mercadinho São Luiz", "Minimercado",
            "Churrascaria Gaúcha", "Hamburgueria do Centro", "Sorveteria Gelato", "Doceria da Ana",
        )) {
            assertEquals(nome, Categoria.ALIMENTACAO, categoria(nome))
        }
    }

    @Test fun autopostoEhTransporte() {
        assertEquals(Categoria.TRANSPORTE, categoria("AUTOPOSTO SHELL"))
        assertEquals(Categoria.TRANSPORTE, categoria("Auto Posto Avenida"))
    }

    // endregion

    // region Título — ruído casa palavra inteira (iOS)

    @Test fun tituloComRuidoDentroDePalavraPassa() {
        assertEquals("Restaurante Peruano", InterpretadorComprovante.encontrarTitulo(listOf("Restaurante Peruano")))
        assertEquals("Notável Café", InterpretadorComprovante.encontrarTitulo(listOf("Notável Café")))
    }

    @Test fun tituloPulaEnderecoENotaFiscal() {
        assertEquals("Padaria Real", InterpretadorComprovante.encontrarTitulo(listOf("Rua das Flores, 10", "Padaria Real")))
        assertEquals("Padaria Real", InterpretadorComprovante.encontrarTitulo(listOf("NOTA FISCAL", "Padaria Real")))
    }

    // endregion

    // region Valor — não é pedaço de número maior (iOS)

    @Test fun cnpjSozinhoNaoDaValor() {
        assertNull(InterpretadorComprovante.encontrarValor(listOf("CNPJ 12.345.678/0001-90")))
    }

    @Test fun cnpjNaoGanhaDoValorReal() {
        assertEquals(d("8.50"), InterpretadorComprovante.encontrarValor(listOf("CNPJ 12.345.678/0001-90", "Pagamento 8,50")))
    }

    @Test fun milharComRotuloTotal() {
        assertEquals(d("1234.56"), InterpretadorComprovante.encontrarValor(listOf("Total R$ 1.234,56")))
    }

    @Test fun pontoFinalDeFraseEhAceito() {
        assertEquals(d("12.50"), InterpretadorComprovante.encontrarValor(listOf("R$ 12,50.")))
    }

    // endregion

    // region Extras do §5.1

    @Test fun cnpjNaoViraValor() {
        assertTrue(InterpretadorComprovante.valoresMonetarios("CNPJ 12.345.678/0001-90").isEmpty())
    }

    @Test fun mercadoLivreNaoEhAlimentacao() {
        assertEquals(Categoria.COMPRAS, categoria("Compra no Mercado Livre", "mercado"))
    }

    @Test fun impostosNaoCasaPosto() {
        assertNull(categoria("Valor aprox. impostos"))
    }

    /** `inferirCategoria` devolve a primeira que casa: a ordem tem que ser a de `Categoria.allCases` do iOS. */
    @Test fun ordemDasCategoriasIgualAoIos() {
        assertEquals(
            listOf(Categoria.ALIMENTACAO, Categoria.TRANSPORTE, Categoria.LAZER, Categoria.COMPRAS, Categoria.OUTROS),
            Categoria.entries.toList(),
        )
    }

    // endregion

    // region O resto da porta

    @Test fun totalComRotuloVenceOMaiorValor() {
        val linhas = listOf("PADARIA REAL", "Pão 3,50", "Subtotal 120,00", "TOTAL", "R$ 45,90", "Troco 54,10")
        assertEquals(d("45.90"), InterpretadorComprovante.encontrarValor(linhas))
    }

    @Test fun interpretarJuntaTituloValorECategoria() {
        val lido = InterpretadorComprovante.interpretar(listOf("PADARIA REAL", "CNPJ 12.345.678/0001-90", "Valor total 23,40"))
        assertEquals("Padaria Real", lido.titulo)
        assertEquals(d("23.40"), lido.valor)
        assertEquals(Categoria.ALIMENTACAO, lido.categoria)
        assertTrue(lido.temAlgoUtil)
    }

    @Test fun semLinhasNaoTemNadaUtil() {
        assertFalse(InterpretadorComprovante.interpretar(emptyList()).temAlgoUtil)
    }

    @Test fun tituloCortadoEm40() {
        val titulo = InterpretadorComprovante.encontrarTitulo(listOf("Restaurante ".repeat(10)))
        assertEquals(40, titulo!!.length)
    }

    @Test fun formatarTituloSoMexeEmMaiusculas() {
        assertEquals("Padaria Do Zé", InterpretadorComprovante.formatarTitulo("PADARIA DO ZÉ"))
        assertEquals("Padaria do Zé", InterpretadorComprovante.formatarTitulo("Padaria do Zé"))
    }

    // endregion
}
