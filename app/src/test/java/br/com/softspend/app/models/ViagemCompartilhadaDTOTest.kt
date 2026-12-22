package br.com.softspend.app.models

import br.com.softspend.app.network.jsonDaAPI
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A leitura de `papel`, `membros` e `lancado_por` (viagem compartilhada):
 * resposta sem os campos vira "dono"/sem lista/`null`, e campo estragado não
 * derruba a viagem nem o gasto.
 */
class ViagemCompartilhadaDTOTest {

    private val base = """"id":7,"valor_total":300,"gasto_total":55,"periodo":"01/09 - 03/09","diaria":100,"titulo":"Lisboa""""

    private fun ciclo(extra: String = ""): CicloResponse =
        jsonDaAPI.decodeFromString(CicloResponse.serializer(), "{$base$extra}")

    @Test fun cicloLePapelEMembros() {
        val resposta = ciclo(
            ""","papel":"convidado","membros":[""" +
                """{"id":"u-dono","username":"ana","papel":"dono","entrou_em":null},""" +
                """{"id":"u-bia","username":"bia","papel":"convidado","entrou_em":"2026-08-20T10:00:00Z"}]""",
        )

        assertEquals(PapelNaViagem.CONVIDADO, resposta.papelOuPadrao)
        assertEquals(
            listOf(
                MembroDaViagem("u-dono", "ana", PapelNaViagem.DONO, null),
                MembroDaViagem("u-bia", "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z")),
            ),
            resposta.membros?.map { it.paraMembro() },
        )
    }

    @Test fun cicloSemOsCamposViraDonoSemLista() {
        val resposta = ciclo()
        assertNull(resposta.papel)
        assertEquals(PapelNaViagem.DONO, resposta.papelOuPadrao)
        assertNull(resposta.membros)
    }

    @Test fun papelDesconhecidoOuDeOutroTipoViraDono() {
        assertEquals(PapelNaViagem.DONO, ciclo(""","papel":"admin"""").papelOuPadrao)
        assertEquals(PapelNaViagem.DONO, ciclo(""","papel":3""").papelOuPadrao)
        assertEquals(PapelNaViagem.DONO, ciclo(""","papel":null""").papelOuPadrao)
    }

    /** O nome de antes da troca no servidor também é lido. */
    @Test fun leOsParticipantesDoServidorAntigo() {
        val resposta = ciclo(""","papel":"dono","participantes":[{"id":"u-dono","username":"ana","papel":"dono"}]""")
        assertEquals(listOf("ana"), resposta.membros?.map { it.username })
    }

    @Test fun membroIlegivelSaiSemDerrubarAViagem() {
        val resposta = ciclo(
            ""","membros":[{"id":"u1","username":"ana","papel":"dono"},{"username":"sem id"},7,""" +
                """{"id":"u2","username":"bia","papel":"convidado","entrou_em":"ontem"}]""",
        )
        val membros = checkNotNull(resposta.membros)
        assertEquals(listOf("u1", "u2"), membros.map { it.id })
        assertNull(membros[1].entrouEm) // data ilegível não derruba o membro
    }

    @Test fun membrosQueNaoSaoListaViramNaoCarregados() {
        assertNull(ciclo(""","membros":null""").membros)
        assertNull(ciclo(""","membros":{"id":"u1"}""").membros)
    }

    @Test fun gastoLeQuemLancou() {
        fun gasto(extra: String) = jsonDaAPI.decodeFromString(
            GastosDiaResponse.serializer(),
            """{"id":1,"valor":10,"titulo":"Café","categoria":"ALIMENTACAO"$extra}""",
        )
        assertEquals("u-bia", gasto(""","lancado_por":"u-bia"""").lancadoPor)
        assertNull(gasto("").lancadoPor)
        assertNull(gasto(""","lancado_por":null""").lancadoPor)
        assertNull(gasto(""","lancado_por":42""").lancadoPor)
    }

    @Test fun copiarLancadoPorNaoApagaComRespostaSemOCampo() {
        val gasto = GastosDia(diaId = java.util.UUID.randomUUID(), valor = java.math.BigDecimal.TEN, titulo = "Café", categoria = Categoria.ALIMENTACAO)
            .copy(lancadoPor = "u-bia")
        val semCampo = GastosDiaResponse(valor = java.math.BigDecimal.TEN, titulo = "Café", categoria = "ALIMENTACAO")
        assertEquals("u-bia", gasto.copiarLancadoPor(semCampo).lancadoPor)
        assertEquals("u-ana", gasto.copiarLancadoPor(semCampo.copy(lancadoPor = "u-ana")).lancadoPor)
    }

    @Test fun membrosNoBancoIdaEVolta() {
        val membros = listOf(
            MembroDaViagem("u1", "ana", PapelNaViagem.DONO),
            MembroDaViagem("u2", "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00.123Z")),
        )
        assertEquals(membros, MembrosNoBanco.deTexto(MembrosNoBanco.paraTexto(membros)))
        assertEquals("[]", MembrosNoBanco.paraTexto(emptyList()))
        assertTrue(MembrosNoBanco.deTexto("[]").isEmpty())
        assertTrue(MembrosNoBanco.deTexto(null).isEmpty())
        assertTrue(MembrosNoBanco.deTexto("não é json").isEmpty())
    }

    @Test fun conviteNaoApareceNoLog() {
        val convite = jsonDaAPI.decodeFromString(
            ConviteResponse.serializer(),
            """{"codigo":"ABC123","expira_em":"2026-12-29T10:00:00Z"}""",
        )
        assertEquals("ABC123", convite.codigo)
        assertEquals(Instant.parse("2026-12-29T10:00:00Z"), convite.expiraEm)
        assertTrue("ABC123" !in convite.toString())
        assertTrue("ABC123" !in AceitarConviteRequest("ABC123").toString())
    }
}
