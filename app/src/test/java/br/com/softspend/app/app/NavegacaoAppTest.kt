package br.com.softspend.app.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.SyncManager
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.SoftSpendTema
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Teste de UI do fluxo de entrada (§9.13): sem sessão abre em "entrar";
 * e-mail + senha válidos levam à área com abas; com usuário e token salvos, o
 * app abre direto nela. E o caminho para o perfil pelo avatar.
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
        apiDeListas = FakeListasAPI(),
        entrarNoServidor = { respostaAuth },
        registrarNoServidor = { respostaAuth },
        deletarContaNoServidor = {},
        apagarDadosLocais = {},
        lerRefreshTokenParaRevogar = { null },
        descartarTokensEmMemoria = {},
        revogarSessaoNoServidor = {},
        exclusoes = br.com.softspend.app.services.ExclusoesPendentesEmMemoria(),
        registrar = {},
    )

    /** O container do teste: banco em memória e `SyncManager` sem engine. */
    private fun containerDeTeste(auth: AuthService): ContainerDoApp {
        val contexto = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sync = SyncManager(
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            estaConectado = { true },
            usuarioAtual = { auth.usuarioAtual?.id },
            registrar = {},
        )
        val banco = bancoEmMemoria(contexto)
        return ContainerDoApp(
            authService = auth,
            syncManager = sync,
            relogio = RelogioDoDia(fuso = ::fusoDoCelular),
            estaConectado = { true },
            contexto = contexto,
        ).also {
            it.usarBanco(banco)
            it.prepararRepositorio(banco)
        }
    }

    @Test fun semSessaoAbreNaTelaDeEntrar() {
        val auth = authDeTeste()
        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.onNodeWithText("Os gastos da viagem a trabalho, no controle.").assertIsDisplayed()
        // A janela de teste é baixa (320x470): o "Entrar" fica abaixo da dobra.
        regra.onNodeWithText("Entrar").performScrollTo().assertIsDisplayed()
    }

    @Test fun preencheEmailESenhaEChegaATelaInicial() {
        val auth = authDeTeste()
        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.onNode(hasContentDescription("E-mail")).performTextInput("u1@x.com")
        regra.onNode(hasContentDescription("Senha")).performTextInput("Senha#2026")
        regra.onNodeWithText("Entrar").performScrollTo().performClick()

        // O `login` roda numa corrotina da tela: espera a sessão abrir e a
        // navegação levar para a área com abas.
        regra.waitUntil(30_000) { auth.autenticado }
        regra.waitForIdle()

        regra.onNodeWithText("SoftSpend").assertIsDisplayed()
        regra.onNode(hasContentDescription("Menu da conta")).assertIsDisplayed()
    }

    @Test fun comSessaoSalvaAbreDiretoNasAbas() {
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }
        val auth = authDeTeste(cofre, usuario)

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.onNodeWithText("SoftSpend").assertIsDisplayed()
        // A leitura do Room corre fora da thread principal: espera o estado vazio.
        regra.waitUntil(30_000) {
            regra.onAllNodesWithText("Nenhuma viagem agora").fetchSemanticsNodes().isNotEmpty()
        }
        regra.onNodeWithText("Nenhuma viagem agora").assertIsDisplayed()
    }

    /** §9.13: "Nova viagem" é tela cheia (sem a barra de abas); "Cancelar" volta ao Início com a barra. */
    @Test fun novaViagemEscondeABarraECancelarVolta() {
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }
        val auth = authDeTeste(cofre, usuario)

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.waitUntil(30_000) {
            regra.onAllNodesWithText("Nenhuma viagem agora").fetchSemanticsNodes().isNotEmpty()
        }
        regra.onNodeWithText("Viagens").assertIsDisplayed()
        regra.onNodeWithText("Nova viagem").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Criar viagem").assertIsDisplayed()
        assert(regra.onAllNodesWithText("Viagens").fetchSemanticsNodes().isEmpty()) { "a barra de abas devia sumir" }

        regra.onNodeWithText("Cancelar").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Nenhuma viagem agora").assertIsDisplayed()
        regra.onNodeWithText("Viagens").assertIsDisplayed()
    }

    /** Fase 11b: `comparar_viagens` está registrada e abre pelo "Comparar" de Viagens; "Ver viagens" volta. */
    @Test fun compararViagensAbrePeloBotaoDeViagens() {
        assertEquals("comparar_viagens", Rotas.COMPARAR_VIAGENS)
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }
        val auth = authDeTeste(cofre, usuario)

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.waitUntil(30_000) {
            regra.onAllNodesWithText("Nenhuma viagem agora").fetchSemanticsNodes().isNotEmpty()
        }
        // A aba "Viagens" da barra de baixo (o título da tela também diz "Viagens", sem clique).
        regra.onNode(hasText("Viagens") and hasClickAction()).performClick()
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Comparar viagens")).performClick()

        // Sem viagens no banco: a tela abre no estado vazio (a leitura do Room é assíncrona).
        regra.waitUntil(30_000) {
            regra.onAllNodesWithText("Compare suas viagens").fetchSemanticsNodes().isNotEmpty()
        }
        regra.onNodeWithText("Comparar viagens").assertIsDisplayed()
        regra.onNodeWithText("Ver viagens").performScrollTo().performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Compare suas viagens").assertDoesNotExist()
        regra.onNode(hasContentDescription("Comparar viagens")).assertIsDisplayed()
    }

    @Test fun daTelaInicialAbreOPerfilPeloAvatar() {
        val cofre = CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        val usuario = GuardaUsuarioEmMemoria().apply {
            salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        }
        val auth = authDeTeste(cofre, usuario)

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = containerDeTeste(auth)) } }

        regra.onNode(hasContentDescription("Menu da conta")).performClick()
        regra.onNodeWithText("Perfil e ajustes").performClick()
        regra.waitForIdle()

        // A janela de teste é baixa (320x470): os botões ficam abaixo da dobra.
        regra.onNodeWithText("Sair da conta").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Excluir conta").performScrollTo().assertIsDisplayed()
    }
}
