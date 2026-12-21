package br.com.softspend.app.network

import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O [NetworkManager] como [SyncApi] (docs/sync-android.md §3): rotas, métodos,
 * corpos com os nomes do iOS, decimais sem `Double` e os dois 404.
 */
class SyncApiNetworkManagerTest {
    private val servidor = ServidorDeTeste()
    private val api: SyncApi = managerDeTeste(servidor)

    @After fun fechar() = servidor.close()

    private val chavesMoeda = setOf("moeda_original", "valor_original", "cotacao")

    /** Lê o corpo sem consumir o buffer (o teste pode reler o texto cru). */
    private fun corpoDoUltimo(): JsonObject =
        jsonDaAPI.parseToJsonElement(servidor.pedidos.last().body.clone().readUtf8()).jsonObject

    @Test fun postCicloMandaOCorpoDoIOSELeDecimaisSemPerderCasas() = runBlocking {
        servidor.rota = {
            resposta(
                201,
                """{"id":10,"client_id":"c1","valor_total":300.10,"gasto_total":"0.30","periodo":"01/09 - 03/09",""" +
                    """"diaria":100.5,"titulo":"Cuiabá, MT","campo_novo":true}""",
            )
        }

        val resposta = api.postCiclo(
            CicloCreateRequest("c1", "Cuiabá, MT", BigDecimal("300.10"), BigDecimal("100.5"), "01/09 - 03/09"),
        )

        val pedido = servidor.pedidos.single()
        assertEquals("POST", pedido.method)
        assertEquals("/ciclos", pedido.path)
        val corpo = jsonDaAPI.parseToJsonElement(pedido.body.readUtf8()).jsonObject
        assertEquals(setOf("client_id", "titulo", "valor_total", "diaria", "periodo", "moeda"), corpo.keys)
        assertEquals("BRL", corpo.getValue("moeda").jsonPrimitive.content) // o padrão vai no corpo
        // Decimal vai como número JSON (sem aspas), com as casas que tem.
        assertFalse(corpo.getValue("valor_total").jsonPrimitive.isString)
        assertEquals("300.10", corpo.getValue("valor_total").jsonPrimitive.content)
        assertEquals("100.5", corpo.getValue("diaria").jsonPrimitive.content)

        assertEquals(10L, resposta.id)
        assertEquals(BigDecimal("300.10"), resposta.valorTotal) // mesma escala: nada passou por Double
        assertEquals(BigDecimal("0.30"), resposta.gastoTotal) // decimal em texto também é lido
    }

    @Test fun putEDeleteDaViagemUsamOIdDoServidor() = runBlocking {
        servidor.rota = {
            if (it.method == "PUT") {
                resposta(200, """{"id":7,"valor_total":1,"gasto_total":0,"periodo":"p","diaria":1,"titulo":"t"}""")
            } else {
                resposta(204)
            }
        }

        api.putCiclo(7, CicloUpdateRequest("t", BigDecimal.ONE, BigDecimal.ONE, "p"))
        // Sem a lista de dias (T3).
        assertEquals(setOf("titulo", "valor_total", "diaria", "periodo", "moeda"), corpoDoUltimo().keys)
        api.deleteCiclo(7)

        assertEquals(listOf("PUT /ciclos/7", "DELETE /ciclos/7"), servidor.pedidos.map { "${it.method} ${it.path}" })
    }

    @Test fun postDiasLoteMandaDataEDataLocalDeCadaDia() = runBlocking {
        servidor.rota = {
            resposta(
                201,
                """[{"id":20,"client_id":"d1","data":"2026-09-01T03:00:00Z","data_local":"2026-09-01","saldo":100.00}]""",
            )
        }
        val resposta = api.postDiasLote(10, listOf(DiaLoteRequest.de("d1", LocalDate.of(2026, 9, 1))))

        val pedido = servidor.pedidos.single()
        assertEquals("POST", pedido.method)
        assertEquals("/ciclos/10/dias/lote", pedido.path)
        val dia = (jsonDaAPI.parseToJsonElement(pedido.body.readUtf8()) as JsonArray).single().jsonObject
        assertEquals("d1", dia.getValue("client_id").jsonPrimitive.content)
        // O dia é a data de calendário: `data` vai como a meia-noite UTC dela, em qualquer fuso.
        assertEquals("2026-09-01T00:00:00Z", dia.getValue("data").jsonPrimitive.content)
        assertEquals("2026-09-01", dia.getValue("data_local").jsonPrimitive.content)
        assertEquals(20L, resposta.single().id)
        assertEquals("2026-09-01", resposta.single().dataLocal)
        assertEquals(BigDecimal("100.00"), resposta.single().saldo)
    }

