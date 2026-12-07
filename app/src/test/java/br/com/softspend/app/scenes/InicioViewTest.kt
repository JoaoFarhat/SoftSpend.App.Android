package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class InicioViewTest {
    @get:Rule val regra = createComposeRule()

    @Test fun mostraNomeDoAppEVersao() {
        regra.setContent { SoftSpendTema { InicioView() } }

        regra.onNodeWithText("SoftSpend").assertIsDisplayed()
        regra.onNodeWithText("Versão 1.0").assertIsDisplayed()
    }

    @Test fun engrenagemAbreOPerfil() {
        var abriu = false
        regra.setContent { SoftSpendTema { InicioView(aoPerfil = { abriu = true }) } }

        regra.onNode(hasContentDescription("Perfil e ajustes")).performClick()

        assert(abriu)
    }
}
