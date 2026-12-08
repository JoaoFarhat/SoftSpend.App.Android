package br.com.softspend.app.services

import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `ArquivoFatura` (docs/comprovante-android.md §9.2 e §12.5): tipo pela
 * extensão, vazio, tamanho por tipo e leitura limitada (um arquivo enorme não
 * estoura a memória).
 */
class ArquivoFaturaTest {

    private fun erroDe(bloco: () -> Unit): ArquivoFatura.Erro {
        try {
            bloco()
        } catch (e: ArquivoFatura.Erro) {
            return e
        }
        fail("devia lançar ArquivoFatura.Erro")
        throw IllegalStateException()
    }

    @Test fun tipoVemDaExtensaoSemDiferenciarMaiusculas() {
        assertEquals(ArquivoFatura.Tipo.PDF to ArquivoFatura.TAMANHO_MAXIMO_PDF, ArquivoFatura.tipoELimite("FATURA NOV.PDF"))
        assertEquals(ArquivoFatura.Tipo.OFX to ArquivoFatura.TAMANHO_MAXIMO_TEXTO, ArquivoFatura.tipoELimite("extrato.Ofx"))
        assertEquals(ArquivoFatura.Tipo.CSV to ArquivoFatura.TAMANHO_MAXIMO_TEXTO, ArquivoFatura.tipoELimite("fatura.csv"))
        assertNull(ArquivoFatura.tipoELimite("fatura.pdf.jpg"))
        assertNull(ArquivoFatura.tipoELimite("fatura"))
        assertNull(ArquivoFatura.tipoELimite("fatura.txt"))
    }

    @Test fun mimeDeCadaTipo() {
        assertEquals("application/pdf", ArquivoFatura.Tipo.PDF.mime)
        assertEquals("application/octet-stream", ArquivoFatura.Tipo.OFX.mime)
        assertEquals("text/csv", ArquivoFatura.Tipo.CSV.mime)
    }

    @Test fun vazioVemAntesDoTipo() {
        // A ordem do iOS: vazio, depois tipo, depois tamanho.
        assertEquals(ArquivoFatura.Erro.Vazio, erroDe { ArquivoFatura.validar(ByteArray(0), "foto.jpg") })
        assertEquals(ArquivoFatura.Erro.TipoInvalido, erroDe { ArquivoFatura.validar(ByteArray(1), "foto.jpg") })
    }

    @Test fun limitesPorTipo() {
        assertEquals(ArquivoFatura.Tipo.CSV, ArquivoFatura.validar(ByteArray(ArquivoFatura.TAMANHO_MAXIMO_TEXTO), "f.csv"))
        assertEquals(
            ArquivoFatura.Erro.MuitoGrande(2),
            erroDe { ArquivoFatura.validar(ByteArray(ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1), "f.csv") },
        )
        // 3 MB de PDF passa; 3 MB de OFX não.
        assertEquals(ArquivoFatura.Tipo.PDF, ArquivoFatura.validar(ByteArray(3 * 1024 * 1024), "f.pdf"))
        assertEquals(ArquivoFatura.Erro.MuitoGrande(2), erroDe { ArquivoFatura.validar(ByteArray(3 * 1024 * 1024), "f.ofx") })
    }

    @Test fun frasesDoIos() {
        assertEquals("Não foi possível ler o arquivo escolhido.", ArquivoFatura.Erro.Ilegivel.message)
        assertEquals("O arquivo está vazio.", ArquivoFatura.Erro.Vazio.message)
        assertEquals("Formato não reconhecido. Envie a fatura em PDF, OFX ou CSV.", ArquivoFatura.Erro.TipoInvalido.message)
        assertEquals("O arquivo passa do tamanho máximo (10 MB).", ArquivoFatura.Erro.MuitoGrande(10).message)
    }

    /** Uma fonte sem fim: a leitura para no limite pedido e não lê nem um byte além. */
    @Test fun leituraLimitadaNaoPassaDoLimite() {
        var lidos = 0L
        val semFim = object : InputStream() {
            override fun read(): Int { lidos++; return 7 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(7, off, off + len)
                lidos += len
                return len
            }
        }

        val dados = ArquivoFatura.lerAteLimite(semFim, ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1)

        assertEquals(ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1, dados.size)
        assertEquals((ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1).toLong(), lidos)
        // Com o limite + 1 em mãos, o validar recusa sem ter lido o arquivo todo.
        assertEquals(ArquivoFatura.Erro.MuitoGrande(2), erroDe { ArquivoFatura.validar(dados, "fatura.ofx") })
    }

    @Test fun leituraDeArquivoPequenoDevolveTudo() {
        val bytes = "OFXHEADER:100".encodeToByteArray()
        assertArrayEquals(bytes, ArquivoFatura.lerAteLimite(bytes.inputStream(), ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1))
        assertTrue(ArquivoFatura.lerAteLimite(ByteArray(0).inputStream(), 10).isEmpty())
    }

    @Test fun abertoNaoMostraOConteudoNoToString() {
        val aberto = ArquivoFatura.Aberto("SEGREDO".encodeToByteArray(), ArquivoFatura.Tipo.CSV, "fatura de joao.csv")
        assertTrue(!aberto.toString().contains("SEGREDO") && !aberto.toString().contains("joao"))
    }

    @Test fun seletorAceitaOsTiposDaFatura() {
        val tipos = ArquivoFatura.TIPOS_DO_SELETOR.toSet()
        assertEquals(
            setOf(
                "application/pdf", "text/csv", "text/comma-separated-values", "text/plain",
                "application/x-ofx", "application/octet-stream",
            ),
            tipos,
        )
    }
}