    @Test fun gastosVaoParaAsRotasDoIOS() = runBlocking {
        servidor.rota = {
            when (it.method) {
                "DELETE" -> resposta(204)
                else -> resposta(
                    200,
                    """{"id":30,"client_id":"g1","dia_id":20,"valor":25.50,"titulo":"Almoço","categoria":"ALIMENTACAO",""" +
                        """"comprovante_url":null,"open_finance_status":"AUTO_MATCHED","open_finance_match":{"id":5,""" +
                        """"gasto_id":30,"cartao_transacao_id":9,"transaction_amount":25.5,"status":"AUTO_MATCHED",""" +
                        """"score":90,"method":"auto","confirmed_by_user":false,"matched_at":"2026-09-02T10:00:00Z"}}""",
                )
            }
        }

        val criado = api.postGasto(GastoCreateRequest("g1", "Almoço", BigDecimal("25.50"), "ALIMENTACAO", 20))
        assertEquals(setOf("client_id", "titulo", "valor", "categoria", "dia_id") + chavesMoeda, corpoDoUltimo().keys)
        api.putGasto(30, GastoUpdateRequest("Almoço", BigDecimal("25.50"), "ALIMENTACAO", 20))
        api.getGasto(30)
        api.deleteGasto(30)
        api.deleteDia(20)

        assertEquals(
            listOf("POST /dias/20/gastos", "PUT /gastos/30", "GET /gastos/30", "DELETE /gastos/30", "DELETE /dias/20"),
            servidor.pedidos.map { "${it.method} ${it.path}" },
        )
        assertEquals(30L, criado.id)
        assertEquals(BigDecimal("25.50"), criado.valor)
        assertNull(criado.comprovanteUrl)
        assertEquals("AUTO_MATCHED", criado.openFinanceStatus)
        assertEquals(9L, criado.openFinanceMatch?.cartaoTransacaoId)
    }

    @Test fun updateDeGastoSemDiaNaoMandaODiaNulo() = runBlocking {
        servidor.rota = { resposta(200, """{"id":30,"valor":1,"titulo":"t","categoria":"OUTROS"}""") }

        api.putGasto(30, GastoUpdateRequest("t", BigDecimal.ONE, "OUTROS", null))

        // O `dia_id` nulo some; só as chaves de moeda vão com `null`.
        assertEquals(setOf("titulo", "valor", "categoria") + chavesMoeda, corpoDoUltimo().keys)
    }

    /** Gasto em reais: as três chaves de moeda vão com `null` explícito no POST e no PUT. */
    @Test fun gastoEmReaisMandaNuloNasTresChavesDeMoeda() = runBlocking {
        servidor.rota = { resposta(200, """{"id":30,"valor":1,"titulo":"t","categoria":"OUTROS"}""") }

        api.postGasto(GastoCreateRequest("g1", "t", BigDecimal.ONE, "OUTROS", 20))
        val criacao = corpoDoUltimo()
        api.putGasto(30, GastoUpdateRequest("t", BigDecimal.ONE, "OUTROS", 20))
        val edicao = corpoDoUltimo()

        for (corpo in listOf(criacao, edicao)) {
            for (chave in chavesMoeda) assertEquals("$chave não foi null", JsonNull, corpo[chave])
        }
        // No texto cru também: `"cotacao":null`, não a chave ausente.
        assertTrue(servidor.pedidos.all { it.body.clone().readUtf8().contains("\"cotacao\":null") })
    }

