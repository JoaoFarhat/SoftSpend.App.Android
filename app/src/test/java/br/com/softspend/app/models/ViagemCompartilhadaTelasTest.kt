package br.com.softspend.app.models

import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O que as telas mostram da viagem compartilhada: a ordem de "Quem está na
 * viagem", o "Compartilhada · N pessoas" do cartão e o "Lançado por" do
 * Detalhe do gasto (os três casos). Viagem só do dono: nada muda.
 */
class ViagemCompartilhadaTelasTest {

    private val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val bia = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z"))
    private val caio = MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-21T10:00:00Z"))

    private val base = viagemDeTeste(titulo = "Lisboa", ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 2))

    private fun gasto(lancadoPor: String?, backendId: Long? = 900) =
        gastoDeTeste(diaId = base.dias.first().id).copy(lancadoPor = lancadoPor, backendId = backendId)

    // region Ordem

    @Test fun donoPrimeiroDepoisConvidadosPorEntrada() {
        assertEquals(listOf(dono, bia, caio), membrosEmOrdem(listOf(caio, dono, bia)))
    }

    @Test fun membroDoServidorNaoGuardaEmail() {
        // Mesmo que o servidor mande um e-mail, ele não entra no aparelho.
        val json = """[{"id":"conv-1","username":"bia","papel":"convidado","email":"bia@exemplo.com"}]"""
        val lidos = Json.decodeFromString(MembrosDaAPI, json)!!.map { it.paraMembro() }
        assertEquals(listOf(MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)), lidos)
        assertFalse(MembrosNoBanco.paraTexto(lidos).contains("@"))
    }

    @Test fun rotuloDoPapelNaLista() {
        assertEquals("Dono", rotuloDoPapel(PapelNaViagem.DONO))
        assertEquals("Convidado", rotuloDoPapel(PapelNaViagem.CONVIDADO))
    }

    // endregion

    // region Cartão da lista

    @Test fun cartaoDaViagemCompartilhadaMostraQuantasPessoas() {
        assertEquals("Compartilhada · 3 pessoas", rotuloCompartilhada(base.copy(membros = listOf(dono, bia, caio))))
        assertEquals(
            "Compartilhada · 2 pessoas",
            rotuloCompartilhada(base.copy(papel = PapelNaViagem.CONVIDADO, membros = listOf(dono, bia))),
        )
    }

    @Test fun viagemSoDoDonoNaoGanhaRotulo() {
        assertNull(rotuloCompartilhada(base))
        assertNull(rotuloCompartilhada(base.copy(membros = listOf(dono))))
        assertFalse(base.copy(membros = listOf(dono)).ehCompartilhada)
    }

    // endregion

    // region Lançado por

    private val compartilhada = base.copy(membros = listOf(dono, bia))

    @Test fun lancadoPorOutraPessoaMostraONome() {
        assertEquals("Lançado por ana", textoLancadoPor(gasto("dono-1"), compartilhada, meuId = "conv-1"))
    }

    @Test fun lancadoPorMimMostraVoce() {
        assertEquals("Lançado por você", textoLancadoPor(gasto("conv-1"), compartilhada, meuId = "conv-1"))
        assertEquals("Lançado por você", textoLancadoPor(gasto("dono-1"), compartilhada, meuId = "dono-1"))
    }

    @Test fun gastoAntigoNaoMostraNada() {
        assertNull(textoLancadoPor(gasto(null), compartilhada, meuId = "conv-1"))
    }

    @Test fun gastoAindaNaoEnviadoFoiLancadoNesteAparelho() {
        assertEquals("Lançado por você", textoLancadoPor(gasto(null, backendId = null), compartilhada, meuId = "conv-1"))
    }

    @Test fun contaQueSaiuDaListaNaoMostraNome() {
        assertNull(textoLancadoPor(gasto("conv-9"), compartilhada, meuId = "dono-1"))
    }

    @Test fun viagemSoDoDonoNaoMostraLancadoPor() {
        assertNull(textoLancadoPor(gasto("dono-1"), base, meuId = "dono-1"))
        assertNull(textoLancadoPor(gasto(null, backendId = null), base.copy(membros = listOf(dono)), meuId = "dono-1"))
        assertTrue(compartilhada.ehCompartilhada)
    }

    // endregion
}
