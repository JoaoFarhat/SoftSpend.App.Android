package br.com.softspend.app.services

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A codificação da nota (`NotaFiscal` de `Services/LancamentoGasto.swift` do
 * iOS; docs/comprovante-android.md §4.2), com `Bitmap` no lugar de `UIImage`.
 *
 * A nota guardada mantém a resolução original quando cabe no teto; só a
 * cópia enviada para leitura é sempre reduzida. Ao recodificar em JPEG o EXIF
 * (inclusive o GPS) **não** é copiado: `Bitmap.compress` não escreve
 * metadados, então nem o arquivo guardado nem o enviado levam a localização.
 */
object NotaFiscal {
    /** Teto da nota: 9 MB, um passo abaixo dos 10 MB do servidor (o mesmo teto do PDF). */
    const val TAMANHO_MAXIMO = 9 * 1024 * 1024

    /** O maior lado de uma imagem decodificada (galeria, arquivo ou câmera): 108 MP não estoura a memória. */
    const val LADO_MAXIMO_DECODIFICADO = 4096

    /** O maior lado da cópia que vai para `POST /gastos/extrair`. */
    const val LADO_MAXIMO_OCR = 1280

    /**
     * Até quanto se lê de uma **imagem** escolhida antes de desistir. Uma foto
     * de 108 MP passa dos 9 MB do [TAMANHO_MAXIMO] (que vale para o PDF e para
     * a nota já recodificada); cortar a leitura nos 9 MB estragaria a foto.
     */
    const val LIMITE_LEITURA_IMAGEM = 48 * 1024 * 1024

    const val QUALIDADE_INICIAL = 95
    const val QUALIDADE_MINIMA = 40
    const val PASSO_QUALIDADE = 15
    const val FATOR_REDUCAO = 0.75
    const val QUALIDADE_OCR = 80

    /** Lado mínimo de uma nota reduzida (o `escalonada` do iOS). */
    const val LADO_MINIMO = 16

    const val ERRO_LER = "Não foi possível ler o arquivo escolhido."
    const val ERRO_PDF_GRANDE = "O PDF passa do tamanho máximo permitido."
    const val ERRO_IMAGEM = "Arquivo de imagem não reconhecido."

    /** Uma imagem que sabe virar JPEG e encolher (o `Bitmap` no app; uma falsa nos testes). */
    interface ImagemCodificavel {
        val largura: Int
        val altura: Int

        /** JPEG com [qualidade] (0 a 100), sem metadados; `null` se não codificou. */
        fun jpeg(qualidade: Int): ByteArray?

        /** A imagem com [fator] × as dimensões; `null` se ficaria menor que [LADO_MINIMO]. */
        fun escalonada(fator: Double): ImagemCodificavel?
    }

    /** O [Bitmap] como [ImagemCodificavel]. */
    class ImagemBitmap(val bitmap: Bitmap) : ImagemCodificavel {
        override val largura: Int get() = bitmap.width
        override val altura: Int get() = bitmap.height

        override fun jpeg(qualidade: Int): ByteArray? {
            val saida = ByteArrayOutputStream()
            return if (bitmap.compress(Bitmap.CompressFormat.JPEG, qualidade, saida)) saida.toByteArray() else null
        }

        override fun escalonada(fator: Double): ImagemCodificavel? {
            val l = (largura * fator).toInt()
            val a = (altura * fator).toInt()
            if (l < LADO_MINIMO || a < LADO_MINIMO) return null
            return ImagemBitmap(Bitmap.createScaledBitmap(bitmap, l, a, true))
        }
    }

