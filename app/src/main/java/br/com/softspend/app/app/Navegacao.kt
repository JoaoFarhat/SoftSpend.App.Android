package br.com.softspend.app.app

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import br.com.softspend.app.scenes.InicioView

/** Rotas do app (`SubViews/Rota.swift` do iOS). */
object Rotas {
    const val INICIO = "inicio"
}

@Composable
fun NavegacaoApp(navController: NavHostController = rememberNavController()) {
    NavHost(navController = navController, startDestination = Rotas.INICIO) {
        composable(Rotas.INICIO) { InicioView() }
    }
}
