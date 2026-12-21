package br.com.softspend.app.services

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle

/**
 * O pedido de digital, rosto ou senha do celular (o `BiometricGuard` do
 * Safeel Android): `BIOMETRIC_WEAK or DEVICE_CREDENTIAL`, para todo celular
 * com bloqueio de tela conseguir abrir — com ou sem digital cadastrada.
 */
object Biometria {
    const val AUTENTICADORES = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    const val TITULO = "SoftSpend"
    const val SUBTITULO = "Desbloqueie para ver seus gastos"

    /**
     * O celular tem bloqueio de tela (PIN, padrão, senha, digital ou rosto).
     * Sem ele não há o que pedir. Outros estados (sensor ocupado, status
     * desconhecido) contam como "tem": o pedido decide.
     */
    fun celularTemTrava(contexto: Context): Boolean =
        temTravaPelaResposta(BiometricManager.from(contexto).canAuthenticate(AUTENTICADORES))

    fun temTravaPelaResposta(codigo: Int): Boolean =
        when (codigo) {
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
            -> false
            else -> true
        }

    /**
     * Abre o pedido do sistema. Só com a [atividade] em `RESUMED` (antes disso
     * o `BiometricPrompt` pode perder o fragmento): fora dele devolve `null` e
     * nada abre. [aoTerminar] é chamado uma vez, na thread principal.
     */
    fun pedir(atividade: FragmentActivity, aoTerminar: (ResultadoBiometria) -> Unit): BiometricPrompt? {
        if (!atividade.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        var terminou = false
        fun terminar(resultado: ResultadoBiometria) {
            if (terminou) return
            terminou = true
            aoTerminar(resultado)
        }
        val prompt = BiometricPrompt(
            atividade,
            ContextCompat.getMainExecutor(atividade),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    terminar(ResultadoBiometria.Desbloqueou)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Só "o celular não tem bloqueio de tela" vira SemTrava; todo o
                    // resto (cancelou, sensor ocupado, muitas tentativas) mantém trancado.
                    terminar(
                        if (errorCode == BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL) {
                            ResultadoBiometria.SemTrava
                        } else {
                            ResultadoBiometria.Cancelou
                        },
                    )
                }

                // `onAuthenticationFailed` (digital que não confere): o próprio pedido continua aberto.
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(TITULO)
            .setSubtitle(SUBTITULO)
            .setAllowedAuthenticators(AUTENTICADORES)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info)
        return prompt
    }
}
