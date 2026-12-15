package br.com.softspend.app.scenes

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import br.com.softspend.app.services.BancadaDeAvisos
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioEmMemoria
import br.com.softspend.app.services.PermissaoFalsa
import br.com.softspend.app.services.ResultadoBiometria
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.TemaEmMemoria
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.PerfilViewModel
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Perfil e ajustes de verdade (docs/telas-android.md §7.8, §9.10–§9.12):
 * conta (nome, e-mail, senha oculta), Tema, Sobre, "Sair da conta" (logout
 * imediato, desligado durante a exclusão) e "Excluir conta" com a mesma
 * confirmação do iOS.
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
        val tema = TemaEmMemoria()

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
            exclusoes = br.com.softspend.app.services.ExclusoesPendentesEmMemoria(),
            registrar = {},
        )
    }

    /** AuthService já logado (login de verdade nas costuras falsas). */
    private fun logado(): Bancada {
        val b = Bancada()
        kotlinx.coroutines.runBlocking { b.auth.login("u1@x.com", "senha") }
        return b
    }

    private fun desenhar(
        b: Bancada,
        fontScale: Float = 1f,
        consentimento: ConsentimentoEmMemoria = ConsentimentoEmMemoria(),
        avisos: BancadaDeAvisos? = null,
        aoAbrirAtalho: () -> Unit = {},
        bloqueio: BloqueioDoApp? = null,
        celularTemTrava: () -> Boolean = { true },
    ): PerfilViewModel {
        val vm = PerfilViewModel(b.auth, b.tema, consentimento, avisos?.avisos, bloqueio, celularTemTrava)
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    PerfilView(vm = vm, aoVoltar = {}, aoAbrirAtalho = aoAbrirAtalho)
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }

    @Test fun mostraNomeEmailESenhaOculta() {
        val b = logado()
        desenhar(b)

        regra.onNode(hasText("Perfil e ajustes") and ehCabecalho).assertIsDisplayed()
        // Nome e e-mail aparecem duas vezes: no cabeçalho e nas linhas.
        regra.onAllNodesWithText("Teste").assertCountEquals(2)
        regra.onAllNodesWithText("u1@x.com").assertCountEquals(2)
        // A senha é lida como "oculta" (nunca os pontinhos).
        regra.onNodeWithContentDescription("Senha, oculta").performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Conta") and ehCabecalho).assertIsDisplayed()
    }

    @Test fun preferenciasESobreComOsTextosDoIOS() {
        val b = logado()
        desenhar(b)

        regra.onNode(hasText("Preferências") and ehCabecalho).performScrollTo().assertIsDisplayed()
        regra.onNodeWithContentDescription("Tema, Automático").performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Sobre") and ehCabecalho).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Termos de Uso").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Política de Privacidade").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Suporte").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Termos, privacidade e ajuda abrem no navegador.").performScrollTo().assertIsDisplayed()
    }

    /**
     * "Leitura automática (comprovante e fatura)" (docs/comprovante-android.md
     * §8.5): nunca perguntado = desligado; ligar grava `true`, desligar `false`.
     */
    @Test fun interruptorDaLeituraAutomaticaGravaOConsentimento() {
        val c = ConsentimentoEmMemoria(leituraAutomatica = null)
        desenhar(logado(), consentimento = c)
        val linha = regra.onNode(hasText("Leitura automática (comprovante e fatura)") and isToggleable())
        linha.performScrollTo().assertIsOff()
        regra.onNodeWithText(
            "Ligada, a foto ou o arquivo (comprovante ou fatura do cartão) é enviado para um serviço de leitura (Claude (Anthropic)).",
        ).performScrollTo().assertIsDisplayed()

        linha.performClick()
        regra.waitForIdle()
        assertEquals(true, c.leituraAutomatica)
        linha.assertIsOn()

        linha.performClick()
        regra.waitForIdle()
        assertEquals(false, c.leituraAutomatica)
        linha.assertIsOff()
    }

    @Test fun interruptorLigadoQuandoJaPermitiu() {
        desenhar(logado(), consentimento = ConsentimentoEmMemoria(leituraAutomatica = true))
        regra.onNode(hasText("Leitura automática (comprovante e fatura)") and isToggleable())
            .performScrollTo()
            .assertIsOn()
    }

    /** Fase 6b (§4.2): a linha "Atalho Registrar gasto" nas Preferências abre a ajuda. */
    @Test fun linhaDoAtalhoAbreAAjuda() {
        var abriu = 0
        desenhar(logado(), aoAbrirAtalho = { abriu++ })

        regra.onNodeWithText("Atalho Registrar gasto").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, abriu)
    }

    // region Avisos de diária (fase 6a, docs/open-finance-e-atalhos-android.md §3.3)

    private fun avisos(permitida: Boolean) = BancadaDeAvisos(
        CoroutineScope(Dispatchers.Unconfined),
        permissao = PermissaoFalsa(permitidaAgora = permitida),
    )

    @Test fun avisosDeDiariaComInterruptorENota() {
        val a = avisos(permitida = true)
        desenhar(logado(), avisos = a)

        regra.onNode(hasText("Avisos de diária") and isToggleable()).performScrollTo().assertIsOn()
        regra.onNodeWithText("Os avisos saem quando você salva um gasto de hoje.").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Abrir configurações").assertDoesNotExist()

        regra.onNode(hasText("Avisos de diária") and isToggleable()).performClick()
        regra.waitForIdle()
        assertFalse(a.guarda.ativos.value)
        regra.onNode(hasText("Avisos de diária") and isToggleable()).assertIsOff()
    }

    @Test fun notificacoesDesligadasMostramAbrirConfiguracoes() {
        desenhar(logado(), avisos = avisos(permitida = false))

        regra.onNodeWithText("As notificações estão desligadas nas configurações do Android.").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Abrir configurações").performScrollTo().performClick()
        regra.waitForIdle()

        val aberta = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, aberta.action)
        assertEquals(RuntimeEnvironment.getApplication().packageName, aberta.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun semAvisosNaoHaLinha() {
        desenhar(logado())
        regra.onNodeWithText("Avisos de diária").assertDoesNotExist()
    }

    // endregion

    // region "Bloquear o app"

    private fun bloqueio(ativo: Boolean = false) =
        BloqueioDoApp(BloqueioEmMemoria(ativo), agora = { 0L }, temSessao = { true }).apply {
            ligarPedido { ResultadoBiometria.Desbloqueou }
        }

    @Test fun linhaBloquearOAppLigaComConfirmacao() {
        val bloqueio = bloqueio()
        desenhar(logado(), bloqueio = bloqueio)

        val linha = regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable())
        linha.performScrollTo().assertIsOff()
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP_APOIO).performScrollTo().assertIsDisplayed()

        linha.performClick()
        regra.waitUntil(30_000) { bloqueio.ativo.value }
        regra.waitForIdle()
        linha.assertIsOn()

        // Desligar também confere (regra 1); o pedido falso responde "desbloqueou".
        linha.performClick()
        regra.waitUntil(30_000) { !bloqueio.ativo.value }
        regra.waitForIdle()
        linha.assertIsOff()
    }

    @Test fun celularSemBloqueioDeTelaExplicaEDesligaAChave() {
        desenhar(logado(), bloqueio = bloqueio(), celularTemTrava = { false })

        regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable()).performScrollTo().assertIsNotEnabled()
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP_SEM_TRAVA).performScrollTo().assertIsDisplayed()
    }

    @Test fun celularSemBloqueioDeTelaComBloqueioLigadoMostraApoioNovo() {
        desenhar(logado(), bloqueio = bloqueio(ativo = true), celularTemTrava = { false })

        regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable())
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOn()
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP_SEM_TRAVA_LIGADO).performScrollTo().assertIsDisplayed()
    }

    @Test fun semBloqueioNaoHaLinhaBloquear() {
        desenhar(logado())
        regra.onNodeWithText(TextosPerfil.BLOQUEAR_APP).assertDoesNotExist()
    }

    // endregion

    @Test fun trocarOTemaValeNaHora() {
        val b = logado()
        desenhar(b)

        regra.onNodeWithContentDescription("Tema, Automático").performScrollTo().performClick()
        regra.onNodeWithText("Escuro").performClick()
        regra.waitForIdle()

        assertEquals(PreferenciaTema.escuro, b.tema.tema.value)
        regra.onNodeWithContentDescription("Tema, Escuro").assertIsDisplayed()
    }

    @Test fun sairDaContaDeslogaNaHora() {
        val b = logado()
        desenhar(b)

        regra.onNodeWithText("Sair da conta").performScrollTo().performClick()
        regra.waitForIdle()

        assertFalse(b.auth.autenticado)
        assertEquals(listOf("refresh-teste"), b.revogadas)
    }

    @Test fun excluirContaPedeAConfirmacaoDoIOS() {
        val b = logado()
        desenhar(b)

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()

        regra.onNodeWithText("Excluir conta permanentemente?").assertIsDisplayed()
        regra.onNodeWithText(
            "Todos os seus dados, ciclos e gastos serão apagados. Esta ação não pode ser desfeita.\n\n" +
                "Excluir a conta não cancela uma assinatura da Play Store.",
        ).assertIsDisplayed()
        regra.onNodeWithText("Excluir minha conta").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        // Ainda logado: a exclusão só sai pela ação destrutiva.
        assertTrue(b.auth.autenticado)
    }

    @Test fun excluirConfirmadoApagaOsDadosLocaisESai() {
        val b = logado()
        desenhar(b)

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()
        regra.onNodeWithText("Excluir minha conta").performClick()
        regra.waitUntil(30_000) { !b.auth.autenticado }
        regra.waitForIdle()

        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.revogadas.isEmpty())
    }

    /** Correção (2) da revisão da 2c. */
    @Test fun sairDaContaDesligadoDuranteAExclusao() {
        val b = logado()
        val servidor = CompletableDeferred<Unit>()
        b.deletarConta = { servidor.await() }
        desenhar(b)

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()
        regra.onNodeWithText("Excluir minha conta").performClick()
        regra.waitUntil(30_000) { b.auth.carregando }
        regra.waitForIdle()

        regra.onNodeWithText("Sair da conta").performScrollTo().assertIsNotEnabled()
        servidor.complete(Unit)
        regra.waitUntil(30_000) { !b.auth.autenticado }
    }

    @Test fun excluirComFalhaNoServidorMostraOAlertaEContinuaLogado() {
        val b = logado()
        b.deletarConta = {
            throw APIError.ServerError("Não foi possível excluir a conta agora.", "req-1", 500)
        }
        desenhar(b)

        regra.onNodeWithText("Excluir conta").performScrollTo().performClick()
        regra.onNodeWithText("Excluir minha conta").performClick()
        regra.waitUntil(30_000) { b.auth.mensagemDeErro != null }
        regra.waitForIdle()

        regra.onNodeWithText("Erro ao excluir conta").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível excluir a conta agora.").assertIsDisplayed()
        regra.onNodeWithText("ID: req-1").assertDoesNotExist()
        assertTrue(b.auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())

        // "OK" fecha o alerta e limpa o erro.
        regra.onNodeWithText("OK").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Erro ao excluir conta").assertDoesNotExist()
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        val b = logado()
        desenhar(b, fontScale = 2f)
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }
}
