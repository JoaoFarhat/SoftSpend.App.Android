package br.com.softspend.app.network

import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.services.ArquivoFatura
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * As rotas da fatura no [NetworkManager] (docs/comprovante-android.md §9.1):
 * o multipart do `POST /api/faturas/ler` (arquivo, senha e ciclo), o JSON do
 * `POST /api/faturas`, conciliar, confirmar e remover vínculo. A senha e o
 * conteúdo nunca vão para o log.
 */
class FaturaAPITest {
    private val servidor = ServidorDeTeste()
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val api = managerDeTeste(servidor, logs = logs)

    @After fun fechar() = servidor.close()

    private fun corpoTexto(pedido: RecordedRequest): String = pedido.body.readString(Charsets.UTF_8)

    private val previaJson =
        """{"emissor":"Banco Teste","final_cartao":"4321","vencimento":"2026-08-05","moeda":"BRL","avisos":[],""" +
            """"compras":[{"indice":0,"data":"2026-07-21","descricao":"UBER","valor":50.0,"tipo":"COMPRA",""" +
            """"categoria":"TRANSPORTE","dentro_da_viagem":true,"dia_id":55}]}"""

    private val detalheJson =
        """{"id":42,"cartao_id":1,"bill_id":"fatura:1","due_date":"2026-08-05","transacoes":[{"id":1,""" +
            """"open_finance_match":{"id":99,"gasto_id":7,"cartao_transacao_id":1,"status":"AUTO_MATCHED","score":90,""" +
            """"method":"RULES","confirmed_by_user":false,"matched_at":"2026-07-25T12:00:00Z"}}]}"""

    private val matchJson =
        """{"id":99,"gasto_id":7,"cartao_transacao_id":1,"status":"CONFIRMED","score":90,"method":"RULES",""" +
            """"confirmed_by_user":true,"matched_at":"2026-07-25T12:00:00Z"}"""

    @Test fun lerFaturaMandaArquivoSenhaECicloNoMultipart() = runBlocking {
        servidor.rota = { resposta(200, previaJson) }

        val lida = api.lerFatura(
            arquivo = "%PDF-1.7 conteudo".encodeToByteArray(),
            nomeArquivo = "fatura \"nov\"\r\n.pdf",
            tipo = ArquivoFatura.Tipo.PDF,
            senha = "senha-do-pdf",
            cicloId = 100,
        )

        val pedido = servidor.pedidos.single()
        assertEquals("POST /api/faturas/ler", "${pedido.method} ${pedido.path}")
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertTrue(pedido.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val corpo = corpoTexto(pedido)
        assertTrue(corpo.contains("""Content-Disposition: form-data; name="senha""""))
        assertTrue(corpo.contains("senha-do-pdf"))
        assertTrue(corpo.contains("""Content-Disposition: form-data; name="ciclo_id""""))
        assertTrue(corpo.contains("\r\n\r\n100\r\n"))
        // O nome vai sem aspas nem quebra de linha: não quebra o cabeçalho da parte.
        assertTrue(corpo.contains("""Content-Disposition: form-data; name="arquivo"; filename="fatura nov.pdf""""))
        assertTrue(corpo.contains("Content-Type: application/pdf"))
        assertTrue(corpo.contains("%PDF-1.7 conteudo"))
        assertEquals("Banco Teste", lida.emissor)
        assertEquals(LocalDate.of(2026, 7, 21), lida.compras.single().data)
        assertEquals(55L, lida.compras.single().diaId)
    }

    @Test fun semSenhaESemCicloOsCamposNaoVao() = runBlocking {
        servidor.rota = { resposta(200, previaJson) }

        api.lerFatura("OFXHEADER:100".encodeToByteArray(), "extrato.ofx", ArquivoFatura.Tipo.OFX, senha = null, cicloId = null)

        val corpo = corpoTexto(servidor.pedidos.single())
        assertFalse(corpo.contains("""name="senha""""))
        assertFalse(corpo.contains("""name="ciclo_id""""))
        assertTrue(corpo.contains("Content-Type: application/octet-stream"))

        servidor.pedidos.clear()
        api.lerFatura("a;b".encodeToByteArray(), "fatura.csv", ArquivoFatura.Tipo.CSV, senha = "", cicloId = null)
        val csv = corpoTexto(servidor.pedidos.single())
        assertFalse(csv.contains("""name="senha""""))
        assertTrue(csv.contains("Content-Type: text/csv"))
    }

    @Test fun logNaoLevaSenhaNemNomeNemConteudo() = runBlocking {
        servidor.rota = { resposta(200, previaJson) }

        api.lerFatura("CONTEUDO-SECRETO".encodeToByteArray(), "fatura-do-joao.pdf", ArquivoFatura.Tipo.PDF, "senha-secreta", 100)

        assertTrue(logs.isNotEmpty())
        assertFalse(logs.any { it.contains("secret", ignoreCase = true) || it.contains("joao") || it.contains("SECRETO") })
    }

    @Test fun senhaErradaChegaComoErro422ComAMensagem() {
        servidor.rota = { resposta(422, """{"error":"Senha incorreta","request_id":"r1"}""") }
        val erro = esperarErro<APIError.ServerError> {
            api.lerFatura(byteArrayOf(1), "f.pdf", ArquivoFatura.Tipo.PDF, "x", null)
        }
        assertEquals(422, erro.statusCode)
        assertEquals("Senha incorreta", erro.mensagem)
    }

    @Test fun gravarFaturaMandaOJsonPeloClienteDeUpload() = runBlocking {
        servidor.rota = { resposta(200, detalheJson) }
        val lida = FaturaLida(
            vencimento = LocalDate.of(2026, 8, 5),
            compras = listOf(
                CompraLida(indice = 1, data = LocalDate.of(2026, 7, 22), descricao = "UBER", valor = BigDecimal("50.00"), dentroDaViagem = true),
            ),
        )

        val detalhe = api.gravarFatura(lida)

        val pedido = servidor.pedidos.single()
        assertEquals("POST /api/faturas", "${pedido.method} ${pedido.path}")
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertTrue(pedido.getHeader("Content-Type")!!.startsWith("application/json"))
        val corpo = corpoTexto(pedido)
        assertTrue(corpo.contains(""""vencimento":"2026-08-05""""))
        assertTrue(corpo.contains(""""data":"2026-07-22""""))
        assertTrue(corpo.contains(""""valor":50.00"""))
        assertTrue(corpo.contains(""""dentro_da_viagem":true"""))
        assertEquals(42L, detalhe.id)
        assertEquals(99L, detalhe.transacoes.single().openFinanceMatch?.id)
    }

    @Test fun conciliarConfirmarERemoverUsamAsRotasCertas() = runBlocking {
        servidor.rota = { pedido -> if (pedido.path!!.endsWith("/conciliar")) resposta(200, detalheJson) else resposta(200, matchJson) }

        api.conciliarFatura(42)
        val confirmado = api.confirmarMatchFatura(99)
        api.removerMatchFatura(99)

        assertEquals(
            listOf(
                "POST /api/faturas/42/conciliar",
                "POST /api/faturas/matches/99/confirm",
                "DELETE /api/faturas/matches/99",
            ),
            servidor.pedidos.map { "${it.method} ${it.path}" },
        )
        assertTrue(servidor.pedidos.all { it.getHeader("X-Cliente-Teste") == "comum" })
        assertEquals(7L, confirmado.gastoId)
        assertTrue(confirmado.confirmedByUser)
    }
}
