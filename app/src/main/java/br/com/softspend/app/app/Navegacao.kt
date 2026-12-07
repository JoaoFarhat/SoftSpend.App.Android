package br.com.softspend.app.app

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import br.com.softspend.app.scenes.InicioView
import br.com.softspend.app.scenes.LoginView
import br.com.softspend.app.scenes.PerfilView
import br.com.softspend.app.scenes.RedefinirSenhaView
import br.com.softspend.app.scenes.RegisterView
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel

/** Rotas do app (`SubViews/Rota.swift` do iOS). */
object Rotas {
    const val ENTRAR = "entrar"
    const val CADASTRO = "cadastro"
    const val REDEFINIR = "redefinir"
    const val INICIO = "inicio"
    const val PERFIL = "perfil"

    /** Chave do e-mail que o cadastro devolve para o login
     *  ("Entrar com este e-mail" / "Esqueci minha senha"). */
    const val ARG_EMAIL = "email"
}

/**
 * A raiz do app: sem sessão abre "entrar"; com sessão, "inicio". Se a rede
 * derrubar a sessão (refresh recusado → `logout` sem revogar), o estado
 * cai e a tela volta para "entrar" — com a mensagem que o `AuthService`
 * deixou (o `loginIlegivel`, por exemplo).
 */
@Composable
fun NavegacaoApp(
    authService: AuthService,
    navController: NavHostController = rememberNavController(),
    /**
     * Os gatilhos do sync quando "inicio" aparece com sessão (docs/sync-android.md
     * §5 — o `onAppear` do `MainView` do iOS): o `configure` dispara o
     * `sync(forcar = true)` com conexão e a limpeza apaga os registros mortos.
     */
    aoAbrirComSessao: suspend () -> Unit = {},
) {
    val estado by authService.estado.collectAsState()
    // O destino inicial já nasce certo: sessão salva entra direto em "inicio".
    val destinoInicial = remember { if (authService.autenticado) Rotas.INICIO else Rotas.ENTRAR }

    // A sessão manda na rota: entrou → inicio; caiu (logout, sessão derrubada
    // pela rede) → entrar. As trocas entre as telas de acesso são das próprias.
    LaunchedEffect(estado.autenticado) {
        val destino = if (estado.autenticado) Rotas.INICIO else Rotas.ENTRAR
        if (navController.currentDestination?.route != destino) {
            navController.navigate(destino) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    NavHost(navController = navController, startDestination = destinoInicial) {
        composable(Rotas.ENTRAR) { entrada ->
            val emailVindoDoCadastro by entrada.savedStateHandle
                .getStateFlow(Rotas.ARG_EMAIL, "")
                .collectAsState()
            LoginView(
                authService = authService,
                aoCriarConta = { navController.navigate(Rotas.CADASTRO) },
                aoEsqueciSenha = { email ->
                    navController.navigate("${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}=${Uri.encode(email)}")
                },
                emailExterno = emailVindoDoCadastro.ifEmpty { null },
                onEmailExternoConsumido = { entrada.savedStateHandle.remove<String>(Rotas.ARG_EMAIL) },
            )
        }
        composable(Rotas.CADASTRO) {
            RegisterView(
                authService = authService,
                aoVoltar = { navController.popBackStack() },
                aoEntrarComEmail = { email ->
                    // Volta ao login com o e-mail preenchido e a senha limpa.
                    navController.previousBackStackEntry
                        ?.savedStateHandle
                        ?.set(Rotas.ARG_EMAIL, email)
                    navController.popBackStack()
                },
                aoEsqueciSenha = { email ->
                    // O e-mail do cadastro também espera no login da volta.
                    navController.getBackStackEntry(Rotas.ENTRAR).savedStateHandle[Rotas.ARG_EMAIL] = email
                    navController.navigate("${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}=${Uri.encode(email)}") {
                        popUpTo(Rotas.ENTRAR)
                    }
                },
            )
        }
        composable(
            route = "${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}={${Rotas.ARG_EMAIL}}",
            arguments = listOf(navArgument(Rotas.ARG_EMAIL) { type = NavType.StringType; defaultValue = "" }),
        ) { entrada ->
            val email = entrada.arguments?.getString(Rotas.ARG_EMAIL).orEmpty()
            val vm = remember(email) {
                RedefinirSenhaViewModel(
                    email = email,
                    api = authService.apiDeSessao,
                    entrar = { e, senha ->
                        authService.login(e, senha)
                        authService.autenticado
                    },
                )
            }
            RedefinirSenhaView(vm = vm, aoVoltar = { navController.popBackStack() })
        }
        composable(Rotas.INICIO) {
            LaunchedEffect(Unit) { aoAbrirComSessao() }
            InicioView(aoPerfil = { navController.navigate(Rotas.PERFIL) })
        }
        composable(Rotas.PERFIL) {
            PerfilView(authService = authService, aoVoltar = { navController.popBackStack() })
        }
    }
}
