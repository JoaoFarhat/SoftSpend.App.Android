package br.com.softspend.app.network

import br.com.softspend.app.models.FormatoExportacao
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A rota do relatório (docs/telas-android.md §7.4, passo 4):
 * `GET /ciclos/{backendId}/export?formato=…&comprovantes=imagem`, pelo cliente
 * de upload (90 s de leitura), devolvendo os bytes como vieram.
 */
class ExportarAPITest {
    private val servidor = ServidorDeTeste()
    private val api: ExportarAPI = managerDeTeste(servidor)

    @After fun fechar() = servidor.close()

    @Test fun pdfPeloClienteDeUploadComAsFotos() = runBlocking {
        val pdf = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x00, -1) // "%PDF" + bytes que não são texto
        servidor.rota = { MockResponse().setResponseCode(200).setBody(Buffer().write(pdf)) }

        val corpo = api.exportarCiclo(42, FormatoExportacao.PDF)

        val pedido = servidor.pedidos.single()
        assertEquals("GET", pedido.method)
        assertEquals("/ciclos/42/export?formato=pdf&comprovantes=imagem", pedido.path)
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertArrayEquals(pdf, corpo)
    }

    @Test fun csvMandaOFormatoCsv() = runBlocking {
        servidor.rota = { resposta(200, "data;valor") }

        api.exportarCiclo(7, FormatoExportacao.CSV)

        assertEquals("/ciclos/7/export?formato=csv&comprovantes=imagem", servidor.pedidos.single().path)
    }

    /** Fase 4: o 403 de assinatura chega como `APIError` comum (a fase 8 abre os planos). */
    @Test fun semAssinaturaViraAPIError() {
        servidor.rota = { resposta(403, """{"error":"subscription_required","request_id":"r-1"}""") }

        val erro = esperarErro<APIError.ServerError> { api.exportarCiclo(7, FormatoExportacao.PDF) }

        assertTrue(erro.assinaturaNecessaria)
        assertEquals("r-1", erro.requestId)
    }
}
