package br.com.softspend.app.services

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O caminho da chave de verdade (AndroidKeyStore) que guarda todos os
 * comprovantes — os testes no PC usam a [ArmazemDeChaveEmMemoria] de
 * software, então isto só roda em emulador ou aparelho. Alias de teste,
 * nunca o [ArmazemDeChaveKeystore.ALIAS] de verdade.
 */
@RunWith(AndroidJUnit4::class)
class ArmazemDeChaveKeystoreTest {
    private val contexto = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "softspend.comprovante.teste"
    private lateinit var armazem: ArmazemDeChaveKeystore
    private lateinit var raiz: File

    @Before fun preparar() {
        apagarChave()
        armazem = ArmazemDeChaveKeystore(alias)
        raiz = File(contexto.cacheDir, "notas-teste")
        raiz.deleteRecursively()
    }

    @After fun limpar() {
        apagarChave()
        raiz.deleteRecursively()
    }

    private fun apagarChave() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)

    @Test fun semAliasBuscarDevolveNaoExiste() {
        assertEquals(ResultadoBuscaChave.NaoExiste, armazem.buscar())
    }

    @Test fun criarDepoisBuscarDevolveAchou() {
        armazem.criar()
        assertTrue(armazem.buscar() is ResultadoBuscaChave.Achou)
    }

    /** A segunda [ArmazemDeChaveKeystore.criar] acha a do alias: cifra com uma, decifra com a outra. */
    @Test fun criarDuasVezesDevolveAMesmaChave() {
        val primeira = armazem.criar()
        val segunda = armazem.criar()
        val dados = "nota".encodeToByteArray()

        val cifra = Cipher.getInstance("AES/GCM/NoPadding")
        cifra.init(Cipher.ENCRYPT_MODE, primeira)
        val combinado = cifra.iv + cifra.doFinal(dados)

        val decifra = Cipher.getInstance("AES/GCM/NoPadding")
        decifra.init(Cipher.DECRYPT_MODE, segunda, GCMParameterSpec(128, combinado, 0, cifra.iv.size))
        assertArrayEquals(dados, decifra.doFinal(combinado, cifra.iv.size, combinado.size - cifra.iv.size))
    }

    /** O formato no aparelho: `nonce(12) ‖ cifrado ‖ tag(16)`; ida e volta de 1 MB. */
    @Test fun comprovanteCryptoIdaEVoltaDeImagemDeUmMegaEIvDe12Bytes() {
        val imagem = ByteArray(1024 * 1024).also { SecureRandom().nextBytes(it) }
        val crypto = ComprovanteCrypto(armazem, registrar = {})

        val cifrado = crypto.criptografar(imagem)
        assertEquals(imagem.size + ComprovanteCrypto.NONCE + ComprovanteCrypto.TAG, cifrado.size)
        val aberta = crypto.descriptografar(cifrado) as? ResultadoLeitura.Aberta
            ?: throw AssertionError("a nota devia abrir")
        assertArrayEquals(imagem, aberta.bytes)

        val chave = (armazem.buscar() as ResultadoBuscaChave.Achou).chave
        val cifra = Cipher.getInstance("AES/GCM/NoPadding")
        cifra.init(Cipher.ENCRYPT_MODE, chave)
        assertEquals(12, cifra.iv.size)
    }

    /** O nonce é novo a cada cifra: o mesmo conteúdo cifrado duas vezes dá bytes diferentes. */
    @Test fun duasCifrasDoMesmoConteudoDiferem() {
        val crypto = ComprovanteCrypto(armazem, registrar = {})
        val a = crypto.criptografar("igual".encodeToByteArray())
        val b = crypto.criptografar("igual".encodeToByteArray())
        assertFalse(a.contentEquals(b))
    }

    /**
     * Regressão do Android 8 (API 26): o `doFinal` de uma vez do Keystore
     * trunca entradas acima de 128 KiB e devolve um GCM válido só do pedaço —
     * a nota ia para o disco cortada sem erro. Pelo caminho de verdade
     * (`NotasCifradas` no arquivo), 200 KiB têm que abrir por inteiro.
     */
    @Test fun notaAcimaDe128KbGravadaNoArquivoAbreInteira() {
        val imagem = ByteArray(200 * 1024).also { SecureRandom().nextBytes(it) }
        val notas = NotasCifradas(raiz, ComprovanteCrypto(armazem, registrar = {}), registrar = {})
        val ponteiro = notas.gravar("u1", imagem)

        val arquivo = File(notas.pasta("u1"), NotasCifradas.uuidDoPonteiro(ponteiro).toString() + ".enc")
        assertEquals(imagem.size + ComprovanteCrypto.NONCE + ComprovanteCrypto.TAG, arquivo.length().toInt())

        val aberta = notas.ler("u1", ponteiro) as? ResultadoLeitura.Aberta
            ?: throw AssertionError("a nota devia abrir")
        assertArrayEquals(imagem, aberta.bytes)
    }

    @Test fun arquivoDaNotaNaoGuardaOTextoClaro() {
        val notas = NotasCifradas(raiz, ComprovanteCrypto(armazem, registrar = {}), registrar = {})
        val ponteiro = notas.gravar("u1", "segredo de teste".encodeToByteArray())

        val arquivo = File(notas.pasta("u1"), NotasCifradas.uuidDoPonteiro(ponteiro).toString() + ".enc")
        assertTrue(arquivo.isFile)
        val bruto = String(arquivo.readBytes(), Charsets.ISO_8859_1)
        assertFalse(bruto.contains("segredo"))
    }

    /** Chave apagada: ler devolve "não abre" sem lançar e sem criar outra chave sozinho. */
    @Test fun semAliasLerNotaNaoCriaChaveNemLanca() {
        val notas = NotasCifradas(raiz, ComprovanteCrypto(armazem, registrar = {}), registrar = {})
        val ponteiro = notas.gravar("u1", "nota".encodeToByteArray())

        apagarChave()

        assertEquals(ResultadoLeitura.NaoAbre, notas.ler("u1", ponteiro))
        assertEquals(ResultadoBuscaChave.NaoExiste, armazem.buscar())
    }
}