    /**
     * Codifica a nota garantindo o [TAMANHO_MAXIMO]: JPEG 95; enquanto passar
     * e a qualidade for maior que 40, desce 15 (mínimo 40); se ainda passar,
     * reduz a resolução em passos de 0,75 (o último recurso, como no iOS).
     * `null` se a imagem é vazia ou ficaria menor que [LADO_MINIMO] sem caber.
     */
    fun codificar(imagem: ImagemCodificavel): ByteArray? {
        if (imagem.largura <= 0 || imagem.altura <= 0) return null
        var qualidade = QUALIDADE_INICIAL
        var dados = imagem.jpeg(qualidade) ?: return null
        while (dados.size > TAMANHO_MAXIMO && qualidade > QUALIDADE_MINIMA) {
            qualidade = max(QUALIDADE_MINIMA, qualidade - PASSO_QUALIDADE)
            dados = imagem.jpeg(qualidade) ?: return null
        }
        var reduzida = imagem
        while (dados.size > TAMANHO_MAXIMO) {
            reduzida = reduzida.escalonada(FATOR_REDUCAO) ?: return null
            dados = reduzida.jpeg(qualidade) ?: return null
        }
        return dados
    }

    fun codificar(bitmap: Bitmap): ByteArray? = codificar(ImagemBitmap(bitmap))

    /** As dimensões da cópia de leitura: maior lado até [LADO_MAXIMO_OCR], sem aumentar. `null` se vazia. */
    fun dimensoesParaOCR(largura: Int, altura: Int): Pair<Int, Int>? {
        val maiorLado = max(largura, altura)
        if (largura <= 0 || altura <= 0) return null
        val escala = min(1.0, LADO_MAXIMO_OCR.toDouble() / maiorLado)
        return max(1, (largura * escala).roundToInt()) to max(1, (altura * escala).roundToInt())
    }

    /** A cópia que vai para a leitura (maior lado 1280 px, JPEG 80). A nota guardada não muda. */
    fun comprimirParaOCR(bitmap: Bitmap): ByteArray? {
        val (l, a) = dimensoesParaOCR(bitmap.width, bitmap.height) ?: return null
        val reduzida = if (l == bitmap.width && a == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, l, a, true)
        return ImagemBitmap(reduzida).jpeg(QUALIDADE_OCR)
    }

    /** O `inSampleSize` (potência de 2) para o maior lado ficar ≤ [ladoMaximo]. */
    fun amostraParaDecodificar(largura: Int, altura: Int, ladoMaximo: Int = LADO_MAXIMO_DECODIFICADO): Int {
        val maiorLado = max(largura, altura)
        var amostra = 1
        while (maiorLado / amostra > ladoMaximo) amostra *= 2
        return amostra
    }

