package br.com.softspend.app.scenes

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.UserModel
import br.com.softspend.app.models.contar
import br.com.softspend.app.services.BloqueioSalvo
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.EstadoAutenticacao
import br.com.softspend.app.services.UsuarioSalvo
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowLooper

/**
 * Segurança do formulário rápido (docs/open-finance-e-atalhos-android.md §4.6):
 * nenhum extra nem dado do `Intent` vira valor, título ou gasto, e nada grava
 * sem o toque em "Registrar". Com o bloqueio ligado, a cortina segura o
 * formulário até a digital; desligado, ele abre direto.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class RegistrarGastoActivityTest {
    @get:Rule val regra = createEmptyComposeRule()

    private val app: SoftSpendApp = ApplicationProvider.getApplicationContext()

    @After fun limpar() {
        UsuarioSalvo(app).apagar()
        BloqueioSalvo(app).gravar(false)
    }

    private fun gravarUsuario() {
        val dto = UserDTO("u1", "Ana", "ana", "ana@exemplo.com")
        UsuarioSalvo(app).gravar(dto)
        // O cofre de verdade não abre no Robolectric; a entrada que a máquina
        // confere é a sessão publicada pelo AuthService, então o teste a marca.
        val campo = app.authService.javaClass.getDeclaredField("_estado")
        campo.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (campo.get(app.authService) as MutableStateFlow<EstadoAutenticacao>).update {
            it.copy(usuarioAtual = UserModel(dto), autenticado = true)
        }
    }

    private fun ligarBloqueio() {
        BloqueioSalvo(app).gravar(true)
    }

    private fun campoVazio(descricao: String) {
        regra.onNode(hasContentDescription(descricao))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }

    @Test fun oExtraDoIntentEhIgnoradoENadaGravaAntesDoToque() {
        UsuarioSalvo(app).gravar(UserDTO("u1", "Ana", "ana", "ana@exemplo.com"))
        val intent = Intent(app, RegistrarGastoActivity::class.java)
            .putExtra("valor", "999")
            .putExtra("estabelecimento", "X")
            .putExtra(Intent.EXTRA_TEXT, "R$ 999,00 em X")
            .setData(Uri.parse("softspend://registrar?valor=999&estabelecimento=X"))

        ActivityScenario.launch<RegistrarGastoActivity>(intent).use {
            regra.waitForIdle()
            regra.onNodeWithText("Registrar gasto").assertIsDisplayed()
            campoVazio("Valor em reais")
            campoVazio("Estabelecimento")
            regra.onNodeWithText("999", substring = true).assertDoesNotExist()
        }

        // Nada foi gravado: nem na fila "sem viagem", nem no banco.
        assertFalse(File(app.noBackupFilesDir, ComprasAguardandoViagem.NOME_ARQUIVO).exists())
        assertEquals(0, app.filaCompras.todas().size)
        assertEquals(0, runBlocking { app.container.banco() }.contar("gasto"))
    }

    @Test fun comBloqueioDesligadoOFormularioApareceDireto() {
        gravarUsuario()
        BloqueioSalvo(app).gravar(false)

        ActivityScenario.launch<RegistrarGastoActivity>(Intent(app, RegistrarGastoActivity::class.java)).use {
            regra.waitForIdle()
            regra.onNode(hasContentDescription("Valor em reais")).assertIsDisplayed()
            regra.onNodeWithText(TextosBloqueio.TITULO).assertDoesNotExist()
        }
    }

    @Test fun comBloqueioLigadoOFormularioSoApareceDepoisDoDesbloqueio() {
        gravarUsuario()
        ligarBloqueio()
        // O ProcessLifecycleOwner não recebe o primeiro start no Robolectric;
        // esta é a mesma mensagem que ele dá na partida a frio do processo.
        app.bloqueio.aoComecar()

        ActivityScenario.launch<RegistrarGastoActivity>(Intent(app, RegistrarGastoActivity::class.java)).use {
            regra.waitUntil(10_000) { app.bloqueio.trancado.value }
            regra.waitForIdle()
            regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()
            regra.onNode(hasContentDescription("Valor em reais")).assertDoesNotExist()

            regra.waitUntil(10_000) { ShadowBiometricPrompt.getCurrentPrompt() != null }
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            ShadowLooper.idleMainLooper()
            regra.waitUntil(10_000) { !app.bloqueio.trancado.value }
            regra.waitForIdle()

            regra.onNode(hasContentDescription("Valor em reais")).assertIsDisplayed()
            regra.onNodeWithText(TextosBloqueio.TITULO).assertDoesNotExist()
        }
    }

    @Test fun semUsuarioMostraAbrirOSoftSpend() {
        UsuarioSalvo(app).apagar()
        ActivityScenario.launch<RegistrarGastoActivity>(Intent(app, RegistrarGastoActivity::class.java)).use {
            regra.waitForIdle()
            regra.onNodeWithText("Abra o SoftSpend e entre na sua conta.").assertIsDisplayed()
            regra.onNodeWithText("Abrir o SoftSpend").assertIsDisplayed()
            regra.onNode(hasContentDescription("Valor em reais")).assertDoesNotExist()
        }
    }
}
