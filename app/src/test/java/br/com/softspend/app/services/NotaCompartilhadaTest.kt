package br.com.softspend.app.services

import android.content.Intent
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A validação pura da entrada pelo "Compartilhar" (regra 1 do plano): só um
 * arquivo `content` de outro app entra; todo o resto vira a frase única de
 * erro, sem mostrar o `Uri`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotaCompartilhadaTest {

    private val appId = "br.com.softspend.app"

    private fun aceita(uri: Uri): NotaCompartilhada.Resultado.Aceita {
        val resultado = NotaCompartilhada.validar(Intent.ACTION_SEND, listOf(uri), appId)
        assertTrue("$resultado", resultado is NotaCompartilhada.Resultado.Aceita)
        return resultado as NotaCompartilhada.Resultado.Aceita
    }

    private fun recusa(action: String?, uris: List<Uri>): NotaCompartilhada.Resultado.Recusada {
        val resultado = NotaCompartilhada.validar(action, uris, appId)
        assertEquals(NotaCompartilhada.Resultado.Recusada(NotaCompartilhada.ERRO_ABRIR), resultado)
        return resultado as NotaCompartilhada.Resultado.Recusada
    }

    @Test fun imagemDeOutroAppEntra() {
        val uri = Uri.parse("content://com.whatsapp.provider/media/foto-da-nota.jpg")

        val resultado = aceita(uri)

        assertEquals(uri, resultado.uri)
    }

    @Test fun pdfDeOutroAppEntra() {
        val uri = Uri.parse("content://com.google.android.gm.docs/recibo-da-hospedagem.pdf")

        val resultado = aceita(uri)

        assertEquals(uri, resultado.uri)
    }

    @Test fun documentoDeMidiaDoAndroidEntra() {
        val uri = Uri.parse("content://com.android.providers.media.documents/document/image%3A123")

        val resultado = aceita(uri)

        assertEquals(uri, resultado.uri)
    }

    @Test fun arquivoFileNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("file:///storage/emulated/0/Pictures/nota.jpg")))
    }

    @Test fun arquivoDoProprioAppNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://br.com.softspend.app.arquivos/relatorios/relatorio.pdf")))
    }

    @Test fun arquivoDoProprioAppComUsuarioNaAutoridadeNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://x@br.com.softspend.app.arquivos/a")))
    }

    @Test fun arquivoDoProprioAppEmMaiusculasNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://BR.COM.SOFTSPEND.APP.ARQUIVOS/a")))
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://X@BR.COM.SOFTSPEND.APP.ARQUIVOS/a")))
    }

    @Test fun usuarioNaAutoridadeNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://x@com.whatsapp.provider/media/foto.jpg")))
    }

    @Test fun autoridadeExatamenteDoAppNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://br.com.softspend.app/qualquer")))
    }

    @Test fun autoridadeQueComecaComOAppNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content://br.com.softspend.app.interno/arquivo")))
    }

    @Test fun doisArquivosNaoEntram() {
        val um = Uri.parse("content://com.whatsapp.provider/media/um.jpg")
        val outro = Uri.parse("content://com.whatsapp.provider/media/outro.jpg")

        recusa(Intent.ACTION_SEND, listOf(um, outro))
    }

    @Test fun semExtraStreamNaoEntra() {
        recusa(Intent.ACTION_SEND, emptyList())
    }

    @Test fun outraAcaoNaoEntra() {
        val uri = Uri.parse("content://com.whatsapp.provider/media/foto.jpg")

        recusa(Intent.ACTION_VIEW, listOf(uri))
        recusa(Intent.ACTION_SEND_MULTIPLE, listOf(uri))
        recusa(null, listOf(uri))
    }

    @Test fun uriSemAutoridadeNaoEntra() {
        recusa(Intent.ACTION_SEND, listOf(Uri.parse("content:///sem-autoridade")))
    }

    @Test fun toStringDoResultadoNuncaMostraOUri() {
        val uri = Uri.parse("content://com.whatsapp.provider/media/nota-secreta-123.jpg")
        val aceito = aceita(uri)
        val recusado = recusa(Intent.ACTION_VIEW, listOf(uri))

        assertFalse(aceito.toString().contains("nota-secreta-123"))
        assertFalse(aceito.toString().contains("com.whatsapp"))
        assertFalse(recusado.toString().contains("nota-secreta-123"))
        assertFalse(recusado.toString().contains("com.whatsapp"))
    }

    // MARK: destinoDaNota (regras 4, 6 e 7 do plano)

    private val ciclo = UUID.fromString("11111111-1111-1111-1111-111111111111")

    @Test fun semContaLevaParaEntrar() {
        assertEquals(DestinoDaNota.Entrar, destinoDaNota(logado = false, viagemDoInicio = ciclo, formularioAberto = false))
    }

    @Test fun semViagemLevaParaOInicioComAviso() {
        assertEquals(DestinoDaNota.InicioSemViagem, destinoDaNota(logado = true, viagemDoInicio = null, formularioAberto = false))
    }

    @Test fun comViagemLancaNaViagemDoInicio() {
        assertEquals(DestinoDaNota.Lancar(ciclo), destinoDaNota(logado = true, viagemDoInicio = ciclo, formularioAberto = false))
    }

    @Test fun comFormularioAbertoPerguntaAntesDeLancar() {
        assertEquals(DestinoDaNota.PerguntarDescarte, destinoDaNota(logado = true, viagemDoInicio = ciclo, formularioAberto = true))
    }

    @Test fun semViagemVemAntesDaPerguntaDeDescarte() {
        assertEquals(DestinoDaNota.InicioSemViagem, destinoDaNota(logado = true, viagemDoInicio = null, formularioAberto = true))
    }
}
