package br.com.softspend.app.services

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine

/** A leitura do comprovante no aparelho (o `ComprovanteOCRLocal` do iOS). Nos testes, uma falsa. */
interface LeitorLocal {
    suspend fun extrair(bitmap: Bitmap): GastoLocalExtraido
}

/**
 * O ML Kit de texto com o modelo embutido (D3: funciona sem internet e sem o
 * Google Play baixar o modelo), alfabeto latino (docs/comprovante-android.md §5.2).
 *
 * - O bitmap já chega de pé (§4.2); a cópia lida pode encolher para no
 *   máximo [LADO_MAXIMO] px (a nota guardada não muda).
 * - Linhas de cima para baixo (`boundingBox.centerY()`); sem caixa, no fim.
 * - Falha do ML Kit ou texto vazio = [GastoLocalExtraido] vazio, nunca
 *   exceção: a leitura do servidor segue. Cancelamento sobe.
 * - Nenhum texto lido vai para o log.
 */
object ComprovanteOCRLocal : LeitorLocal {
    const val LADO_MAXIMO = 3000

    override suspend fun extrair(bitmap: Bitmap): GastoLocalExtraido {
        val reconhecedor = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val imagem = InputImage.fromBitmap(reduzida(bitmap), 0)
            val texto = suspendCancellableCoroutine<Text> { continuacao ->
                reconhecedor.process(imagem)
                    .addOnSuccessListener { continuacao.resume(it) }
                    .addOnFailureListener { continuacao.resumeWithException(it) }
            }
            val linhas = texto.textBlocks.flatMap { bloco ->
                bloco.lines.map { linha -> linha.boundingBox?.centerY() to linha.text }
            }
            InterpretadorComprovante.interpretar(ordenarLinhas(linhas))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GastoLocalExtraido()
        } finally {
            reconhecedor.close()
        }
    }

    /** As linhas de cima para baixo pelo centro vertical; sem posição vão no fim, na ordem em que vieram. */
    fun ordenarLinhas(linhas: List<Pair<Int?, String>>): List<String> =
        linhas.withIndex()
            .sortedWith(compareBy({ it.value.first == null }, { it.value.first ?: 0 }, { it.index }))
            .map { it.value.second }

    private fun reduzida(bitmap: Bitmap): Bitmap {
        val maiorLado = max(bitmap.width, bitmap.height)
        if (maiorLado <= LADO_MAXIMO) return bitmap
        val escala = LADO_MAXIMO.toDouble() / maiorLado
        return Bitmap.createScaledBitmap(
            bitmap,
            max(1, (bitmap.width * escala).roundToInt()),
            max(1, (bitmap.height * escala).roundToInt()),
            true,
        )
    }
}
