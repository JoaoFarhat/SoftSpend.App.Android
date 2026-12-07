package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.ComprovanteCifrado
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * As notas em arquivo (docs/comprovante-android.md §4.1 e §12.1): o arquivo é
 * `comprovantes/<userId>/<ponteiro>.enc`, cifrado; a escrita é atômica (disco
 * cheio não deixa nada pela metade); a varredura nunca apaga o que uma linha aponta.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotasCifradasTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val raiz: File = contexto.noBackupFilesDir
    private val armazem = ArmazemDeChaveEmMemoria()
    private val crypto = ComprovanteCrypto(armazem, registrar = {})
    private val notas = NotasCifradas(raiz, crypto, registrar = {})
    private val agora = Instant.parse("2026-12-07T12:00:00Z")

    private fun arquivoDo(ponteiro: ComprovanteCifrado, userId: String = "u1"): File =
        File(notas.pasta(userId), NotasCifradas.uuidDoPonteiro(ponteiro).toString() + ".enc")

    @Test fun gravaArquivoCifradoEDevolveOPonteiro() {
        val foto = CenarioDeNota.foto()

        val ponteiro = notas.gravar("u1", foto)

        assertEquals(16, ponteiro.bytes.size)
        val arquivo = arquivoDo(ponteiro)
        assertTrue(arquivo.isFile)
        assertEquals(File(File(raiz, "comprovantes"), "u1"), arquivo.parentFile)
        assertFalse(arquivo.readBytes().contentEquals(foto))
        val lida = notas.ler("u1", ponteiro)
        assertArrayEquals(foto, (lida as ResultadoLeitura.Aberta).bytes)
    }

    @Test fun cadaAnexoGanhaUmPonteiroNovo() {
        val a = notas.gravar("u1", byteArrayOf(1))
        val b = notas.gravar("u1", byteArrayOf(1))
        assertFalse(a == b)
        assertEquals(2, notas.pasta("u1").listFiles()!!.size)
    }

    @Test fun ponteiroSemArquivoOuInvalidoNaoAbre() {
        assertEquals(ResultadoLeitura.NaoAbre, notas.ler("u1", NotasCifradas.ponteiroDe(UUID.randomUUID())))
        // Bytes antigos que não são ponteiro (16 bytes): não abre, sem exceção.
        assertEquals(ResultadoLeitura.NaoAbre, notas.ler("u1", ComprovanteCifrado(byteArrayOf(1, 2, 3))))
    }

    @Test fun arquivoDeOutroUsuarioNaoAbreNaPastaDeste() {
        val ponteiro = notas.gravar("u1", byteArrayOf(9))
        assertEquals(ResultadoLeitura.NaoAbre, notas.ler("u2", ponteiro))
    }

    /** Disco cheio na troca atômica: vira a recusa "sem espaço" e não sobra arquivo (nem `.tmp`). */
    @Test fun discoCheioNaoDeixaArquivoPelaMetade() {
        val cheio = NotasCifradas(raiz, crypto, registrar = {}, trocar = { _, _ ->
            throw IOException("write failed: ENOSPC (No space left on device)")
        })

        try {
            cheio.gravar("u1", CenarioDeNota.foto())
            fail("devia recusar por falta de espaço")
        } catch (e: ErroSemEspaco) {
            // esperado
        }
        assertEquals(emptyList<String>(), cheio.pasta("u1").list().orEmpty().toList())
    }

    /** Outra falha de escrita: "não foi possível proteger", e nada fica no disco. */
    @Test fun falhaDeEscritaEhFalhaAoProteger() {
        val quebrado = NotasCifradas(raiz, crypto, registrar = {}, trocar = { _, _ -> throw IOException("EIO") })

        try {
            quebrado.gravar("u1", byteArrayOf(1))
            fail("devia falhar ao proteger")
        } catch (e: ErroDeComprovante.FalhaAoProteger) {
            // esperado
        }
        assertEquals(emptyList<String>(), quebrado.pasta("u1").list().orEmpty().toList())
    }

    /** A cifra falhou (Keystore ocupado): nada é escrito. */
    @Test fun cifraQueFalhaNaoEscreveNada() {
        armazem.falhasDeLeitura = 2
        try {
            notas.gravar("u1", byteArrayOf(1))
            fail("devia falhar ao proteger")
        } catch (e: ErroDeComprovante.FalhaAoProteger) {
            // esperado
        }
        assertFalse(notas.pasta("u1").exists() && notas.pasta("u1").list()!!.isNotEmpty())
    }

    @Test fun copiarCriaOutroArquivoQueAbreSozinho() {
        val original = notas.gravar("u1", "nota".encodeToByteArray())

        val copia = assertNotNullAndReturn(notas.copiar("u1", original))

        assertFalse(copia == original)
        notas.apagar("u1", original)
        assertEquals("nota", (notas.ler("u1", copia) as ResultadoLeitura.Aberta).bytes.decodeToString())
        assertNull(notas.copiar("u1", NotasCifradas.ponteiroDe(UUID.randomUUID())))
    }

    @Test fun apagarTiraOArquivo() {
        val ponteiro = notas.gravar("u1", byteArrayOf(1))
        notas.apagar("u1", ponteiro)
        assertFalse(arquivoDo(ponteiro).exists())
        // Apagar de novo (ou um ponteiro inválido) não lança.
        notas.apagar("u1", ponteiro)
        notas.apagar("u1", ComprovanteCifrado(byteArrayOf(1)))
    }

    /**
     * A varredura apaga o `.enc` velho que nenhuma linha aponta e o `.tmp`
     * velho; nunca o que uma linha aponta (mesmo que não abra), nem arquivo
     * recente (pode ser um anexo com a linha ainda sendo gravada).
     */
    @Test fun varreduraApagaOrfaoETmpVelhoENuncaOQueALinhaAponta() {
        val vivo = notas.gravar("u1", byteArrayOf(1))
        val orfao = notas.gravar("u1", byteArrayOf(2))
        val orfaoRecente = notas.gravar("u1", byteArrayOf(3))
        // Um ponteiro vivo cujo arquivo nem abre (lixo): fica.
        val ilegivel = NotasCifradas.ponteiroDe(UUID.randomUUID())
        arquivoDo(ilegivel).writeBytes(byteArrayOf(0, 0, 0))
        val tmpVelho = File(notas.pasta("u1"), "${UUID.randomUUID()}.enc.tmp").apply { writeBytes(byteArrayOf(4)) }
        val tmpNovo = File(notas.pasta("u1"), "${UUID.randomUUID()}.enc.tmp").apply { writeBytes(byteArrayOf(5)) }
        val estranho = File(notas.pasta("u1"), "leia-me.txt").apply { writeText("não é nota") }
        val velho = agora.minusSeconds(2 * 3600).toEpochMilli()
        val novo = agora.minusSeconds(60).toEpochMilli()
        listOf(arquivoDo(vivo), arquivoDo(orfao), arquivoDo(ilegivel), tmpVelho, estranho).forEach { it.setLastModified(velho) }
        listOf(arquivoDo(orfaoRecente), tmpNovo).forEach { it.setLastModified(novo) }

        val apagados = notas.varrerOrfaos("u1", listOf(vivo, ilegivel), agora)

        assertEquals(2, apagados)
        assertTrue(arquivoDo(vivo).exists())
        assertTrue(arquivoDo(ilegivel).exists())
        assertFalse(arquivoDo(orfao).exists())
        assertFalse(tmpVelho.exists())
        assertTrue(arquivoDo(orfaoRecente).exists())
        assertTrue(tmpNovo.exists())
        assertTrue(estranho.exists())
    }

    /** A varredura é por usuário: a pasta de outra conta do aparelho não é tocada. */
    @Test fun varreduraNaoTocaOutroUsuario() {
        val deOutro = notas.gravar("u2", byteArrayOf(1))
        arquivoDo(deOutro, "u2").setLastModified(agora.minusSeconds(7200).toEpochMilli())

        notas.varrerOrfaos("u1", emptyList(), agora)

        assertTrue(arquivoDo(deOutro, "u2").exists())
    }

    @Test fun apagarDoUsuarioTiraSoAPastaDele() {
        notas.gravar("u1", byteArrayOf(1))
        val deOutro = notas.gravar("u2", byteArrayOf(2))

        assertTrue(NotasCifradas.apagarDoUsuario(raiz, "u1"))

        assertFalse(notas.pasta("u1").exists())
        assertTrue(arquivoDo(deOutro, "u2").exists())
    }

    @Test fun userIdViraNomeDePastaSeguro() {
        val pasta = NotasCifradas.pastaDoUsuario(raiz, "../../fora")
        assertEquals(File(raiz, "comprovantes"), pasta.parentFile)
    }

    @Test fun ponteiroIdaEVolta() {
        val id = UUID.randomUUID()
        assertEquals(id, NotasCifradas.uuidDoPonteiro(NotasCifradas.ponteiroDe(id)))
    }

    private fun <T> assertNotNullAndReturn(valor: T?): T {
        assertNotNull(valor)
        return valor!!
    }
}
