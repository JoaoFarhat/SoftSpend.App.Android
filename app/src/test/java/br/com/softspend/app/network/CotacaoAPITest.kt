package br.com.softspend.app.network

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A busca da cotação sugerida (`CotacaoAPI.swift` do iOS e
 * docs/paridade-android.md §6.4): o decimal nunca passa por `Double`, valor
 * ausente ou não positivo não vira multiplicador do gasto, e só código ISO
 * de 3 letras maiúsculas entra no caminho do `GET /cotacao/{moeda}`.
 */
class CotacaoAPITest {
    private val servidor = ServidorDeTeste()
    private val api = managerDeTeste(servidor)

    @After fun fechar() = servidor.close()

    private fun lerResposta(corpo: String): CotacaoResponse =
        jsonDaAPI.decodeFromString(CotacaoResponse.serializer(), corpo)

    @Test fun cotacaoEmTextoOuEmNumeroDaOMesmoBigDecimal() {
        val emTexto = lerResposta("""{"moeda":"EUR","cotacao":"6.21"}""").sugestao("EUR")!!
        val emNumero = lerResposta("""{"moeda":"EUR","cotacao":6.21}""").sugestao("EUR")!!

        assertEquals(BigDecimal("6.21"), emTexto.cotacao)
        assertEquals(emTexto.cotacao, emNumero.cotacao)
    }

    @Test fun cotacaoAusenteNulaZeroOuNegativaNaoViraSugestao() {
        val corpos = listOf(
            """{"moeda":"EUR","data":"2026-07-04"}""",
            """{"moeda":"EUR","cotacao":null}""",
            """{"moeda":"EUR","cotacao":"0"}""",
            """{"moeda":"EUR","cotacao":0}""",
            """{"moeda":"EUR","cotacao":"-6.21"}""",
            """{"moeda":"EUR","cotacao":-6.21}""",
            """{"moeda":"EUR","cotacao":"6,21"}""",
            """{"moeda":"EUR","cotacao":"abc"}""",
        )

        for (corpo in corpos) {
            assertNull(corpo, lerResposta(corpo).sugestao("EUR"))
        }
    }

    @Test fun moedaDiferenteDaPedidaNaoViraSugestao() {
        assertNull(lerResposta("""{"moeda":"USD","cotacao":"6.21"}""").sugestao("EUR"))
    }

    @Test fun moedaMesmaEmMinusculasViraSugestao() {
        val sugestao = lerResposta("""{"moeda":"eur","cotacao":"6.21"}""").sugestao("EUR")!!

        assertEquals(BigDecimal("6.21"), sugestao.cotacao)
    }

    @Test fun respostaSemMoedaViraSugestaoDaPedida() {
        val sugestao = lerResposta("""{"cotacao":"6.21"}""").sugestao("EUR")!!

        assertEquals("EUR", sugestao.moeda)
        assertEquals(BigDecimal("6.21"), sugestao.cotacao)
    }

    @Test fun respostaSemCotacaoValidaViraCotacaoIlegivel() {
        servidor.rota = { resposta(200, """{"moeda":"EUR","cotacao":"0"}""") }

        esperarErro<CotacaoIlegivel> { api.cotacao("EUR") }

        assertEquals("/cotacao/EUR", servidor.pedidos.single().path)
    }

    @Test fun respostaDeOutraMoedaViraCotacaoIlegivel() {
        servidor.rota = { resposta(200, """{"moeda":"USD","cotacao":"6.21"}""") }

        esperarErro<CotacaoIlegivel> { api.cotacao("EUR") }

        assertEquals("/cotacao/EUR", servidor.pedidos.single().path)
    }

    @Test fun codigoDeMoedaInvalidoERecusadoSemPedidoARede() {
        for (moeda in listOf("EU", "eur1", "../", "eur", "E1R")) {
            esperarErro<IllegalArgumentException> { api.cotacao(moeda) }
        }

        assertTrue(servidor.pedidos.isEmpty())
    }

    @Test fun pedidoVaiSoAoGetCotacaoDaMoeda() = runBlocking {
        servidor.rota = {
            resposta(200, """{"moeda":"EUR","cotacao":"6.21","data":"2026-07-04","fonte":"PTAX","extra":1}""")
        }

        val sugestao = api.cotacao("EUR")

        val pedido = servidor.pedidos.single()
        assertEquals("GET", pedido.method)
        assertEquals("/cotacao/EUR", pedido.path)
        assertEquals("comum", pedido.getHeader("X-Cliente-Teste"))
        assertEquals("Bearer token-velho", pedido.getHeader("Authorization"))
        assertEquals("EUR", sugestao.moeda)
        assertEquals(BigDecimal("6.21"), sugestao.cotacao)
        assertEquals(LocalDate.of(2026, 7, 4), sugestao.data)
    }

    @Test fun dataAusenteOuIlegivelNaoDerrubaASugestao() {
        val corpos = listOf(
            """{"moeda":"EUR","cotacao":"6.21"}""",
            """{"moeda":"EUR","cotacao":"6.21","data":null}""",
            """{"moeda":"EUR","cotacao":"6.21","data":"hoje"}""",
            """{"moeda":"EUR","cotacao":"6.21","data":"2026-02-30"}""",
            """{"moeda":"EUR","cotacao":"6.21","data":"2026-7-4"}""",
        )

        for (corpo in corpos) {
            val sugestao = lerResposta(corpo).sugestao("EUR")!!
            assertEquals(corpo, BigDecimal("6.21"), sugestao.cotacao)
            assertNull(corpo, sugestao.data)
        }
    }
}
