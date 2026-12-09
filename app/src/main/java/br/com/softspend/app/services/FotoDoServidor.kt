package br.com.softspend.app.services

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Download da foto do comprovante que ficou só no servidor
 * (docs/comprovante-android.md §8.4). A resposta é limitada: uma URL que
 * devolva um arquivo enorme não derruba o app por falta de memória.
 */
object FotoDoServidor {
    /** Teto do download: 15 MB, acima dos 9 MB que a nota aceita gravar. */
    const val TAMANHO_MAXIMO = 15 * 1024 * 1024L

    private const val PEDACO = 64 * 1024

    /**
     * Baixa [url] com [cliente], sem autorização, até [teto] bytes. Um
     * `Content-Length` acima do teto recusa a resposta sem ler o corpo; sem
     * `Content-Length`, a leitura em pedaços desiste no primeiro byte além do
     * teto. Erro de rede, resposta não 2xx ou corpo acima do teto devolvem `null`;
     * cancelar a corrotina cancela o pedido. A URL nunca vai para log.
     */
    suspend fun baixar(
        cliente: OkHttpClient,
        url: String,
        teto: Long = TAMANHO_MAXIMO,
    ): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val chamada = cliente.newCall(Request.Builder().url(url).get().build())
            // Com esta thread presa no `execute`/na leitura, o filho traduz o
            // cancelamento da corrotina para o cancelamento da chamada OkHttp.
            val vigiaCancelamento = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    chamada.cancel()
                }
            }
            try {
                chamada.execute().use { resposta ->
                    if (!resposta.isSuccessful) return@use null
                    val corpo = resposta.body ?: return@use null
                    if (corpo.contentLength() > teto) {
                        chamada.cancel()
                        return@use null
                    }
                    val bytes = corpo.byteStream().use { entrada -> lerAteOTeto(entrada, teto) }
                    if (bytes == null) chamada.cancel()
                    bytes
                }
            } finally {
                vigiaCancelamento.cancel()
            }
        } catch (e: Exception) {
            // O socket fechado pelo vigilante vira erro de rede; com a corrotina
            // cancelada, quem saiu da tela recebe cancelamento, não `null`.
            coroutineContext.ensureActive()
            null
        }
    }

    /** Lê no máximo [teto] + 1 bytes; passar do teto devolve `null` sem ler o restante. */
    private suspend fun lerAteOTeto(entrada: InputStream, teto: Long): ByteArray? {
        val saida = ByteArrayOutputStream()
        val buffer = ByteArray(PEDACO)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val faltaParaEstourar = teto - total + 1
            if (faltaParaEstourar <= 0) return null
            val lidos = entrada.read(buffer, 0, min(buffer.size.toLong(), faltaParaEstourar).toInt())
            if (lidos < 0) break
            if (lidos == 0) continue
            total += lidos
            if (total > teto) return null
            saida.write(buffer, 0, lidos)
        }
        return saida.toByteArray()
    }
}
