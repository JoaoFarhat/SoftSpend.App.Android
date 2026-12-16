package br.com.softspend.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A nota do "Compartilhar" vale uma vez (regra 8 do plano): `tomar` entrega e esvazia. */
class NotaRecebidaTest {

    private fun pdf() = NotaFiscal.Arquivo.Pdf(byteArrayOf(1, 2, 3))

    @Test fun tomarEntregaUmaVezEEsvazia() {
        val nota = NotaRecebida()
        val arquivo = pdf()
        nota.guardar(arquivo)

        assertEquals(arquivo, nota.tomar())
        assertNull(nota.tomar())
    }

    @Test fun semNotaTomarDevolveNull() {
        assertNull(NotaRecebida().tomar())
    }

    @Test fun esvaziarDescartaOQueEsperava() {
        val nota = NotaRecebida()
        nota.guardar(pdf())

        nota.esvaziar()

        assertNull(nota.tomar())
    }

    @Test fun compartilhamentoNovoSubstituiOQueEsperava() {
        val nota = NotaRecebida()
        nota.guardar(pdf())
        val nova = NotaFiscal.Arquivo.Pdf(byteArrayOf(9))
        nota.guardar(nova)

        assertEquals(nova, nota.tomar())
        assertNull(nota.tomar())
    }
}
