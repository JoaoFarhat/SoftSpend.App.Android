package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A ajuda "Atalho Registrar gasto" do Perfil (docs/open-finance-e-atalhos-android.md §4.2). */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ComoUsarAtalhoViewTest {
    @get:Rule val regra = createComposeRule()

    private fun desenhar(versaoSdk: Int) {
        regra.setContent { SoftSpendTema { ComoUsarAtalhoView(aoVoltar = {}, versaoSdk = versaoSdk) } }
        regra.waitForIdle()
    }

    @Test fun mostraComoUsarEOQueEsperar() {
        desenhar(versaoSdk = 34)
        regra.onNodeWithText("Atalho Registrar gasto").assertIsDisplayed()
        regra.onNodeWithText("Como usar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("O que esperar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("compras esperando uma viagem", substring = true).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Adicionar às Configurações rápidas").performScrollTo().assertIsDisplayed()
    }

    /** Antes do Android 13 o app não consegue sugerir o bloco: o botão não aparece. */
    @Test fun android12NaoTemOBotaoDeSugerirOBloco() {
        desenhar(versaoSdk = 32)
        regra.onNodeWithText("Adicionar às Configurações rápidas").assertDoesNotExist()
    }
}
