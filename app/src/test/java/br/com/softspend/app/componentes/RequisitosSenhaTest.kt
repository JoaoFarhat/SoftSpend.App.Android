package br.com.softspend.app.componentes

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import br.com.softspend.app.services.RegraSenha
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Leitura de tela da sexta linha da lista de requisitos ("atendido"/"não atendido"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RequisitosSenhaTest {
    @get:Rule val regraCompose = createComposeRule()

    private fun desenhar(senha: String) {
        regraCompose.setContent {
            SoftSpendTema {
                RequisitosSenha(regra = RegraSenha(senha))
            }
        }
        regraCompose.waitForIdle()
    }

    private fun linhaDoMaximoComEstado(estado: String) =
        hasText("No máximo 128 caracteres") and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, estado)

    @Test fun senhaCom129CaracteresMarcaMaximoComoNaoAtendido() {
        desenhar("Aa1!" + "a".repeat(125))

        regraCompose.onNode(linhaDoMaximoComEstado("não atendido")).assertIsDisplayed()
    }

    @Test fun senhaCurtaMarcaMaximoComoAtendido() {
        desenhar("Aa1!aaaa")

        regraCompose.onNode(linhaDoMaximoComEstado("atendido")).assertIsDisplayed()
    }

    @Test fun senhaVaziaMarcaMaximoComoAtendido() {
        desenhar("")

        regraCompose.onNode(linhaDoMaximoComEstado("atendido")).assertIsDisplayed()
    }
}
