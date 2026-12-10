package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import br.com.softspend.app.componentes.iniciaisDoNome
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.SyncManager
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow

/** Nome e e-mail mostrados no avatar e no menu (`UsuarioMenu` do iOS). */
data class UsuarioMenu(val nome: String, val email: String) {
    /** "João Victor Farhat" → "JO" (dois primeiros caracteres visíveis, como o iOS). */
    val iniciais: String get() = iniciaisDoNome(nome)
}

/**
 * O ViewModel da raiz com abas (§4): entrega o "hoje", a contagem de
 * alterações pendentes (a faixa "N alterações aguardando envio") e o usuário
 * do menu da conta.
 */
class AbasViewModel(
    relogio: RelogioDoDia,
    private val syncManager: SyncManager,
    private val authService: AuthService,
) : ViewModel() {
    val hoje: StateFlow<LocalDate> = relogio.hoje
    val pendentesRestantes: StateFlow<Int> = syncManager.pendentesRestantes
    val isSyncing: StateFlow<Boolean> = syncManager.isSyncing

    val usuario: UsuarioMenu
        get() = authService.usuarioAtual?.let { UsuarioMenu(it.nome, it.email) } ?: UsuarioMenu("", "")

    fun sair() {
        authService.logout()
    }
}
