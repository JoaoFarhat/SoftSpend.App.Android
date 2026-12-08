package br.com.softspend.app.network

import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.services.PastaDeRelatorios
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A rota do relatório (docs/telas-android.md §7.4, passo 4):
 * `GET /ciclos/{backendId}/export?formato=…&comprovantes=imagem`, pelo cliente
 * de upload (90 s de leitura), com o corpo descendo por streaming direto para
 * o [gravar] — um PDF de viagem longa não passa inteiro pela memória.
 */
class ExportarAPITest {
    @get:Rule val tmp = TemporaryFolder()

    private val servidor = ServidorDeTeste()
    private val api: ExportarAPI = managerDeTeste(servidor)

    @After fun fechar() = servidor.close()

    /** O `gravar` da tela: desce o corpo para `cache/relatorios/` pelo `PastaDeRelatorios`. */
    private fun gravarEm(cache: File): suspend (InputStream, Long) -> File =
        { entrada, tamanho -> PastaDeRelatorios.gravar(cache, "relatorio_viagem.pdf", entrada, tamanho) }

    @Test fun pdfPeloClienteDeUploadComAsFotos() = runBlocking {
        val pdf = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x00, -1) // "%PDF" + bytes que não são texto
        servidor.rota = { MockResponse().setResponseCode(200).setBody(Buffer().write(pdf)) }

        val arquivo = api.exportarCiclo(42, FormatoExportacao.PDF, gravarEm(tmp.root))

        val pedido = servidor.pedidos.single()
        assertEquals("GET", pedido.method)
        assertEquals("/ciclos/42/export?formato=pdf&comprovantes=imagem", pedido.path)
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertArrayEquals(pdf, arquivo.readBytes())
    }

    @Test fun csvMandaOFormatoCsv() = runBlocking {
        servidor.rota = { resposta(200, "data;valor") }

        api.exportarCiclo(7, FormatoExportacao.CSV) { entrada, _ -> entrada.readBytes(); File("x") }

        assertEquals("/ciclos/7/export?formato=csv&comprovantes=imagem", servidor.pedidos.single().path)
    }

    /** Fase 4: o 403 de assinatura chega como `APIError` comum (a fase 8 abre os planos). */
    @Test fun semAssinaturaViraAPIError() {
        servidor.rota = { resposta(403, """{"error":"subscription_required","request_id":"r-1"}""") }

        val erro = esperarErro<APIError.ServerError> {
            api.exportarCiclo(7, FormatoExportacao.PDF) { _, _ -> File("nunca") }
        }

        assertTrue(erro.assinaturaNecessaria)
        assertEquals("r-1", erro.requestId)
    }

    /** Um PDF grande desce inteiro para o arquivo, sem `ByteArray` na memória. */
    @Test fun pdfDe20MbGravaNoArquivoInteiro() = runBlocking {
        val corpo = ByteArray(20 * 1024 * 1024) { (it % 251).toByte() }
        servidor.rota = { MockResponse().setResponseCode(200).setBody(Buffer().write(corpo)) }

        val arquivo = api.exportarCiclo(42, FormatoExportacao.PDF, gravarEm(tmp.root))

        assertEquals(20L * 1024 * 1024, arquivo.length())
        assertArrayEquals(corpo.take(1024).toByteArray(), arquivo.inputStream().use { it.readNBytes(1024) })
    }

    /** `Content-Length` acima do teto: recusa sem nem criar a pasta (teto injetado
     *  pequeno — um corpo de 100 MB de verdade seria teste pesado demais). */
    @Test fun anunciadoAcimaDoTetoNaoGravaNada() {
        servidor.rota = { resposta(200, "0123456789") } // 10 bytes anunciados
        val cache = tmp.newFolder("cache")

        esperarErro<PastaDeRelatorios.RelatorioMuitoGrande> {
            api.exportarCiclo(42, FormatoExportacao.PDF) { entrada, tamanho ->
                PastaDeRelatorios.gravar(cache, "relatorio_viagem.pdf", entrada, tamanho, teto = 8)
            }
        }

        // Nem a pasta: a recusa sai antes de criar qualquer coisa.
        assertFalse(File(cache, "relatorios").exists())
    }

    /** Sem `Content-Length` (chunked): o teto é conferido byte a byte na cópia. */
    @Test fun corpoQuePassaDoTetoDuranteACopiaNaoGravaNada() {
        servidor.rota = { MockResponse().setResponseCode(200).setChunkedBody("0123456789", 5) }
        val cache = tmp.newFolder("cache")

        esperarErro<PastaDeRelatorios.RelatorioMuitoGrande> {
            api.exportarCiclo(42, FormatoExportacao.PDF) { entrada, tamanho ->
                PastaDeRelatorios.gravar(cache, "relatorio_viagem.pdf", entrada, tamanho, teto = 8)
            }
        }

        // A pasta pode existir, mas nenhum arquivo fica nela.
        val sobras = File(cache, "relatorios").list().orEmpty().toList()
        assertTrue("nada fica em relatorios/ (sobrou: $sobras)", sobras.isEmpty())
    }

    /** Queda no meio do corpo: o parcial some, o nome final nunca aparece. */
    @Test fun quedaNoMeioDoDownloadApagaOArquivoParcial() {
        val cache = tmp.newFolder("cache")
        servidor.rota = {
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(ByteArray(1024 * 1024)))
                .throttleBody(64 * 1024, 100, TimeUnit.MILLISECONDS)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }

        esperarErro<IOException> {
            api.exportarCiclo(42, FormatoExportacao.PDF, gravarEm(cache))
        }

        val relatorios = File(cache, "relatorios")
        val sobras = relatorios.list().orEmpty().toList()
        assertTrue("nada fica em relatorios/ (sobrou: $sobras)", sobras.isEmpty())
    }

    /** Sair da tela cancela a corrotina: o pedido aborta e o parcial some. */
    @Test fun cancelarNoMeioDoDownloadApagaOArquivoParcial() = runBlocking {
        val cache = tmp.newFolder("cache")
        servidor.rota = {
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(ByteArray(1024 * 1024)))
                .throttleBody(4 * 1024, 100, TimeUnit.MILLISECONDS)
        }

        var resultado: Result<File>? = null
        val tarefa = async(Dispatchers.IO) {
            resultado = runCatching { api.exportarCiclo(42, FormatoExportacao.PDF, gravarEm(cache)) }
        }
        delay(500)
        tarefa.cancel()
        tarefa.join()

        val erro = resultado!!.exceptionOrNull()
        assertTrue(erro is IOException || erro is CancellationException)
        val sobras = File(cache, "relatorios").list().orEmpty().toList()
        assertTrue("nada fica em relatorios/ (sobrou: $sobras)", sobras.isEmpty())
    }
}
