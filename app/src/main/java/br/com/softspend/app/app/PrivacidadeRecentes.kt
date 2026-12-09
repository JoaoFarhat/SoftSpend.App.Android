package br.com.softspend.app.app

import android.app.Activity
import android.os.Build
import android.view.WindowManager

/**
 * A miniatura do app na lista de recentes (molde do Safeel Android): com o
 * bloqueio ligado, os gastos não aparecem nela. O `FLAG_SECURE` é o que
 * cobre a miniatura viva dos recentes (no Android 13+ ela continua mostrando
 * a tela mesmo com `setRecentsScreenshotEnabled(false)`); nele e acima a API
 * também evita a captura nova da miniatura. O preço é que, com o bloqueio
 * ligado, a captura de tela fica bloqueada em todas as versões. Desligar o
 * bloqueio volta ao normal na hora.
 */
object PrivacidadeRecentes {
    fun aplicar(atividade: Activity, esconder: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            atividade.setRecentsScreenshotEnabled(!esconder)
        }
        if (esconder) {
            atividade.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            atividade.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
