package br.com.softspend.app.app

import android.app.Application
import br.com.softspend.app.services.AuthService

/**
 * O `SoftexVamoApp` do iOS: o grafo de serviços do app. O `AuthService` (que
 * monta `NetworkManager` + cofre Keystore + usuário salvo) é criado preguiçoso
 * — quem não precisa de sessão não toca no Keystore.
 */
class SoftSpendApp : Application() {
    val authService: AuthService by lazy { AuthService.doAparelho(this) }
}
