package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Teste de UI do perfil provisório: conta (nome, e-mail, senha oculta),
 * "Sair da conta" (logout imediato, sem depender de rede) e "Excluir conta"
 * com a mesma confirmação do iOS.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class PerfilViewTest {

    @get:Rule val regra = createComposeRule()

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private inner class Bancada {
        val cofre = CofreDeTokensFalso(access = null, refresh = null)
        val usuario = GuardaUsuarioEmMemoria()
        val revogadas = mutableListOf<String>()
        val dadosApagados = mutableListOf<String>()
        var deletarConta: suspend () -> Unit = {}

        val auth = AuthService(
            usuario = usuario,
            tokens = cofre,
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { respostaAuth },
            registrarNoServidor = { respostaAuth },
            deletarContaNoServidor = { deletarConta() },
            apagarDadosLocais = { dadosApagados.add(it) },
            lerRefreshTokenParaRevogar = { cofre.refreshToken },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = { revogadas.add(it) },
            registrar = {},
        )
    }

    /** AuthService já logado (login de verdade nas costuras falsas). */
    private fun logado(): Bancada {
        val b = Bancada()
        kotlinx.coroutines.runBlocking { b.auth.login("u1@x.com", "senha") }
        return b
    }

    @Test fun mostraNomeEmailESenhaOculta() {
        val b = logado()
        regra.setContent { SoftSpendTema { PerfilView(authService = b.auth, aoVoltar = {}) } }

        // Nome e e-mail aparecem duas vezes: no cabeçalho e nas linhas.
        regra.onAllNodesWithText("Teste").assertCountEquals(2)
        regra.onAllNodesWithText("u1@x.com").assertCountEquals(2)
        regra.onNodeWithText("••••••••").performScrollTo().assertIsDisplayed()
    }

    @Test fun sairDaContaDeslogaNaHora() {
        val b = logado()
        regra.setContent { SoftSpendTema { PerfilView(authService = b.auth, aoVoltar = {}) } }

        regra.onNodeWithText("Sair da conta").performScrollTo().performClick()
        regra.waitForIdle()

        assertFalse(b.auth.autenticado)
        assertEquals(listOf("refresh-teste"), b.revogadas)
    }

    @Test fun excluirContaPedeAConfirmacaoDoIOS() {
        val b = logado()
        regra.setContent { SoftSpendTema { PerfilView(authService = b.auth, aoVoltar = {}) } }

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()

        regra.onNodeWithText("Excluir conta permanentemente?").assertIsDisplayed()
        regra.onNodeWithText("Excluir minha conta").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        // Ainda logado: a exclusão só sai pela ação destrutiva.
        assertTrue(b.auth.autenticado)
    }

    @Test fun excluirConfirmadoApagaOsDadosLocaisESai() {
        val b = logado()
        regra.setContent { SoftSpendTema { PerfilView(authService = b.auth, aoVoltar = {}) } }

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()
        regra.onNodeWithText("Excluir minha conta").performClick()
        regra.waitUntil(5_000) { !b.auth.autenticado }
        regra.waitForIdle()

        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.revogadas.isEmpty())
    }

    @Test fun excluirComFalhaNoServidorMostraOAlertaEContinuaLogado() {
        val b = logado()
        b.deletarConta = {
            throw APIError.ServerError("Não foi possível excluir a conta agora.", "req-1", 500)
        }
        regra.setContent { SoftSpendTema { PerfilView(authService = b.auth, aoVoltar = {}) } }

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()
        regra.onNodeWithText("Excluir minha conta").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Erro ao excluir conta").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível excluir a conta agora.").assertIsDisplayed()
        assertTrue(b.auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())

        // "OK" fecha o alerta e limpa o erro.
        regra.onNodeWithText("OK").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Erro ao excluir conta").assertDoesNotExist()
    }
}
