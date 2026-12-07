package br.com.softspend.app.scenes

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `username` enviado ao servidor no cadastro: sai do e-mail (o campo "Nome de
 * usuário" saiu da tela). O servidor exige 3 a 50 caracteres e username único,
 * então vai a parte antes do "@" + "_" + 6 hex do SHA-256 do e-mail inteiro.
 * Porte de `CadastroTests.swift` do iOS.
 */
class CadastroTest {

    /** Os 6 primeiros hex do SHA-256 do e-mail (sem espaços em volta, minúsculo). */
    private fun sufixo(email: String): String {
        val normal = email.trim().lowercase()
        val hash = MessageDigest.getInstance("SHA-256").digest(normal.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }.take(6)
    }

    @Test fun usaParteAntesDaArrobaMaisSufixo() {
        assertEquals("joao_${sufixo("joao@empresa.com")}", usernameDoEmail("joao@empresa.com"))
    }

    @Test fun mesmaParteLocalEmDominiosDiferentesNaoColide() {
        val a = usernameDoEmail("joao@empresa.com")
        val b = usernameDoEmail("joao@gmail.com")
        assertNotEquals(a, b)
        assertTrue(a.startsWith("joao_"))
        assertTrue(b.startsWith("joao_"))
    }

    @Test fun mesmoEmailDaSempreOMesmoUsername() {
        assertEquals(usernameDoEmail("joao@empresa.com"), usernameDoEmail("joao@empresa.com"))
        // Maiúsculas e espaços em volta não mudam o e-mail.
        assertEquals(usernameDoEmail("joao@empresa.com"), usernameDoEmail("  Joao@Empresa.com "))
    }

    @Test fun sufixoTem6Hex() {
        val fim = usernameDoEmail("joao@empresa.com").split("_").last()
        assertEquals(6, fim.length)
        assertTrue(fim.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test fun mantemPontoESublinhado() {
        assertTrue(usernameDoEmail("joao.victor_farhat@empresa.com").startsWith("joao.victor_farhat_"))
    }

    @Test fun tiraOutrosCaracteres() {
        assertTrue(usernameDoEmail("joao+viagens-2026@empresa.com").startsWith("joaoviagens2026_"))
    }

    @Test fun tiraAcentoSemPerderALetra() {
        assertEquals("joao_${sufixo("joão@empresa.com")}", usernameDoEmail("joão@empresa.com"))
    }

    @Test fun semArrobaUsaOTextoTodo() {
        assertTrue(usernameDoEmail("joao").startsWith("joao_"))
    }

    @Test fun limitaA50Caracteres() {
        val longo = "a".repeat(70) + "@empresa.com"
        val u = usernameDoEmail(longo)
        assertEquals(50, u.length)
        assertEquals("a".repeat(43) + "_" + sufixo(longo), u)
    }

    @Test fun nuncaFicaForaDe3a50() {
        for (email in listOf(
            "a@b", "@", "", "çã@x.com", "jo@empresa.com",
            "x".repeat(200) + "@y.com",
        )) {
            val u = usernameDoEmail(email)
            assertTrue(u.length in 3..50)
        }
    }
}
