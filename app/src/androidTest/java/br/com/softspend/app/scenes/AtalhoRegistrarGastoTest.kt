package br.com.softspend.app.scenes

import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Build
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.UsuarioSalvo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O atalho estático "Registrar gasto" no emulador (fase 6b,
 * docs/open-finance-e-atalhos-android.md §4.7): o atalho publicado pelo
 * manifesto abre o formulário (não exportado) e a compra sem viagem vai para
 * a fila que o aviso do Início mostra.
 *
 * O teste lê o atalho pelo `ShortcutManager` (API 30+) e abre o Intent dele
 * como o launcher faria — o toque no ícone de verdade, num launcher de
 * verdade, fica para a conferência à mão no celular (§4.6).
 *
 * Rodar com o emulador ligado: `./gradlew connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class AtalhoRegistrarGastoTest {
    @get:Rule val regra = createEmptyComposeRule()

    private val contexto = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = contexto.applicationContext as SoftSpendApp
    private val usuario = UsuarioSalvo(contexto)
    private val userId = "instrumentado-6b"
    private var usuarioAntes: UserDTO? = null

    @Before fun preparar() {
        assumeTrue("getShortcuts(FLAG_MATCH_MANIFEST) só existe no Android 11+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        usuarioAntes = usuario.ler()
        usuario.gravar(UserDTO(userId, "Teste", "teste", "teste@exemplo.com"))
        ComprasAguardandoViagem.removerDoUsuario(contexto.noBackupFilesDir, userId)
    }

    @After fun limpar() {
        ComprasAguardandoViagem.removerDoUsuario(contexto.noBackupFilesDir, userId)
        usuarioAntes?.let { usuario.gravar(it) } ?: usuario.apagar()
    }

    @Test fun oAtalhoDoIconeAbreOFormularioEACompraVaiParaAFila() {
        val atalhos = contexto.getSystemService(ShortcutManager::class.java)
            .getShortcuts(ShortcutManager.FLAG_MATCH_MANIFEST)
        val atalho = atalhos.firstOrNull { it.id == "registrar_gasto" }
        assertNotNull("o atalho estático não foi publicado", atalho)
        val intent = atalho!!.intent!!
        assertEquals(RegistrarGastoActivity::class.java.name, intent.component?.className)
        assertEquals(contexto.packageName, intent.component?.packageName)

        ActivityScenario.launch<RegistrarGastoActivity>(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            regra.onNode(hasContentDescription("Valor em reais")).performTextInput("12,34")
            regra.onNode(hasContentDescription("Estabelecimento")).performTextInput("Padaria")
            regra.onNodeWithText("Registrar").performClick()
            regra.waitUntil(30_000) {
                regra.onAllNodes(hasText("guardado", substring = true) or hasText("registrado em", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }

        // Sem viagem aberta hoje para este usuário de teste: foi para a fila do aviso do Início.
        val fila = app.filaCompras.ler(userId)
        assertEquals(1, fila.size)
        assertEquals("Padaria", fila.single().estabelecimento)
    }
}
