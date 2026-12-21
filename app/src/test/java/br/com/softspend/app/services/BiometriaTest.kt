package br.com.softspend.app.services

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A lista fechada de respostas do `BiometricManager` que significam "o celular
 * não tem bloqueio de tela". Qualquer outra resposta mantém o bloqueio do app.
 */
class BiometriaTest {

    @Test fun respostasComTravaContamComoTemTrava() {
        listOf(
            BiometricManager.BIOMETRIC_SUCCESS,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN,
            999,
        ).forEach { codigo ->
            assertEquals("código $codigo", true, Biometria.temTravaPelaResposta(codigo))
        }
    }

    @Test fun somenteRespostasSemTravaContamComoSemTrava() {
        listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
        ).forEach { codigo ->
            assertEquals("código $codigo", false, Biometria.temTravaPelaResposta(codigo))
        }
    }

    @Test fun autenticadoresAceitamBiometriaFracaOuCredencialDoAparelho() {
        assertEquals(BIOMETRIC_WEAK or DEVICE_CREDENTIAL, Biometria.AUTENTICADORES)
    }
}
