package br.com.softspend.app.network

import br.com.softspend.app.models.Categoria
import java.math.BigDecimal
import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * As rotas da nota no [NetworkManager] (docs/comprovante-android.md §6 e
 * §5.3): `POST /gastos/{id}/comprovante` e `POST /gastos/extrair` em
 * multipart com o campo `imagem` e o `Content-Type` real da parte, pelo
 * cliente de upload; `DELETE /gastos/{id}/comprovante`. Nada da nota no log.
 */
class ComprovanteAPITest {
    private val servidor = ServidorDeTeste()
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val api = managerDeTeste(servidor, logs = logs)

    @After fun fechar() = servidor.close()

    private val gastoJson =
        """{"id":12,"client_id":"g1","dia_id":3,"valor":"25.00","titulo":"Almoço","categoria":"ALIMENTACAO",""" +
            """"comprovante_url":"https://softspend.com.br/c/12.jpg"}"""

    private fun corpoTexto(pedido: RecordedRequest): String = pedido.body.readString(Charsets.ISO_8859_1)

    @Test fun uploadDeJpegVaiNoCampoImagemComOMimeReal() = runBlocking {
        servidor.rota = { resposta(200, gastoJson) }
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x11, 0x22)

        val resposta = api.uploadComprovante(12, bytes, "image/jpeg")

        val pedido = servidor.pedidos.single()
        assertEquals("POST", pedido.method)
        assertEquals("/gastos/12/comprovante", pedido.path)
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertTrue(pedido.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val corpo = corpoTexto(pedido)
        assertTrue(corpo.contains("""Content-Disposition: form-data; name="imagem"; filename="comprovante.jpg""""))
        assertTrue(corpo.contains("Content-Type: image/jpeg"))
        assertTrue(corpo.contains(String(bytes, Charsets.ISO_8859_1)))
        assertEquals("https://softspend.com.br/c/12.jpg", resposta.comprovanteUrl)
    }

    @Test fun uploadDePdfVaiComoPdf() = runBlocking {
        servidor.rota = { resposta(200, gastoJson) }

        api.uploadComprovante(12, "%PDF-1.7".encodeToByteArray(), "application/pdf")

        val corpo = corpoTexto(servidor.pedidos.single())
        assertTrue(corpo.contains("""filename="comprovante.pdf""""))
        assertTrue(corpo.contains("Content-Type: application/pdf"))
    }

    @Test fun deleteDoComprovante() = runBlocking {
        servidor.rota = { resposta(200, gastoJson.replace(""""https://softspend.com.br/c/12.jpg"""", "null")) }

        val resposta = api.deleteComprovante(12)

        assertEquals("DELETE /gastos/12/comprovante", servidor.pedidos.single().let { "${it.method} ${it.path}" })
        assertNull(resposta.comprovanteUrl)
    }

    /** O 404 da API chega com o `request_id`: o motor conta como removido. */
    @Test fun deleteComNotFoundDaApiTrazORequestId() {
        servidor.rota = { resposta(404, """{"error":"Não encontrado","request_id":"req-1"}""") }
        val erro = esperarErro<APIError.ServerError> { api.deleteComprovante(12) }
        assertEquals(404, erro.statusCode)
        assertEquals("req-1", erro.requestId)
    }

    @Test fun extrairMandaOJpegNoCampoImagemELeOGasto() = runBlocking {
        servidor.rota = { resposta(200, """{"titulo":"Padaria Real","valor":23.40,"categoria":"ALIMENTACAO","extra":1}""") }

        val lido = api.extrairGastoDeImagem(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))

        val pedido = servidor.pedidos.single()
        assertEquals("POST /gastos/extrair", "${pedido.method} ${pedido.path}")
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        val corpo = corpoTexto(pedido)
        assertTrue(corpo.contains("""name="imagem"; filename="comprovante.jpg""""))
        assertTrue(corpo.contains("Content-Type: image/jpeg"))
        assertEquals("Padaria Real", lido.titulo)
        assertEquals(BigDecimal("23.40"), lido.valor)
        assertEquals(Categoria.ALIMENTACAO, lido.categoriaLida)
    }

    @Test fun limiteDiarioDaIaChegaComoErroTipado() {
        servidor.rota = { resposta(429, """{"error":"daily_ai_limit","request_id":"r"}""") }
        val erro = esperarErro<APIError.ServerError> { api.extrairGastoDeImagem(byteArrayOf(1)) }
        assertTrue(erro.limiteDiarioIA)
    }

    @Test fun logNaoLevaANota() = runBlocking {
        servidor.rota = { resposta(200, gastoJson) }
        api.uploadComprovante(12, "SEGREDO-DA-NOTA".encodeToByteArray(), "image/jpeg")
        assertTrue(logs.isNotEmpty())
        assertFalse(logs.any { it.contains("SEGREDO") })
    }
}
