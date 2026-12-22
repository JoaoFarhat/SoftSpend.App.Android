package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.tema.PreferenciaTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O `Consentimento` (docs/comprovante-android.md §5.4): as chaves do iOS nas
 * SharedPreferences do app, "ainda não perguntado" distinto de "Agora não", e
 * a ordem das linhas do OCR (§5.2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentimentoTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val preferencias = contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE)

    @Test fun ausenteEhAindaNaoPerguntado() {
        val consentimento = ConsentimentoSalvo(contexto)
        assertNull(consentimento.leituraAutomatica)
        assertFalse(consentimento.avisoFatura)
    }

    @Test fun gravaComAsChavesDoIos() {
        val consentimento = ConsentimentoSalvo(contexto)

        consentimento.leituraAutomatica = false
        assertEquals(false, ConsentimentoSalvo(contexto).leituraAutomatica)
        assertTrue(preferencias.contains("consentimentoLeituraAutomatica"))

        consentimento.leituraAutomatica = true
        consentimento.avisoFatura = true
        assertEquals(true, ConsentimentoSalvo(contexto).leituraAutomatica)
        assertTrue(preferencias.getBoolean("consentimentoAvisoFatura", false))

        consentimento.leituraAutomatica = null
        assertNull(ConsentimentoSalvo(contexto).leituraAutomatica)
    }

    /** Excluir a conta limpa as preferências: o consentimento volta a "não perguntado". */
    @Test fun apagarAsPreferenciasZeraOConsentimento() {
        ConsentimentoSalvo(contexto).leituraAutomatica = true
        preferencias.edit().clear().commit()
        assertNull(ConsentimentoSalvo(contexto).leituraAutomatica)
    }

    /** Sair zera só as chaves do consentimento; as outras preferências do aparelho ficam. */
    @Test fun zerarNaoTocaNoTema() {
        preferencias.edit().putString(PreferenciaTema.chave, PreferenciaTema.escuro.name).commit()
        val consentimento = ConsentimentoSalvo(contexto)
        consentimento.leituraAutomatica = true
        consentimento.avisoFatura = true

        consentimento.zerar()

        assertNull(consentimento.leituraAutomatica)
        assertFalse(consentimento.avisoFatura)
        assertEquals(PreferenciaTema.escuro.name, preferencias.getString(PreferenciaTema.chave, null))
    }

    @Test fun linhasDoOcrDeCimaParaBaixoESemPosicaoNoFim() {
        val linhas = listOf(300 to "total", null to "sem caixa", 10 to "PADARIA REAL", 120 to "Pão 3,50")
        assertEquals(
            listOf("PADARIA REAL", "Pão 3,50", "total", "sem caixa"),
            ComprovanteOCRLocal.ordenarLinhas(linhas),
        )
    }
}