    /** Gasto em euros: os três campos vão como estão, decimais como número JSON sem `Double`. */
    @Test fun gastoEmEuroMandaOsTresCampos() = runBlocking {
        servidor.rota = {
            resposta(
                200,
                """{"id":30,"valor":55,"titulo":"Almoço","categoria":"ALIMENTACAO",""" +
                    """"moeda_original":"EUR","valor_original":"10.00","cotacao":"5.432100"}""",
            )
        }

        val resposta = api.putGasto(
            30,
            GastoUpdateRequest(
                "Almoço", BigDecimal("55"), "ALIMENTACAO", 20,
                moedaOriginal = "EUR", valorOriginal = BigDecimal("10"), cotacao = BigDecimal("5.4321"),
            ),
        )

        val texto = servidor.pedidos.single().body.readUtf8()
        assertTrue(texto, texto.contains("\"moeda_original\":\"EUR\""))
        assertTrue(texto, texto.contains("\"valor_original\":10"))
        assertTrue(texto, texto.contains("\"cotacao\":5.4321"))
        // A resposta em texto (o `Decimal` do Pydantic) é lida sem passar por `Double`.
        assertEquals("EUR", resposta.moedaOriginal)
        assertEquals(BigDecimal("10.00"), resposta.valorOriginal)
        assertEquals(BigDecimal("5.432100"), resposta.cotacao)
    }

    /** A moeda da viagem vai no POST e no PUT como veio, e volta na resposta. */
    @Test fun viagemMandaEDevolveAMoeda() = runBlocking {
        servidor.rota = {
            resposta(200, """{"id":7,"valor_total":1,"gasto_total":0,"periodo":"p","diaria":1,"titulo":"t","moeda":"EUR"}""")
        }

        val criada = api.postCiclo(CicloCreateRequest("c1", "t", BigDecimal.ONE, BigDecimal.ONE, "p", moeda = "EUR"))
        assertEquals("EUR", corpoDoUltimo().getValue("moeda").jsonPrimitive.content)
        api.putCiclo(7, CicloUpdateRequest("t", BigDecimal.ONE, BigDecimal.ONE, "p", moeda = "USD"))
        assertEquals("USD", corpoDoUltimo().getValue("moeda").jsonPrimitive.content)
        assertEquals("EUR", criada.moeda)
    }

    /** Os dois 404 que o motor separa: o da API traz `request_id`; o de rota inexistente vira `"-"`. */
    @Test fun os404ChegamComOuSemRequestId() {
        servidor.rota = { resposta(404, """{"error":"Gasto não encontrado","request_id":"abc"}""") }
        val daApi = esperarErro<APIError.ServerError> { api.deleteGasto(1) }
        assertEquals("abc", daApi.requestId)

        servidor.rota = { resposta(404, """{"detail":"Not Found"}""") }
        val rotaInexistente = esperarErro<APIError.ServerError> { api.deleteGasto(1) }
        assertEquals("-", rotaInexistente.requestId)
        assertEquals(404, rotaInexistente.statusCode)
    }

    @Test fun decimalDaApiLeNumeroOuTextoEEscreveNumero() {
        val lido = jsonDaAPI.decodeFromString(DecimalDaAPI, "0.1")
        assertEquals(BigDecimal("0.1"), lido)
        assertEquals(BigDecimal("1.10"), jsonDaAPI.decodeFromString(DecimalDaAPI, "\"1.10\""))
        assertEquals("12345678.90", jsonDaAPI.encodeToString(DecimalDaAPI, BigDecimal("12345678.90")))
        // Sem notação científica.
        assertEquals("0.00000010", jsonDaAPI.encodeToString(DecimalDaAPI, BigDecimal("1.0E-7")))
        assertTrue(jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(DecimalDaAPI, BigDecimal.TEN)) is JsonPrimitive)
        assertEquals(listOf("1"), jsonDaAPI.parseToJsonElement("[1]").jsonArray.map { it.jsonPrimitive.content })
    }
}
