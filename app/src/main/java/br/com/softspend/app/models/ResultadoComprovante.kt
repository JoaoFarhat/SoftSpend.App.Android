package br.com.softspend.app.models

import android.graphics.Bitmap
import android.net.Uri

/**
 * O que a câmera do comprovante (ou o "Adicionar comprovante") devolve — o
 * `ResultadoComprovante` do iOS (docs/comprovante-android.md §7.3). A foto e o
 * arquivo ficam só em memória: nunca vão para log nem para estado salvo.
 */
sealed interface ResultadoComprovante {
    /** Foto tirada (câmera própria ou do sistema), já de pé (§4.2). */
    class Foto(val imagem: Bitmap) : ResultadoComprovante {
        override fun toString() = "Foto(***)"
    }

    /** Imagem ou PDF escolhido em "Fotos" ou "Arquivos": lido depois pelo `NotaFiscal.abrir`. */
    class Arquivo(val uri: Uri) : ResultadoComprovante {
        override fun toString() = "Arquivo(***)"
    }

    /** "Sem foto": tira a nota do rascunho. */
    data object SemFoto : ResultadoComprovante
}
