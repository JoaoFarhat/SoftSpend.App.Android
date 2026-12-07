package br.com.softspend.app.services

import android.graphics.Bitmap
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `NotaFiscal` (docs/comprovante-android.md §4.2 e §12.2): a nota guardada só
 * perde resolução em último caso, a cópia da leitura tem no máximo 1280 px, a
 * leitura de arquivo nunca passa do limite e o EXIF não é copiado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotaFiscalTest {

    /**
     * Imagem falsa: o JPEG tem `largura × altura × qualidade / [divisor]`
     * bytes (cresce com a resolução e com a qualidade, como um JPEG de verdade).
     */
    private class ImagemFalsa(
        override val largura: Int,
        override val altura: Int,
        private val divisor: Int = 10,
        val registro: MutableList<String> = mutableListOf(),
    ) : NotaFiscal.ImagemCodificavel {
        override fun jpeg(qualidade: Int): ByteArray {
            registro += "jpeg ${largura}x$altura q$qualidade"
            return ByteArray((largura.toLong() * altura * qualidade / divisor).toInt())
        }

        override fun escalonada(fator: Double): NotaFiscal.ImagemCodificavel? {
            val l = (largura * fator).toInt()
            val a = (altura * fator).toInt()
            if (l < NotaFiscal.LADO_MINIMO || a < NotaFiscal.LADO_MINIMO) return null
            registro += "escala ${l}x$a"
            return ImagemFalsa(l, a, divisor, registro)
        }
    }

    /** Fluxo sem fim que conta quantos bytes entregou. */
    private class FluxoContado(private val total: Long = Long.MAX_VALUE, private val inicio: ByteArray = ByteArray(0)) : InputStream() {
        var lidos = 0L
            private set

        override fun read(): Int {
            if (lidos >= total) return -1
            val b = if (lidos < inicio.size) inicio[lidos.toInt()].toInt() and 0xFF else 'x'.code
            lidos++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (lidos >= total) return -1
            var n = 0
            // O começo byte a byte; o resto em bloco (o teste lê dezenas de MB).
            while (n < len && lidos < total && lidos < inicio.size) {
                b[off + n] = read().toByte()
                n++
            }
            val bloco = minOf((len - n).toLong(), total - lidos).toInt()
            java.util.Arrays.fill(b, off + n, off + n + bloco, 'x'.code.toByte())
            lidos += bloco
            return n + bloco
        }
    }

    // region codificar

    @Test fun imagemQueCabeSaiComQualidade95SemReduzir() {
        // 1000 × 1000 com divisor 11: ~8,6 MB em q95 — cabe nos 9 MiB de uma vez.
        val imagem = ImagemFalsa(1000, 1000, divisor = 11)

        val dados = NotaFiscal.codificar(imagem)

        assertNotNull(dados)
        assertEquals(listOf("jpeg 1000x1000 q95"), imagem.registro)
    }

    /** Não cabe: desce a qualidade 95 → 80 → 65 → 50 → 40 e só então reduz a resolução em 0,75 até caber. */
    @Test fun imagemQueNaoCabeDesceQualidadeEDepoisResolucao() {
        // 2000 × 1500: 28,5 MB em 95, 12 MB em 40 (ainda passa), 6,75 MB em 1500 × 1125.
        val imagem = ImagemFalsa(2000, 1500)

        val dados = NotaFiscal.codificar(imagem)

        assertNotNull(dados)
        assertTrue(dados!!.size <= NotaFiscal.TAMANHO_MAXIMO)
        assertEquals(
            listOf(
                "jpeg 2000x1500 q95", "jpeg 2000x1500 q80", "jpeg 2000x1500 q65", "jpeg 2000x1500 q50", "jpeg 2000x1500 q40",
                "escala 1500x1125", "jpeg 1500x1125 q40",
            ),
            imagem.registro,
        )
    }

    @Test fun imagemMinusculaDevolveNull() {
        assertNull(NotaFiscal.codificar(ImagemFalsa(0, 0)))
        // Uma imagem que não cabe nem encolhida até o mínimo também não vira nota.
        assertNull(NotaFiscal.codificar(DeTamanhoFixo(ImagemFalsa(100, 100))))
    }

    /** JPEG sempre maior que o teto, de qualquer tamanho: encolhe até o mínimo e desiste. */
    private class DeTamanhoFixo(private val base: ImagemFalsa) : NotaFiscal.ImagemCodificavel by base {
        override fun jpeg(qualidade: Int): ByteArray = ByteArray(NotaFiscal.TAMANHO_MAXIMO + 1)
        override fun escalonada(fator: Double): NotaFiscal.ImagemCodificavel? = base.escalonada(fator)?.let {
            DeTamanhoFixo(it as ImagemFalsa)
        }
    }

    /** Recodificar em JPEG não leva o EXIF (nem o GPS): o `Bitmap.compress` não escreve metadados. */
    @Test fun exifNaoECopiado() {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val dados = NotaFiscal.codificar(bitmap)
        assertNotNull(dados)
        assertFalse(contem(dados!!, "Exif".encodeToByteArray()))
        assertFalse(contem(dados, "GPS".encodeToByteArray()))
    }

    // endregion

    // region Leitura (OCR) e decodificação

    @Test fun comprimirParaOCRLimitaOMaiorLadoA1280() {
        assertEquals(1280 to 960, NotaFiscal.dimensoesParaOCR(4000, 3000))
        assertEquals(960 to 1280, NotaFiscal.dimensoesParaOCR(3000, 4000))
        // Menor que o teto: não aumenta.
        assertEquals(800 to 600, NotaFiscal.dimensoesParaOCR(800, 600))
        assertNull(NotaFiscal.dimensoesParaOCR(0, 10))
        assertNotNull(NotaFiscal.comprimirParaOCR(Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)))
    }

    /** Uma foto de 20 000 px de lado decodifica com `inSampleSize` e fica com o maior lado ≤ 4096. */
    @Test fun imagemEnormeDecodificaComInSampleSize() {
        val amostra = NotaFiscal.amostraParaDecodificar(20_000, 15_000)
        assertEquals(8, amostra)
        assertTrue(20_000 / amostra <= NotaFiscal.LADO_MAXIMO_DECODIFICADO)
        assertEquals(1, NotaFiscal.amostraParaDecodificar(4096, 3000))
        assertEquals(2, NotaFiscal.amostraParaDecodificar(4097, 10))
    }

    // endregion

    // region abrir (Fotos e Arquivos)

    @Test fun pdfAte9MBAbre() {
        val pdf = "%PDF-1.7 nota".encodeToByteArray()
        val aberto = NotaFiscal.abrir("application/pdf", { pdf.inputStream() })
        assertTrue(aberto is NotaFiscal.Arquivo.Pdf)
        assertTrue((aberto as NotaFiscal.Arquivo.Pdf).bytes.contentEquals(pdf))
    }

    /** PDF acima de 9 MB: recusado sem ler o arquivo inteiro (no máximo `tamanhoMaximo + 1` bytes). */
    @Test fun pdfAcimaDe9MBRecusadoLendoNoMaximoOLimite() {
        val fluxo = FluxoContado(total = 50L * 1024 * 1024, inicio = "%PDF".encodeToByteArray())

        val aberto = NotaFiscal.abrir(null, { fluxo })

        assertEquals(NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_PDF_GRANDE), aberto)
        assertEquals(NotaFiscal.TAMANHO_MAXIMO + 1L, fluxo.lidos)
    }

    @Test fun tipoDesconhecidoComCabecalhoPdfEhPdf() {
        val aberto = NotaFiscal.abrir("application/octet-stream", { "%PDF-1.4".encodeToByteArray().inputStream() })
        assertTrue(aberto is NotaFiscal.Arquivo.Pdf)
    }

    @Test fun leituraLimitadaATamanhoMaisUm() {
        val fluxo = FluxoContado()
        val lidos = NotaFiscal.lerLimitado(fluxo, 100)
        assertEquals(101, lidos.size)
        assertEquals(101L, fluxo.lidos)

        val curto = NotaFiscal.lerLimitado("abc".encodeToByteArray().inputStream(), 100)
        assertEquals("abc", curto.decodeToString())
    }

    /** Imagem grande (mais que 9 MB) também tem teto: um arquivo gigante não vai inteiro para a memória. */
    @Test fun imagemGiganteTemTeto() {
        val fluxo = FluxoContado()
        val aberto = NotaFiscal.abrir("image/jpeg", { fluxo }, decodificarImagem = { throw AssertionError("não devia decodificar") })
        assertEquals(NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_IMAGEM), aberto)
        assertEquals(NotaFiscal.LIMITE_LEITURA_IMAGEM + 1L, fluxo.lidos)
    }

    @Test fun imagemQueNaoDecodificaEhNaoReconhecida() {
        val aberto = NotaFiscal.abrir("image/heic", { byteArrayOf(1, 2, 3).inputStream() }, decodificarImagem = { null })
        assertEquals(NotaFiscal.Arquivo.Erro("Arquivo de imagem não reconhecido."), aberto)
    }

    @Test fun imagemQueDecodificaAbre() {
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val aberto = NotaFiscal.abrir("image/jpeg", { byteArrayOf(1).inputStream() }, decodificarImagem = { bitmap })
        assertTrue(aberto is NotaFiscal.Arquivo.Imagem)
    }

    @Test fun falhaDeLeituraDizQueNaoLeu() {
        assertEquals(
            NotaFiscal.Arquivo.Erro("Não foi possível ler o arquivo escolhido."),
            NotaFiscal.abrir("image/jpeg", { throw IOException("sumiu") }),
        )
        assertEquals(NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER), NotaFiscal.abrir("image/jpeg", { null }))
    }

    @Test fun frasesIguaisAoIos() {
        assertEquals("O PDF passa do tamanho máximo permitido.", NotaFiscal.ERRO_PDF_GRANDE)
        assertEquals(9 * 1024 * 1024, NotaFiscal.TAMANHO_MAXIMO)
    }

    // endregion

    private fun contem(dados: ByteArray, trecho: ByteArray): Boolean =
        (0..dados.size - trecho.size).any { i -> trecho.indices.all { dados[i + it] == trecho[it] } }
}
