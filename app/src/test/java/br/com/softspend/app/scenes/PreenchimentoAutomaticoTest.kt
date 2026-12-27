package br.com.softspend.app.scenes

import androidx.compose.runtime.Composable
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.input.ImeAction
import br.com.softspend.app.componentes.CampoAcesso
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ExclusoesPendentesEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tipos de autofill e ações do teclado das telas de entrada (Login, Cadastro e Redefinir senha). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreenchimentoAutomaticoTest {
    @get:Rule val regra = createComposeRule()

    // O cronômetro de reenvio da redefinição roda num escopo real: cancelado no fim de cada teste.
    private val escopos = mutableListOf<CoroutineScope>()

    @After fun cancelarEscopos() = escopos.forEach(CoroutineScope::cancel)

    private fun escopoDeTeste() = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { escopos += it }

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authDeTeste() = AuthService(
        usuario = GuardaUsuarioEmMemoria(),
        tokens = CofreDeTokensFalso(access = null, refresh = null),
        apiDeSessao = FakeRedefinicaoSenhaAPI(),
        apiDeListas = FakeListasAPI(),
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

    private fun vmRedefinicao(email: String = "joao@empresa.com") = RedefinirSenhaViewModel(
        email = email,
        api = FakeRedefinicaoSenhaAPI(),
        entrar = { _, _ -> true },
        escopo = escopoDeTeste(),
    )

    private fun desenhar(conteudo: @Composable () -> Unit) {
        regra.setContent { SoftSpendTema { conteudo() } }
        regra.waitForIdle()
    }

    /**
     * `ContentType` é uma união de dicas do Android sem `equals` público; no
     * aparelho (e no Robolectric) a implementação guarda o conjunto neste campo.
     */
    private fun dicasDo(tipo: ContentType): Set<*> {
        val campo = tipo.javaClass.getDeclaredField("androidAutofillHints")
        campo.isAccessible = true
        return campo.get(tipo) as Set<*>
    }

    private fun comTipoDeConteudo(esperado: ContentType) = SemanticsMatcher("ContentType de $esperado") { no ->
        val atual = no.config.getOrNull(SemanticsProperties.ContentType) ?: return@SemanticsMatcher false
        dicasDo(atual) == dicasDo(esperado)
    }

    private fun comAcaoDeTeclado(acao: ImeAction) =
        SemanticsMatcher.expectValue(SemanticsProperties.ImeAction, acao)

    @Test fun loginMarcaEmailESenhaParaPreenchimento() {
        desenhar { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }

        regra.onNode(hasContentDescription("E-mail"))
            .assert(comTipoDeConteudo(ContentType.EmailAddress + ContentType.Username))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("Senha"))
            .assert(comTipoDeConteudo(ContentType.Password))
            .assert(comAcaoDeTeclado(ImeAction.Done))
    }

    @Test fun cadastroMarcaCamposDeContaNova() {
        desenhar { RegisterView(authService = authDeTeste(), aoVoltar = {}) }

        regra.onNode(hasContentDescription("Nome completo"))
            .assert(comTipoDeConteudo(ContentType.PersonFullName))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("E-mail"))
            .assert(comTipoDeConteudo(ContentType.EmailAddress + ContentType.NewUsername))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("Senha"))
            .assert(comTipoDeConteudo(ContentType.NewPassword))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("Confirmar senha"))
            .assert(comTipoDeConteudo(ContentType.NewPassword))
            .assert(comAcaoDeTeclado(ImeAction.Done))
    }

    @Test fun redefinirMarcaEmailDeUsuario() {
        desenhar { RedefinirSenhaView(vm = vmRedefinicao(), aoVoltar = {}) }

        regra.onNode(hasContentDescription("E-mail"))
            .assert(comTipoDeConteudo(ContentType.EmailAddress + ContentType.Username))
            .assert(comAcaoDeTeclado(ImeAction.Done))
    }

    @Test fun redefinirMarcaCodigoESenhasNovas() {
        val vm = vmRedefinicao()
        runBlocking { vm.enviarCodigo() }
        desenhar { RedefinirSenhaView(vm = vm, aoVoltar = {}) }

        regra.onNode(hasContentDescription("Código"))
            .assert(comTipoDeConteudo(ContentType.SmsOtpCode))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("Nova senha"))
            .assert(comTipoDeConteudo(ContentType.NewPassword))
            .assert(comAcaoDeTeclado(ImeAction.Next))
        regra.onNode(hasContentDescription("Confirmar nova senha"))
            .assert(comTipoDeConteudo(ContentType.NewPassword))
            .assert(comAcaoDeTeclado(ImeAction.Done))
    }

    @Test fun proximoDoEmailDoLoginMoveFocoParaSenha() {
        desenhar { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }

        regra.onNode(hasContentDescription("E-mail")).performImeAction()

        regra.onNode(hasContentDescription("Senha")).assertIsFocused()
    }

    @Test fun campoSemTipoDeConteudoNaoTemAPropriedade() {
        desenhar { CampoAcesso(rotulo = "Observação", valor = "", onValorChange = {}) }

        regra.onNode(hasContentDescription("Observação"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentType))
    }
}
