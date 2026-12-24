package br.com.softspend.app.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VarreduraDeNotasTest {

    @Test fun usuarioNuloNaoPodeVarrer() {
        assertFalse(podeVarrerNotas(null, soEmMemoria = false, emQuarentena = false))
    }

    @Test fun usuarioVazioNaoPodeVarrer() {
        assertFalse(podeVarrerNotas("", soEmMemoria = false, emQuarentena = false))
    }

    @Test fun bancoSoEmMemoriaNaoPodeVarrer() {
        assertFalse(podeVarrerNotas("usuario", soEmMemoria = true, emQuarentena = false))
    }

    @Test fun bancoEmQuarentenaNaoPodeVarrer() {
        assertFalse(podeVarrerNotas("usuario", soEmMemoria = false, emQuarentena = true))
    }

    @Test fun memoriaEQuarentenaNaoPodeVarrer() {
        assertFalse(podeVarrerNotas("usuario", soEmMemoria = true, emQuarentena = true))
    }

    @Test fun bancoDeVerdadeComUsuarioPodeVarrer() {
        assertTrue(podeVarrerNotas("usuario", soEmMemoria = false, emQuarentena = false))
    }
}
