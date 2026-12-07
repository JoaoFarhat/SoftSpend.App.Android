package br.com.softspend.app.services

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * As 8 orientações EXIF (docs/comprovante-android.md §4.2): a foto fica de pé
 * na nota guardada e no que o OCR lê. Uma imagem 3 × 2 com um pixel marcado
 * no canto de cima à direita (2, 0); cada orientação diz onde ele tem de
 * aparecer depois de endireitar. As espelhadas e giradas (5 e 7) só acertam
 * espelhando antes de girar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrientacaoExifTest {

    private val marca = Color.RED

    private fun imagemMarcada(): Bitmap =
        Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(2, 0, marca)
        }

    /** Endireita a imagem marcada e confere o tamanho final e onde a marca foi parar (e só lá). */
    private fun conferir(orientacao: Int, largura: Int, altura: Int, x: Int, y: Int) {
        val pronta = NotaFiscal.endireitar(imagemMarcada(), orientacao)
        assertEquals("largura na orientação $orientacao", largura, pronta.width)
        assertEquals("altura na orientação $orientacao", altura, pronta.height)
        for (px in 0 until pronta.width) {
            for (py in 0 until pronta.height) {
                val esperado = if (px == x && py == y) marca else Color.BLACK
                assertEquals("pixel ($px, $py) na orientação $orientacao", esperado, pronta.getPixel(px, py))
            }
        }
    }

    @Test fun orientacao1Normal() = conferir(ExifInterface.ORIENTATION_NORMAL, 3, 2, 2, 0)

    @Test fun orientacao2EspelhadaNaHorizontal() = conferir(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, 3, 2, 0, 0)

    @Test fun orientacao3Girada180() = conferir(ExifInterface.ORIENTATION_ROTATE_180, 3, 2, 0, 1)

    @Test fun orientacao4EspelhadaNaVertical() = conferir(ExifInterface.ORIENTATION_FLIP_VERTICAL, 3, 2, 2, 1)

    /** Transposta: (x, y) → (y, x). */
    @Test fun orientacao5Transposta() = conferir(ExifInterface.ORIENTATION_TRANSPOSE, 2, 3, 0, 2)

    /** 90° no sentido horário: (x, y) → (altura − 1 − y, x). */
    @Test fun orientacao6Girada90() = conferir(ExifInterface.ORIENTATION_ROTATE_90, 2, 3, 1, 2)

    /** Transversa: (x, y) → (altura − 1 − y, largura − 1 − x). */
    @Test fun orientacao7Transversa() = conferir(ExifInterface.ORIENTATION_TRANSVERSE, 2, 3, 1, 0)

    /** 270° no sentido horário: (x, y) → (y, largura − 1 − x). */
    @Test fun orientacao8Girada270() = conferir(ExifInterface.ORIENTATION_ROTATE_270, 2, 3, 0, 0)

    /** Orientação desconhecida ou ausente: a imagem fica como está (o mesmo objeto). */
    @Test fun orientacaoDesconhecidaNaoMexe() {
        val imagem = imagemMarcada()
        assertEquals(imagem, NotaFiscal.endireitar(imagem, ExifInterface.ORIENTATION_UNDEFINED))
        assertEquals(imagem, NotaFiscal.endireitar(imagem, 42))
    }

    /** A rotação da câmera (`ImageInfo.rotationDegrees`) gira sem espelhar. */
    @Test fun rotacaoDaCameraGiraSemEspelhar() {
        val pronta = NotaFiscal.endireitar(imagemMarcada(), 90, espelhada = false)
        assertEquals(2, pronta.width)
        assertEquals(marca, pronta.getPixel(1, 2))
    }
}
