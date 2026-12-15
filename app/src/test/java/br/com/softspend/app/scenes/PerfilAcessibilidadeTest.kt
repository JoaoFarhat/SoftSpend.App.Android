package br.com.softspend.app.scenes

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.BancadaDeAvisos
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioEmMemoria
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.ExclusoesPendentesEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.PermissaoFalsa
import br.com.softspend.app.services.TemaEmMemoria
import br.com.softspend.app.viewmodels.PerfilViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Perfil e ajustes falado pelo TalkBack, sempre com a fonte em 200%: as
 * seções são cabeçalhos, as linhas de conta viram uma frase só, os itens de
 * ação têm papel de botão, os interruptores carregam o estado ligado/desligado
 * e nada perde o alvo de toque ou corta texto na fonte grande.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PerfilAcessibilidadeTest {
    @get:Rule val regra = createComposeRule()

    private val varredura = VarreduraDeAcessibilidade(regra)
    private val escopos = mutableListOf<CoroutineScope>()

    @After fun cancelarEscopos() = escopos.forEach(CoroutineScope::cancel)

    private fun escopoDeTeste() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).also { escopos += it }

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "João Farhat", username = "joao", email = "joao@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authLogado(): AuthService {
        val auth = AuthService(
            usuario = GuardaUsuarioEmMemoria(),
            tokens = CofreDeTokensFalso(access = null, refresh = null),
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { respostaAuth },
            registrarNoServidor = { respostaAuth },
            deletarContaNoServidor = {},
            apagarDadosLocais = {},
            lerRefreshTokenParaRevogar = { null },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = {},
            exclusoes = ExclusoesPendentesEmMemoria(),
            registrar = {},
        )
        runBlocking { auth.login("joao@x.com", "senha") }
        return auth
    }

    /** O Perfil completo: avisos, atalho, leitura automática, tema e "Bloquear o app". */
    private fun desenharPerfil(
        fontScale: Float = 2f,
        notificacoesPermitidas: Boolean = false,
        celularTemTrava: Boolean = true,
        bloqueioAtivo: Boolean = false,
    ): PerfilViewModel {
        val avisos = BancadaDeAvisos(
            escopoDeTeste(),
            permissao = PermissaoFalsa(permitidaAgora = notificacoesPermitidas),
        )
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(bloqueioAtivo), agora = { 0L }, temSessao = { true })
        val vm = PerfilViewModel(
            authLogado(),
            TemaEmMemoria(),
            ConsentimentoEmMemoria(),
            avisos = avisos.avisos,
            bloqueio = bloqueio,
            celularTemTrava = { celularTemTrava },
        )
        varredura.desenhar(fontScale) { PerfilView(vm = vm, aoVoltar = {}) }
        return vm
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") {
        it.config.getOrNull(SemanticsProperties.Heading) != null
    }

    private fun textoDo(no: SemanticsNode): String =
        no.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    /** Os textos moram no mesmo nó de acessibilidade (a linha virou uma frase só). */
    private fun comTextosJuntos(vararg partes: String) = SemanticsMatcher("nó com ${partes.joinToString()}") { no ->
        val texto = textoDo(no)
        partes.all { texto.contains(it) }
    }

    private fun assertPapel(matcher: SemanticsMatcher, papel: Role, rolar: Boolean = true) {
        val interacao = regra.onNode(matcher).let { if (rolar) it.performScrollTo() else it }.assertIsDisplayed()
        assertEquals(papel, interacao.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
    }

    /** O TalkBack anuncia "interruptor" e o estado pelo `ToggleableState` do nó. */
    private fun assertInterruptor(titulo: String, estado: ToggleableState) {
        val interacao = regra.onNode(hasText(titulo) and isToggleable()).performScrollTo().assertIsDisplayed()
        interacao.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        interacao.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, estado))
    }

    @Test fun fonte200VarreRotulosAlvosDeToqueECorte() {
        desenharPerfil()

        varredura.conferirClicaveis("PerfilView @200%")
        varredura.conferirFonteGrande("PerfilView")
        regra.onNode(hasText("Excluir conta") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun fonte200TalkbackLeCabecalhoEConta() {
        desenharPerfil()

        regra.onNode(hasContentDescription("Voltar") and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasText("Perfil e ajustes") and ehCabecalho).assertIsDisplayed()

        // O círculo com "JO" é decorativo: o cabeçalho fala nome e e-mail uma vez, sem iniciais.
        val cabecalho = regra.onNode(comTextosJuntos("João Farhat", "joao@x.com")).assertIsDisplayed().fetchSemanticsNode()
        assertFalse(textoDo(cabecalho).contains("JO"))

        for (secao in listOf("Conta", "Preferências", "Sobre")) {
            regra.onNode(hasText(secao) and ehCabecalho).performScrollTo().assertIsDisplayed()
        }
        regra.onNode(comTextosJuntos("Nome", "João Farhat")).performScrollTo().assertIsDisplayed()
        regra.onNode(comTextosJuntos("E-mail", "joao@x.com")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithContentDescription("Senha, oculta").performScrollTo().assertIsDisplayed()
        regra.onAllNodesWithText("••••••••").assertCountEquals(0)
    }

    @Test fun fonte200TalkbackAnunciaPreferenciasComPapelEEstado() {
        desenharPerfil()

        assertPapel(hasText("Atalho Registrar gasto") and hasClickAction(), Role.Button)
        assertInterruptor("Avisos de diária", ToggleableState.On)
        assertInterruptor("Leitura automática (comprovante e fatura)", ToggleableState.Off)
        assertInterruptor(TextosPerfil.BLOQUEAR_APP, ToggleableState.Off)
        assertPapel(hasContentDescription("Tema, Automático") and hasClickAction(), Role.Button)
        assertPapel(hasText("Abrir configurações") and hasClickAction(), Role.Button)

        // Mudou, o estado falado acompanha (não é só o desenho do interruptor).
        val leitura = regra.onNode(hasText("Leitura automática (comprovante e fatura)") and isToggleable())
        leitura.performScrollTo().performClick()
        regra.waitForIdle()
        leitura.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test fun fonte200TalkbackAnunciaSobreEAcoesDaContaComoBotao() {
        desenharPerfil()

        for (link in listOf("Termos de Uso", "Política de Privacidade", "Suporte")) {
            assertPapel(hasText(link) and hasClickAction(), Role.Button)
        }
        assertPapel(hasText("Sair da conta") and hasClickAction(), Role.Button)
        assertPapel(hasText("Excluir conta") and hasClickAction(), Role.Button)
    }

    @Test fun fonte200MenuDeTemaFalaOpcoesEEscolhida() {
        desenharPerfil()

        regra.onNode(hasContentDescription("Tema, Automático") and hasClickAction()).performScrollTo().performClick()
        regra.waitForIdle()

        regra.onNode(hasContentDescription("Automático, escolhido") and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasText("Claro") and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasText("Escuro") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun fonte200BloqueioSemTravaDoCelularFicaDesligadoParaTalkBack() {
        desenharPerfil(celularTemTrava = false)

        val linha = regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable())
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        linha.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        linha.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        assertTrue(linha.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) != null)
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP_SEM_TRAVA).performScrollTo().assertIsDisplayed()
    }

    @Test fun fonte200BloqueioLigadoSemTravaDoCelularContinuaLigadoParaTalkBack() {
        desenharPerfil(celularTemTrava = false, bloqueioAtivo = true)

        val linha = regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable())
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        linha.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        linha.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP_SEM_TRAVA_LIGADO).performScrollTo().assertIsDisplayed()
    }
}
