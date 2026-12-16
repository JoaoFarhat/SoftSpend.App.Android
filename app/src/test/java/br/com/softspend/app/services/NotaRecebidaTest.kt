package br.com.softspend.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** A navegação acorda a cada chegada; `aguardando` não tira a nota. */
    @Test fun cadaChegadaContaEAguardandoNaoTomaANota() {
        val nota = NotaRecebida()
        assertEquals(0L, nota.chegadas.value)
        assertFalse(nota.aguardando)

        nota.guardar(pdf())
        nota.guardar(pdf())

        assertEquals(2L, nota.chegadas.value)
        assertTrue(nota.aguardando)
        assertTrue(nota.aguardando)
        nota.tomar()
        assertFalse(nota.aguardando)
        // Tomar e esvaziar não acordam ninguém.
        nota.esvaziar()
        assertEquals(2L, nota.chegadas.value)
    }
}
