package br.com.softspend.app.app

import android.app.Activity
import android.os.Build
import android.view.WindowManager

/**
 * A miniatura do app na lista de recentes (molde do Safeel Android): com o
 * bloqueio ligado, os gastos não aparecem nela. No Android 13+ só a
 * miniatura some (`setRecentsScreenshotEnabled(false)`); abaixo disso o
 * único jeito é o `FLAG_SECURE`, que também impede a captura de tela.
 * Desligar o bloqueio volta ao normal na hora.
 */
object PrivacidadeRecentes {
    fun aplicar(atividade: Activity, esconder: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            atividade.setRecentsScreenshotEnabled(!esconder)
        } else if (esconder) {
            atividade.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            atividade.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
