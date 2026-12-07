package br.com.softspend.app.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Teste de UI do fluxo de entrada: sem sessão abre em "entrar"; e-mail +
 * senha válidos levam à tela inicial (com o servidor falso). E o caminho
 * inverso: com usuário e token salvos, o app abre direto em "inicio".
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class NavegacaoAppTest {

    @get:Rule val regra = createComposeRule()

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authDeTeste(
        cofre: CofreDeTokensFalso = CofreDeTokensFalso(access = null, refresh = null),
        usuario: GuardaUsuarioEmMemoria = GuardaUsuarioEmMemoria(),
    ) = AuthService(
        usuario = usuario,
        tokens = cofre,
        apiDeSessao = FakeRedefinicaoSenhaAPI(),
        entrarNoServidor = { respostaAuth },
        registrarNoServidor = { respostaAuth },
        deletarContaNoServidor = {},
        apagarDadosLocais = {},
        lerRefreshTokenParaRevogar = { null },
        descartarTokensEmMemoria = {},
        revogarSessaoNoServidor = {},
        registrar = {},
    )

    @Test fun semSessaoAbreNaTelaDeEntrar() {
        regra.setContent { SoftSpendTema { NavegacaoApp(authService = authDeTeste()) } }

        regra.onNodeWithText("Os gastos da viagem a trabalho, no controle.").assertIsDisplayed()
        // A janela de teste é baixa (320x470): o "Entrar" fica abaixo da dobra.
        regra.onNodeWithText("Entrar").performScrollTo().assertIsDisplayed()
    }

    @Test fun preencheEmailESenhaEChegaATelaInicial() {
        val auth = authDeTeste()
        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth) } }

        regra.onNode(hasContentDescription("E-mail")).performTextInput("u1@x.com")
        regra.onNode(hasContentDescription("Senha")).performTextInput("Senha#2026")
        regra.onNodeWithText("Entrar").performScrollTo().performClick()

        // O `login` roda numa corrotina da tela: espera a sessão abrir e a
        // navegação levar para "inicio".
        regra.waitUntil(5_000) { auth.autenticado }
        regra.waitForIdle()

        regra.onNodeWithText("Versão 1.0").assertIsDisplayed()
    }

    @Test fun comSessaoSalvaAbreDiretoNaTelaInicial() {
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = authDeTeste(cofre, usuario)) } }

        regra.onNodeWithText("Versão 1.0").assertIsDisplayed()
    }

    @Test fun daTelaInicialAbreOPerfil() {
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = authDeTeste(cofre, usuario)) } }

        regra.onNode(hasContentDescription("Perfil e ajustes")).performClick()
        regra.waitForIdle()

        // A janela de teste é baixa (320x470): os botões ficam abaixo da dobra.
        regra.onNodeWithText("Sair da conta").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Excluir conta").performScrollTo().assertIsDisplayed()
    }
}
