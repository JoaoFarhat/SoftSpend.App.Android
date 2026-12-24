package br.com.softspend.app.scenes

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Limite em que a primeira linha da tabela de comparação passa para coluna. */
class EmpilharLinhaComparacaoTest {
    @Test fun abaixoDe150PorCentoNaoEmpilha() {
        assertFalse(empilharLinhaComparacao(1.0f))
        assertFalse(empilharLinhaComparacao(1.3f))
    }

    @Test fun aPartirDe150PorCentoEmpilha() {
        assertTrue(empilharLinhaComparacao(1.5f))
        assertTrue(empilharLinhaComparacao(2.0f))
    }
}
