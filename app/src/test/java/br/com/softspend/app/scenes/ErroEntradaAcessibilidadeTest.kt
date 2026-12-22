package br.com.softspend.app.scenes

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ExclusoesPendentesEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O erro das três telas de entrada é texto novo depois do toque: sem
 * `liveRegion` o TalkBack não fala nada. Cada teste confere o nó ausente sem
 * erro e, com erro, o mesmo texto marcado como região ao vivo educada.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ErroEntradaAcessibilidadeTest {
    @get:Rule val regra = createComposeRule()

    private val regiaoPolida = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private val erroLogin = "E-mail ou senha incorretos."
    private val erroCadastro = "Não foi possível criar a conta agora."

    private fun authRecusandoEntrada() = AuthService(
        usuario = GuardaUsuarioEmMemoria(),
        tokens = CofreDeTokensFalso(access = null, refresh = null),
        apiDeSessao = FakeRedefinicaoSenhaAPI(),
        entrarNoServidor = { throw APIError.ServerError(erroLogin, "r", 401) },
        registrarNoServidor = { throw APIError.ServerError(erroCadastro, "r", 500) },
        deletarContaNoServidor = {},
        apagarDadosLocais = {},
        lerRefreshTokenParaRevogar = { null },
        descartarTokensEmMemoria = {},
        revogarSessaoNoServidor = {},
        exclusoes = ExclusoesPendentesEmMemoria(),
        registrar = {},
    )

    private fun desenhar(conteudo: @Composable () -> Unit) {
        regra.setContent { SoftSpendTema { conteudo() } }
        regra.waitForIdle()
    }

    private fun conferirErroAoVivo(texto: String) {
        regra.waitUntil(5_000) {
            regra.onAllNodes(hasText(texto)).fetchSemanticsNodes().isNotEmpty()
        }
        regra.onNode(hasText(texto) and regiaoPolida).assertExists()
    }

    @Test fun erroDoLoginTemRegiaoAoVivo() {
        val auth = authRecusandoEntrada()
        desenhar { LoginView(authService = auth, aoCriarConta = {}, aoEsqueciSenha = {}) }

        regra.onNode(hasText(erroLogin)).assertDoesNotExist()
        runBlocking { auth.login("u1@x.com", "senha-errada") }

        conferirErroAoVivo(erroLogin)
    }

    @Test fun erroDoCadastroTemRegiaoAoVivo() {
        val auth = authRecusandoEntrada()
        desenhar { RegisterView(authService = auth, aoVoltar = {}) }

        regra.onNode(hasText(erroCadastro)).assertDoesNotExist()
        runBlocking { auth.register("Teste", "teste", "u1@x.com", "Senha#2026") }

        conferirErroAoVivo(erroCadastro)
    }

    @Test fun erroDaRedefinicaoTemRegiaoAoVivo() {
        val api = FakeRedefinicaoSenhaAPI().apply { erroAoPedir = IOException("sem rede") }
        val vm = RedefinirSenhaViewModel(
            email = "joao@empresa.com",
            api = api,
            entrar = { _, _ -> true },
        )
        val erro = RedefinirSenhaViewModel.Texto.semConexao
        desenhar { RedefinirSenhaView(vm = vm, aoVoltar = {}) }

        regra.onNode(hasText(erro)).assertDoesNotExist()
        runBlocking { vm.enviarCodigo() }

        conferirErroAoVivo(erro)
    }
}
