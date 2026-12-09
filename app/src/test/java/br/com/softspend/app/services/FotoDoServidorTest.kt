package br.com.softspend.app.services

import br.com.softspend.app.network.ServidorDeTeste
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * O teto do download da foto do servidor: uma resposta grande demais vira
 * falha (`null`) sem carregar o corpo inteiro na memória.
 */
class FotoDoServidorTest {
    private val servidor = ServidorDeTeste()
    private val cliente = OkHttpClient()

    @After fun fechar() = servidor.close()

    @Test fun corpoDeUmMbVoltaInteiro() = runBlocking {
        val corpo = corpoDe(1024 * 1024)
        servidor.rota = { MockResponse().setResponseCode(200).setBody(Buffer().write(corpo)) }

        val baixado = FotoDoServidor.baixar(cliente, urlDaFoto())

        assertArrayEquals(corpo, baixado)
    }

    @Test fun contentLengthDe16MbVoltaNulo() = runBlocking {
        val corpo = corpoDe(16 * 1024 * 1024)
        servidor.rota = {
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Length", corpo.size)
                .setBody(Buffer().write(corpo))
        }

        assertNull(FotoDoServidor.baixar(cliente, urlDaFoto()))
    }

    @Test fun corpoDe16MbEmChunkedVoltaNulo() = runBlocking {
        val corpo = corpoDe(16 * 1024 * 1024)
        servidor.rota = {
            MockResponse()
                .setResponseCode(200)
                .setChunkedBody(Buffer().write(corpo), 64 * 1024)
        }

        assertNull(FotoDoServidor.baixar(cliente, urlDaFoto()))
    }

    @Test fun quatroZeroQuatroVoltaNulo() = runBlocking {
        servidor.rota = { MockResponse().setResponseCode(404) }

        assertNull(FotoDoServidor.baixar(cliente, urlDaFoto()))
    }

    private fun urlDaFoto() = servidor.url + "comprovante.jpg"

    private fun corpoDe(tamanho: Int): ByteArray = ByteArray(tamanho) { (it % 251).toByte() }
}
