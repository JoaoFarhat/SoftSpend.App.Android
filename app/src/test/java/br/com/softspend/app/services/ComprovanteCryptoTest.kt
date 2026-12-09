package br.com.softspend.app.services

import java.security.SecureRandom
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `ComprovanteCryptoTests.swift` do iOS e o §12.1 de
 * docs/comprovante-android.md: a chave só é criada quando o Keystore diz que
 * não existe (falha passageira **nunca** cria outra chave), o formato é o
 * `combined` do CryptoKit e o que não abre vira [ResultadoLeitura.NaoAbre]
 * sem exceção.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ComprovanteCryptoTest {

    private val armazem = ArmazemDeChaveEmMemoria()
    private val crypto = ComprovanteCrypto(armazem, registrar = {})

    private fun abrir(cifrado: ByteArray, com: ComprovanteCrypto = crypto): ByteArray =
        (com.descriptografar(cifrado) as? ResultadoLeitura.Aberta)?.bytes
            ?: throw AssertionError("a nota devia abrir")

    // region A chave

    @Test fun semChaveCriaUmaEReutiliza() {
        val a = crypto.criptografar("um".encodeToByteArray())
        val chave = armazem.chave
        val b = crypto.criptografar("dois".encodeToByteArray())

        assertEquals(1, armazem.adicionadas.get())
        assertSame(chave, armazem.chave)
        assertEquals("um", abrir(a).decodeToString())
        assertEquals("dois", abrir(b).decodeToString())
    }

    @Test fun chaveExistenteEUsadaSemAdicionar() {
        val existente = ArmazemDeChaveEmMemoria.gerarChave()
        armazem.chave = existente

        val cifrado = crypto.criptografar(byteArrayOf(7, 8, 9))

        assertEquals(0, armazem.adicionadas.get())
        assertSame(existente, armazem.chave)
        assertArrayEquals(byteArrayOf(7, 8, 9), abrir(cifrado))
    }

    /** Outra chamada criou a chave entre o "não existe" e o "criar": vale a que está lá (o `errSecDuplicateItem`). */
    @Test fun chaveDuplicadaReleEUsaAExistente() {
        val daOutra = ArmazemDeChaveEmMemoria.gerarChave()
        armazem.antesDeCriar = { if (armazem.chave == null) armazem.chave = daOutra }

        val cifrado = crypto.criptografar("nota".encodeToByteArray())

        assertEquals(0, armazem.adicionadas.get())
        assertSame(daOutra, armazem.chave)
        assertEquals("nota", abrir(cifrado).decodeToString())
    }

    /** A câmera e o sync juntos, sem chave: acabam com uma chave só, e a nota de um abre no outro. */
    @Test fun duasChamadasJuntasAcabamComUmaChave() {
        val barreira = CyclicBarrier(2)
        armazem.antesDeCriar = { barreira.await(5, TimeUnit.SECONDS) }
        val camera = ComprovanteCrypto(armazem, registrar = {})
        val sync = ComprovanteCrypto(armazem, registrar = {})
        val executor = Executors.newFixedThreadPool(2)
        try {
            val a = executor.submit<ByteArray> { camera.criptografar("da câmera".encodeToByteArray()) }
            val b = executor.submit<ByteArray> { sync.criptografar("do sync".encodeToByteArray()) }
            val cifradoA = a.get(10, TimeUnit.SECONDS)
            val cifradoB = b.get(10, TimeUnit.SECONDS)

            assertEquals(1, armazem.adicionadas.get())
            assertEquals("da câmera", abrir(cifradoA, com = sync).decodeToString())
            assertEquals("do sync", abrir(cifradoB, com = camera).decodeToString())
        } finally {
            executor.shutdownNow()
        }
    }

    /** Keystore ocupado ao gravar: não cria chave nova (as notas antigas virariam lixo) e falha ao proteger. */
    @Test fun chaveIndisponivelLancaSemCriarOutra() {
        armazem.chave = ArmazemDeChaveEmMemoria.gerarChave()
        val antes = armazem.chave
        armazem.falhasDeLeitura = 2

        try {
            crypto.criptografar(byteArrayOf(1))
            fail("devia falhar ao proteger")
        } catch (e: ErroDeComprovante.FalhaAoProteger) {
            assertEquals(ErroDeComprovante.MENSAGEM_FALHA_AO_PROTEGER, e.message)
        }
        assertEquals(0, armazem.adicionadas.get())
        assertSame(antes, armazem.chave)
    }

    /** Falha passageira do Keystore nunca cria outra chave — nem quando ainda não há nenhuma. */
    @Test fun falhaPassageiraDoKeystoreNuncaCriaOutraChave() {
        armazem.falhasDeLeitura = 2

        try {
            crypto.criptografar(byteArrayOf(1))
            fail("devia falhar ao proteger")
        } catch (e: ErroDeComprovante.FalhaAoProteger) {
            // esperado
        }
        assertEquals(0, armazem.adicionadas.get())
        assertNull(armazem.chave)
    }

    /** Uma falha passageira seguida de leitura boa: repete uma vez e grava (e abre) sem erro. */
    @Test fun falhaPassageiraUnicaRepeteUmaVez() {
        armazem.chave = ArmazemDeChaveEmMemoria.gerarChave()
        armazem.falhasDeLeitura = 1
        val cifrado = crypto.criptografar("ok".encodeToByteArray())
        assertEquals(0, armazem.adicionadas.get())

        armazem.falhasDeLeitura = 1
        assertEquals("ok", abrir(cifrado).decodeToString())
    }

    /** Duas falhas seguidas na leitura: [ResultadoLeitura.Indisponivel], nunca "não abre". */
    @Test fun duasFalhasNaLeituraSaoIndisponivel() {
        armazem.chave = ArmazemDeChaveEmMemoria.gerarChave()
        val cifrado = crypto.criptografar("ok".encodeToByteArray())
        armazem.falhasDeLeitura = 2

        assertTrue(crypto.descriptografar(cifrado) is ResultadoLeitura.Indisponivel)
        assertEquals(0, armazem.adicionadas.get())
        // Passou o soluço: a mesma nota abre.
        assertEquals("ok", abrir(cifrado).decodeToString())
    }

    /** `UnrecoverableKeyException`: a chave não volta — gravar falha com `ChaveInutilizavel` e nada é criado. */
    @Test fun chaveQueNaoVoltaEhInutilizavel() {
        armazem.chave = ArmazemDeChaveEmMemoria.gerarChave()
        armazem.inutilizavel = true

        try {
            crypto.criptografar(byteArrayOf(1))
            fail("devia falhar ao proteger")
        } catch (e: ErroDeComprovante.FalhaAoProteger) {
            assertTrue(e.cause is ErroDeComprovante.ChaveInutilizavel)
        }
        assertEquals(0, armazem.adicionadas.get())
        assertEquals(ResultadoLeitura.NaoAbre, crypto.descriptografar(ByteArray(64)))
    }

    // endregion

    // region Formato e ida e volta

    @Test fun idaEVoltaDevolveOsMesmosBytes() {
        val nove = ByteArray(9 * 1024 * 1024).also { SecureRandom().nextBytes(it) }
        for (original in listOf(ByteArray(0), "pequeno".encodeToByteArray(), nove)) {
            val cifrado = crypto.criptografar(original)
            assertFalse(cifrado.contentEquals(original))
            assertEquals(original.size + 28, cifrado.size)
            assertArrayEquals(original, abrir(cifrado))
        }
    }

    @Test fun idaEVoltaNosTamanhosDeBordaDoPedaco() {
        armazem.chave = ArmazemDeChaveEmMemoria.gerarChave()
        for (tamanho in listOf(0, 1, 16_383, 16_384, 16_385, 32_768, 131_073)) {
            val original = ByteArray(tamanho) { indice -> (indice % 251).toByte() }

            val cifrado = crypto.criptografar(original)

            assertEquals("tamanho cifrado de $tamanho bytes", 12 + tamanho + 16, cifrado.size)
            assertArrayEquals("ida e volta de $tamanho bytes", original, abrir(cifrado))
        }
    }

    /** O formato é `nonce(12) ‖ cifrado ‖ tag(16)`: um vetor feito com `javax.crypto` puro abre, e o contrário. */
    @Test fun formatoIgualAoDoIos() {
        val chave = ArmazemDeChaveEmMemoria.gerarChave()
        armazem.chave = chave
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val puro = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, chave, GCMParameterSpec(128, nonce))
            nonce + doFinal("vetor".encodeToByteArray())
        }
        assertEquals("vetor", abrir(puro).decodeToString())

        val nosso = crypto.criptografar("de volta".encodeToByteArray())
        val aberto = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, chave, GCMParameterSpec(128, nosso, 0, 12))
            doFinal(nosso, 12, nosso.size - 12)
        }
        assertEquals("de volta", aberto.decodeToString())
    }

    /** O nonce é novo a cada nota: a mesma foto cifrada duas vezes dá bytes diferentes. */
    @Test fun nonceNovoACadaNota() {
        val a = crypto.criptografar("igual".encodeToByteArray())
        val b = crypto.criptografar("igual".encodeToByteArray())
        assertFalse(a.copyOfRange(0, 12).contentEquals(b.copyOfRange(0, 12)))
    }

    // endregion

    // region O que não abre

    @Test fun lerComprovanteDistingueChaveIndisponivelDeBytesIlegiveis() {
        val cifrado = crypto.criptografar("nota".encodeToByteArray())

        // Outra chave.
        val outra = ComprovanteCrypto(ArmazemDeChaveEmMemoria(ArmazemDeChaveEmMemoria.gerarChave()), registrar = {})
        assertEquals(ResultadoLeitura.NaoAbre, outra.descriptografar(cifrado))
        // Lixo e arquivo curto.
        assertEquals(ResultadoLeitura.NaoAbre, crypto.descriptografar(byteArrayOf(1, 2, 3)))
        assertEquals(ResultadoLeitura.NaoAbre, crypto.descriptografar(cifrado.copyOf(27)))
        // Tag adulterada.
        val adulterado = cifrado.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertEquals(ResultadoLeitura.NaoAbre, crypto.descriptografar(adulterado))
        // Chave sumiu: não abre (e ler não cria chave).
        val semChave = ArmazemDeChaveEmMemoria()
        assertEquals(ResultadoLeitura.NaoAbre, ComprovanteCrypto(semChave, registrar = {}).descriptografar(cifrado))
        assertEquals(0, semChave.adicionadas.get())
        // Keystore ocupado: indisponível, não "não abre".
        armazem.falhasDeLeitura = 2
        assertTrue(crypto.descriptografar(cifrado) is ResultadoLeitura.Indisponivel)
    }

    /** O log leva só a classe do erro: nunca os bytes. */
    @Test fun logNaoLevaOsBytes() {
        val registros = mutableListOf<String>()
        val comLog = ComprovanteCrypto(armazem.apply { falhasDeLeitura = 2 }, registrar = { registros += it })
        runCatching { comLog.criptografar("SEGREDO".encodeToByteArray()) }
        assertTrue(registros.isNotEmpty())
        assertTrue(registros.none { it.contains("SEGREDO") })
    }

    // endregion
}