    /**
     * Decodifica [bytes] sem estourar a memória: lê só as dimensões, escolhe o
     * `inSampleSize` e só então decodifica; depois deixa a imagem de pé pela
     * [rotacao] dada (a da câmera, `ImageInfo.rotationDegrees`) ou pelo EXIF.
     */
    fun decodificar(bytes: ByteArray, rotacao: Int? = null): Bitmap? {
        val limites = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, limites)
        if (limites.outWidth <= 0 || limites.outHeight <= 0) return null
        val opcoes = BitmapFactory.Options().apply { inSampleSize = amostraParaDecodificar(limites.outWidth, limites.outHeight) }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opcoes) ?: return null
        if (rotacao != null) return endireitar(bitmap, rotacao, espelhada = false)
        val orientacao = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return endireitar(bitmap, orientacao)
    }

    /** (graus no sentido horário, espelhada) de cada orientação EXIF: espelhar primeiro, girar depois. */
    fun grausEEspelhoDoExif(orientacao: Int): Pair<Int, Boolean> = when (orientacao) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> 0 to true
        ExifInterface.ORIENTATION_ROTATE_180 -> 180 to false
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180 to true
        ExifInterface.ORIENTATION_TRANSPOSE -> 270 to true
        ExifInterface.ORIENTATION_ROTATE_90 -> 90 to false
        ExifInterface.ORIENTATION_TRANSVERSE -> 90 to true
        ExifInterface.ORIENTATION_ROTATE_270 -> 270 to false
        else -> 0 to false
    }

    /** Deixa de pé uma imagem com a [orientacao] EXIF (1 a 8). */
    fun endireitar(bitmap: Bitmap, orientacao: Int): Bitmap {
        val (graus, espelhada) = grausEEspelhoDoExif(orientacao)
        return endireitar(bitmap, graus, espelhada)
    }

    /**
     * Espelha (na horizontal) **antes** e gira [graus] no sentido horário
     * depois: é a ordem que reproduz as orientações EXIF 5 e 7 (espelhadas e
     * giradas). Giros de 90° em 90° mapeiam pixel em pixel: sem filtro.
     */
    fun endireitar(bitmap: Bitmap, graus: Int, espelhada: Boolean): Bitmap {
        val normalizado = ((graus % 360) + 360) % 360
        if (normalizado == 0 && !espelhada) return bitmap
        val matriz = Matrix()
        if (espelhada) matriz.postScale(-1f, 1f)
        if (normalizado != 0) matriz.postRotate(normalizado.toFloat())
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matriz, false)
    }

    /** O arquivo escolhido em "Fotos" ou "Arquivos". */
    sealed interface Arquivo {
        class Imagem(val bitmap: Bitmap) : Arquivo
        class Pdf(val bytes: ByteArray) : Arquivo {
            override fun toString() = "Pdf(***)"
        }
        data class Erro(val frase: String) : Arquivo
    }

    /** Lê o [uri] pelo `ContentResolver` (nunca por caminho). */
    fun abrir(resolver: ContentResolver, uri: Uri): Arquivo = abrir(
        tipo = runCatching { resolver.getType(uri) }.getOrNull(),
        abrirFluxo = { resolver.openInputStream(uri) },
    )

    /**
     * PDF até 9 MB (lê no máximo [TAMANHO_MAXIMO] + 1 bytes); imagem decodificada
     * por [decodificar]. O tipo vem do [tipo] e, na falta, dos primeiros bytes (`%PDF`).
     */
    fun abrir(
        tipo: String?,
        abrirFluxo: () -> InputStream?,
        decodificarImagem: (ByteArray) -> Bitmap? = { decodificar(it) },
    ): Arquivo {
        val lido: Pair<ByteArray, Boolean> = try {
            val entrada = abrirFluxo() ?: return Arquivo.Erro(ERRO_LER)
            entrada.use { fluxo ->
                val inicio = lerLimitado(fluxo, TAMANHO_MAXIMO)
                val ehPdf = tipo == MIME_PDF || (tipo?.startsWith("image/") != true && comecaComPdf(inicio))
                val dados = if (!ehPdf && inicio.size > TAMANHO_MAXIMO) {
                    lerLimitado(fluxo, LIMITE_LEITURA_IMAGEM, inicio)
                } else {
                    inicio
                }
                dados to ehPdf
            }
        } catch (e: Exception) {
            return Arquivo.Erro(ERRO_LER)
        }
        val (dados, ehPdf) = lido
        if (ehPdf) {
            return if (dados.size > TAMANHO_MAXIMO) Arquivo.Erro(ERRO_PDF_GRANDE) else Arquivo.Pdf(dados)
        }
        if (dados.size > LIMITE_LEITURA_IMAGEM) return Arquivo.Erro(ERRO_IMAGEM)
        val bitmap = try {
            decodificarImagem(dados)
        } catch (e: Exception) {
            null
        } ?: return Arquivo.Erro(ERRO_IMAGEM)
        return Arquivo.Imagem(bitmap)
    }

    /**
     * Lê de [entrada] até passar de [limite]: devolve no máximo `limite + 1`
     * bytes (contando os de [inicio]). Tamanho `limite + 1` = o arquivo passa
     * do limite. Um arquivo enorme nunca vai inteiro para a memória.
     */
    fun lerLimitado(entrada: InputStream, limite: Int, inicio: ByteArray = ByteArray(0)): ByteArray {
        val teto = limite.toLong() + 1
        val saida = ByteArrayOutputStream(min(teto, 64L * 1024).toInt())
        saida.write(inicio, 0, min(inicio.size.toLong(), teto).toInt())
        val buffer = ByteArray(64 * 1024)
        while (saida.size() < teto) {
            val falta = min(buffer.size.toLong(), teto - saida.size()).toInt()
            val lidos = entrada.read(buffer, 0, falta)
            if (lidos < 0) break
            saida.write(buffer, 0, lidos)
        }
        return saida.toByteArray()
    }

    private fun comecaComPdf(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()

    const val MIME_JPEG = "image/jpeg"
    const val MIME_PDF = "application/pdf"
}
