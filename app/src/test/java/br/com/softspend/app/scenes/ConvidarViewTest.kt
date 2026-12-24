package br.com.softspend.app.scenes

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI
import br.com.softspend.app.services.ConvitesDaViagem
import br.com.softspend.app.services.ListasDoServidorFalso
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.ConvidarViewModel
import br.com.softspend.app.viewmodels.FrasesDoConvite
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConvidarViewTest {
    @get:Rule val regra = createComposeRule()

    private val usuario = "usuario-teste"
    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco = bancoEmMemoria(contexto)
    private val repo = RepositorioViagens(
        banco = banco,
        api = ListasDoServidorFalso(FakeSyncApi()),
        usuarioAtual = { usuario },
        estaConectado = { true },
        semEspaco = { false },
    )
    private val api = FakeViagemCompartilhadaAPI()
    private val convites = ConvitesDaViagem(api, repo)
    private val ciclo = CicloSoftex(
        backendId = 10,
        userId = usuario,
        valorTotal = BigDecimal("300"),
        gastoTotal = BigDecimal.ZERO,
        diaria = BigDecimal("100"),
        periodo = "01/09 - 03/09",
        titulo = "Lisboa",
    )

    @Before fun preparar() {
        runBlocking { check(banco.cicloDao().inserir(ciclo, usuario)) }
    }

    @After fun fechar() {
        banco.close()
    }

    private fun desenhar(fontScale: Float = 1f): ConvidarViewModel {
        val vm = ConvidarViewModel(
            repo,
            convites,
            SavedStateHandle(mapOf(ConvidarViewModel.ARG_CICLO_ID to ciclo.id.toString())),
        )
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    ConvidarView(vm = vm, aoVoltar = {})
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    private fun esperarTexto(texto: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodesWithText(texto).fetchSemanticsNodes().isNotEmpty()
        }
        regra.waitForIdle()
    }

    @Test fun aberturaMostraAvisoEBotaoGerarSemCodigo() {
        val vm = desenhar()
        esperarTexto("Gerar código")

        regra.onNodeWithText(FrasesDoConvite.AVISO_GERAR_NOVO).assertIsDisplayed()
        regra.onNodeWithText("Gerar código").assertIsDisplayed().assertIsEnabled()
        regra.onNodeWithText("Copiar").assertDoesNotExist()
        regra.onNodeWithText("Compartilhar").assertDoesNotExist()
        regra.onNodeWithText("Cancelar convite").assertDoesNotExist()
        assertTrue(api.chamadas.isEmpty())

        regra.onNodeWithText("Gerar código").performClick()
        regra.waitUntil(30_000) { vm.estado.value.codigo == "ABCD2345" }

        assertEquals(listOf("GERAR 10"), api.chamadas)
    }

    @Test fun avisoApareceInteiroComFonteEmDobro() {
        desenhar(fontScale = 2f)
        esperarTexto(FrasesDoConvite.AVISO_GERAR_NOVO)

        val no = regra.onNodeWithText(FrasesDoConvite.AVISO_GERAR_NOVO, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
        assertFalse("aviso ficou cortado na fonte 200%", layoutDe(no).cortado())
        regra.onNodeWithText("Gerar código").assertIsDisplayed()
    }

    private fun layoutDe(no: SemanticsNode): TextLayoutResult {
        val acao = no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertNotNull("nó sem GetTextLayoutResult: $no", acao)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("GetTextLayoutResult recusado", acao!!(layouts))
        return layouts.single()
    }

    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)
}
