package br.com.softspend.app.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `regraSenhaIgualAoServidor` do `RedefinirSenhaTests.swift` do iOS, mais a
 *  conferência requisito a requisito (a lista que o cadastro e a senha nova
 *  marcam item a item). */
class RegraSenhaTest {

    @Test fun regraSenhaIgualAoServidor() {
        assertTrue(RegraSenha("Senha#2026").valida)
        assertFalse(RegraSenha("senha#2026").valida)   // sem maiúscula
        assertFalse(RegraSenha("Senha2026").valida)    // sem especial
        assertFalse(RegraSenha("Se#1").valida)         // curta
        assertFalse(RegraSenha("A#1" + "a".repeat(126)).valida)  // > 128
    }

    @Test fun senhaCom129CaracteresSoFalhaNoMaximo() {
        val regra = RegraSenha("Aa1!" + "a".repeat(125))

        assertTrue(regra.temMinimo)
        assertTrue(regra.temMaiuscula)
        assertTrue(regra.temMinuscula)
        assertTrue(regra.temNumero)
        assertTrue(regra.temEspecial)
        assertFalse(regra.cabeNoMaximo)
        assertFalse(regra.valida)
    }

    @Test fun cadaRequisitoMarcaSo() {
        val boa = RegraSenha("Senha#2026")
        assertTrue(boa.temMinimo && boa.cabeNoMaximo && boa.temMaiuscula)
        assertTrue(boa.temMinuscula && boa.temNumero && boa.temEspecial)

        assertFalse(RegraSenha("senha#2026").temMaiuscula)
        assertFalse(RegraSenha("SENHA#2026").temMinuscula)
        assertFalse(RegraSenha("Senha#abdc").temNumero)
        assertFalse(RegraSenha("Senha2026").temEspecial)
        assertFalse(RegraSenha("Se#1").temMinimo)
        assertFalse(RegraSenha("A#1" + "a".repeat(126)).cabeNoMaximo)
    }

    @Test fun tamanhoContaCaracteresUnicode() {
        assertFalse(RegraSenha("Aa#1ab😀").temMinimo)
        assertTrue(RegraSenha("Aa#1abcd").temMinimo)
        assertTrue(RegraSenha("A#1" + "a".repeat(124) + "😀").cabeNoMaximo)
        assertFalse(RegraSenha("A#1" + "a".repeat(125) + "😀").cabeNoMaximo)
    }

    @Test fun digitosUnicodeEspeciaisSeguemServidor() {
        val comDigitoArabico = RegraSenha("Senha#٣abc")
        assertTrue(comDigitoArabico.temNumero)
        assertTrue(comDigitoArabico.valida)
        assertFalse(RegraSenha("Senha#²abc").temNumero)
        assertFalse(RegraSenha("SenhaÇ٣abc").temEspecial)
    }

    @Test fun especiaisAceitosSaoOsDoServidor() {
        // Os mesmos do `ESPECIAIS` do iOS/servidor; um caractere fora da
        // lista não conta como especial.
        assertTrue(RegraSenha("Senha/2026").temEspecial)
        assertTrue(RegraSenha("Senha`2026").temEspecial)
        assertFalse(RegraSenha("Senha\\2026").temEspecial)
        assertFalse(RegraSenha("SenhaÇ2026").temEspecial)
    }
}
