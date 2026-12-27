package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.network.jsonDaAPI
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A hora de criação do servidor (`criado_em`), com os mesmos casos do iOS:
 * `local` 14:05; servidor 13:42 fica 13:42, 14:30 fica 14:05, e ausente,
 * nulo ou ilegível fica 14:05 sem derrubar a lista. O `POST` leva o campo e o
 * `PUT`, não.
 */
class HoraDoServidorTest {

    private val local = Instant.parse("2026-09-01T14:05:00Z")

    // region menor(local, servidor)

    @Test fun servidorMaisCedoVence() {
        assertEquals(Instant.parse("2026-09-01T13:42:00Z"), HoraDoServidor.menor(local, Instant.parse("2026-09-01T13:42:00Z")))
    }

    @Test fun servidorMaisTardeFicaOLocal() {
        assertEquals(local, HoraDoServidor.menor(local, Instant.parse("2026-09-01T14:30:00Z")))
    }

    @Test fun semHoraDoServidorFicaOLocal() {
        assertEquals(local, HoraDoServidor.menor(local, null))
    }

    /** O servidor guarda segundos inteiros: no mesmo segundo, os milissegundos do aparelho ficam (a ordem não muda). */
    @Test fun mesmoSegundoFicaOLocalComMilissegundos() {
        val comMilis = Instant.parse("2026-09-01T14:05:00.750Z")
        assertEquals(comMilis, HoraDoServidor.menor(comMilis, Instant.parse("2026-09-01T14:05:00Z")))
        assertEquals(
            Instant.parse("2026-09-01T14:04:59Z"),
            HoraDoServidor.menor(comMilis, Instant.parse("2026-09-01T14:04:59Z")),
        )
    }

    // endregion

    // region Resposta: ausente, nulo ou ilegível vira nulo

    @Test fun gastoLeOCriadoEmNosFormatosDoServidor() {
        assertEquals(Instant.parse("2026-09-01T13:42:00Z"), gasto(""","criado_em":"2026-09-01T13:42:00Z"""").criadoEm)
        assertEquals(Instant.parse("2026-09-01T13:42:00Z"), gasto(""","criado_em":"2026-09-01T10:42:00-03:00"""").criadoEm)
        assertEquals(Instant.parse("2026-09-01T13:42:00.123456Z"), gasto(""","criado_em":"2026-09-01T13:42:00.123456Z"""").criadoEm)
        // Sem fuso: UTC (o `utcSemFuso` do iOS).
        assertEquals(Instant.parse("2026-09-01T13:42:00Z"), gasto(""","criado_em":"2026-09-01T13:42:00"""").criadoEm)
    }

    @Test fun criadoEmAusenteNuloOuIlegivelViraNuloSemDerrubarALista() {
        val lista = jsonDaAPI.decodeFromString(
            ListSerializer(GastosDiaResponse.serializer()),
            """[
              {"id": 1, "valor": 10, "titulo": "Almoço", "categoria": "ALIMENTACAO"},
              {"id": 2, "valor": 11, "titulo": "Café", "categoria": "ALIMENTACAO", "criado_em": null},
              {"id": 3, "valor": 12, "titulo": "Água", "categoria": "ALIMENTACAO", "criado_em": "ontem"},
              {"id": 4, "valor": 13, "titulo": "Táxi", "categoria": "TRANSPORTE", "criado_em": 1756734120},
              {"id": 5, "valor": 14, "titulo": "Museu", "categoria": "LAZER", "criado_em": {"a": 1}},
              {"id": 6, "valor": 15, "titulo": "Jantar", "categoria": "ALIMENTACAO", "criado_em": "2026-09-01T13:42:00Z"}
            ]""",
        )
        assertEquals(6, lista.size)
        for (g in lista.take(5)) {
            assertNull("gasto ${g.id}", g.criadoEm)
            assertEquals(local, HoraDoServidor.menor(local, g.criadoEm))
        }
        assertEquals(Instant.parse("2026-09-01T13:42:00Z"), lista[5].criadoEm)
    }

    @Test fun viagemLeOCriadoEmETolera() {
        assertEquals(Instant.parse("2025-01-20T12:00:00Z"), viagem(""","criado_em":"2025-01-20T12:00:00Z"""").criadoEm)
        assertNull(viagem("").criadoEm)
        assertNull(viagem(""","criado_em":null""").criadoEm)
        assertNull(viagem(""","criado_em":"20/01/2025"""").criadoEm)
        assertNull(viagem(""","criado_em":false""").criadoEm)
    }

    // endregion

    // region Pedidos: POST leva, PUT não

    @Test fun postDoGastoLevaCriadoEmEmUtcSemFracao() {
        val gasto = GastosDia(
            diaId = UUID.randomUUID(), valor = BigDecimal("25"), titulo = "Almoço", categoria = Categoria.ALIMENTACAO,
            criadoEm = Instant.parse("2026-09-01T13:42:07.891Z"),
        )
        val pedido = SyncEngine.pedidoDeCriacao(gasto, diaBackendId = 3)
        assertEquals(Instant.parse("2026-09-01T13:42:07Z"), pedido.criadoEm)
        val corpo = jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(GastoCreateRequest.serializadorDaAPI, pedido)).jsonObject
        assertEquals("2026-09-01T13:42:07Z", corpo.getValue("criado_em").jsonPrimitive.content)
    }

    @Test fun postDaViagemLevaCriadoEmEmUtcSemFracao() {
        val ciclo = CicloSoftex(
            userId = "u", valorTotal = BigDecimal("300"), gastoTotal = BigDecimal.ZERO, diaria = BigDecimal("100"),
            periodo = "01/09 - 03/09", titulo = "Recife", criadoEm = Instant.parse("2025-01-20T12:00:00.5Z"),
        )
        val pedido = SyncEngine.pedidoDeCriacao(ciclo)
        val corpo = jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(CicloCreateRequest.serializer(), pedido)).jsonObject
        assertEquals("2025-01-20T12:00:00Z", corpo.getValue("criado_em").jsonPrimitive.content)
    }

    @Test fun putNaoLevaCriadoEm() {
        val gasto = jsonDaAPI.parseToJsonElement(
            jsonDaAPI.encodeToString(
                GastoUpdateRequest.serializadorDaAPI,
                GastoUpdateRequest("Almoço", BigDecimal("25"), "ALIMENTACAO", 3),
            ),
        ).jsonObject
        assertFalse(gasto.toString(), "criado_em" in gasto)
        val viagem = jsonDaAPI.parseToJsonElement(
            jsonDaAPI.encodeToString(
                CicloUpdateRequest.serializer(),
                CicloUpdateRequest("Recife", BigDecimal("300"), BigDecimal("100"), "01/09 - 03/09"),
            ),
        ).jsonObject
        assertFalse(viagem.toString(), "criado_em" in viagem)
    }

    // endregion

    private fun gasto(extra: String): GastosDiaResponse = jsonDaAPI.decodeFromString(
        GastosDiaResponse.serializer(),
        """{"id": 1, "valor": 10, "titulo": "Almoço", "categoria": "ALIMENTACAO"$extra}""",
    )

    private fun viagem(extra: String): CicloResponse = jsonDaAPI.decodeFromString(
        CicloResponse.serializer(),
        """{"id": 7, "valor_total": 300, "gasto_total": 0, "periodo": "01/09 - 03/09", "diaria": 100, "titulo": "Recife"$extra}""",
    )
}
