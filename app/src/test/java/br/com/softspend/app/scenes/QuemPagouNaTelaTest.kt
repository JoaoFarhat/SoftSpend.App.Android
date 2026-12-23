package br.com.softspend.app.scenes

import br.com.softspend.app.models.QuemPagou
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Os textos do seletor "Quem pagou" (Confirmar) e da linha "Pago:" (Detalhe do gasto). */
class QuemPagouNaTelaTest {

    @Test fun opcoesDoSeletorNaOrdemComNaoInformadoPrimeiro() {
        assertEquals(
            listOf("Não informado", "Do próprio bolso", "Cartão da empresa", "Adiantamento"),
            OPCOES_QUEM_PAGOU.map { rotuloQuemPagou(it) },
        )
    }

    @Test fun textoDeAjudaIgualAoDoIPhone() {
        assertEquals("Só o que você pagou do próprio bolso entra no total a reembolsar.", AJUDA_QUEM_PAGOU)
    }

    @Test fun rotuloDoTalkBack() {
        assertEquals("Quem pagou, Não informado", rotuloCampoQuemPagou(null))
        assertEquals("Quem pagou, Cartão da empresa", rotuloCampoQuemPagou(QuemPagou.EMPRESA))
    }

    @Test fun linhaPagoSoComMarca() {
        assertEquals("Pago: Do próprio bolso", textoPagoPor(QuemPagou.PROPRIO))
        assertEquals("Pago: Adiantamento", textoPagoPor(QuemPagou.ADIANTAMENTO))
        assertNull(textoPagoPor(null))
    }
}
