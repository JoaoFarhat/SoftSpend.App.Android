package br.com.softspend.app.componentes

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class AbrirLinkTest {
    @Test fun erroNaAberturaNaoSobeEChamaAoFalharUmaVez() {
        var falhas = 0
        val abridor = AbridorDeLinkSeguro(
            object : UriHandler {
                override fun openUri(uri: String) {
                    throw IllegalArgumentException("sem navegador")
                }
            },
            { falhas++ },
        )

        abridor.openUri("https://softspend.com.br/termos")

        assertEquals(1, falhas)
    }

    @Test fun aberturaBemSucedidaPassaEnderecoExatoENaoChamaAoFalhar() {
        val endereco = "https://softspend.com.br/privacidade"
        val abertos = mutableListOf<String>()
        var falhas = 0
        val abridor = AbridorDeLinkSeguro(
            object : UriHandler {
                override fun openUri(uri: String) {
                    abertos += uri
                }
            },
            { falhas++ },
        )

        abridor.openUri(endereco)

        assertEquals(listOf(endereco), abertos)
        assertEquals(0, falhas)
    }

    @Test fun erroGraveSobeSemChamarAoFalhar() {
        var falhas = 0
        val abridor = AbridorDeLinkSeguro(
            object : UriHandler {
                override fun openUri(uri: String) {
                    throw AssertionError("erro grave")
                }
            },
            { falhas++ },
        )

        assertThrows(AssertionError::class.java) {
            abridor.openUri("https://softspend.com.br/suporte")
        }
        assertEquals(0, falhas)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AbrirLinkComposeTest {
    @get:Rule val regra = createComposeRule()

    @Test fun tocarNoLinkQueFalhaNaoDerrubaEChamaAoFalhar() {
        var falhas = 0
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(
                    LocalUriHandler provides AbridorDeLinkSeguro(
                        object : UriHandler {
                            override fun openUri(uri: String) {
                                throw IllegalArgumentException("sem navegador")
                            }
                        },
                        { falhas++ },
                    ),
                ) {
                    Text(
                        text = buildAnnotatedString {
                            withLink(LinkAnnotation.Url("https://softspend.com.br/termos")) {
                                append("Termos de Uso")
                            }
                        },
                    )
                }
            }
        }

        regra.onNodeWithText("Termos de Uso").performTouchInput {
            down(center)
            up()
        }
        regra.waitForIdle()

        assertEquals(1, falhas)
    }
}
