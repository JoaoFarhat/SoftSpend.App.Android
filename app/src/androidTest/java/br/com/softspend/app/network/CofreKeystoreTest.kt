package br.com.softspend.app.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Copiado do Safeel Android; precisa do Keystore de verdade (emulador ou aparelho). */
@RunWith(AndroidJUnit4::class)
class CofreKeystoreTest {
    private val contexto = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "softspend.cofre.teste"
    private lateinit var cofre: CofreKeystore

    private fun arquivo(nome: String) = File(File(contexto.noBackupFilesDir, "cofre"), nome)

    @Before fun preparar() {
        apagarChave()
        cofre = CofreKeystore(contexto, alias)
    }

    @After fun limpar() {
        cofre.apagar("x")
        apagarChave()
    }

    private fun apagarChave() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)

    @Test fun idaEVolta() {
        val dados = "segredo de teste".toByteArray()
        cofre.gravar("x", dados)
        assertArrayEquals(dados, CofreKeystore(contexto, alias).ler("x"))
    }

    @Test fun arquivoNaoGuardaOTextoClaro() {
        cofre.gravar("x", "segredo de teste".toByteArray())
        val bruto = String(arquivo("x").readBytes(), Charsets.ISO_8859_1)
        assertFalse(bruto.contains("segredo"))
    }

    @Test fun arquivoCorrompidoEhIlegivelEApagado() {
        cofre.gravar("x", "segredo".toByteArray())
        arquivo("x").writeBytes(ByteArray(40) { 7 })
        try {
            cofre.ler("x")
            fail("devia lançar CofreIlegivel")
        } catch (e: CofreIlegivel) {
            // esperado
        }
        assertFalse(arquivo("x").exists())
    }

    @Test fun chaveApagadaEhIlegivel() {
        cofre.gravar("x", "segredo".toByteArray())
        apagarChave()
        try {
            CofreKeystore(contexto, alias).ler("x")
            fail("devia lançar CofreIlegivel")
        } catch (e: CofreIlegivel) {
            // esperado
        }
        assertTrue(cofre.nomes().none { it == "x" })
    }

    @Test fun tokenIlegivelViraIlegivelNoCofreDeTokens() {
        val tokens = CofreDeTokensNoCofre(CofreKeystore(contexto, alias))
        assertEquals(ResultadoGravacaoToken.Gravou, tokens.gravarAccessToken("a1"))
        apagarChave()
        val lido = CofreDeTokensNoCofre(CofreKeystore(contexto, alias)).buscarAccessToken()
        assertTrue(lido is ResultadoLeituraToken.Ilegivel)
        cofre.apagar("access_token")
    }
}
