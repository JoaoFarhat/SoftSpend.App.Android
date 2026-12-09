package br.com.softspend.app.scenes

import android.graphics.Bitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.services.AplicarLeitura
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.EstadoDaCamera
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O Lançar com foto na tela (docs/comprovante-android.md §8.1 a §8.3 e
 * §12.7): o consentimento (os dois botões gravam o certo e ele aparece uma
 * vez só), a câmera (falsa) e o Confirmar com a leitura em andamento (status,
 * região ao vivo, campo editado não muda).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LancarComFotoViewTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private val servidor = CompletableDeferred<Unit>()
    private val leitor: suspend (Bitmap, AplicarLeitura) -> String? = { _, aplicar ->
        aplicar("Padaria Local", BigDecimal("10.00"), null)
        servidor.await()
        aplicar("Padaria do Zé", BigDecimal("43.10"), null)
        null
    }

    private fun vm(consentimento: ConsentimentoEmMemoria, comFoto: Boolean = true): LancarGastoViewModel {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        repo.viagens.value = listOf(viagem)
        val args = mutableMapOf<String, Any?>(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())
        if (comFoto) args[LancarGastoViewModel.ARG_COM_FOTO] = true
        return LancarGastoViewModel(repo, relogio, SavedStateHandle(args), consentimento = consentimento, lerComprovante = leitor)
    }

    private fun desenhar(vm: LancarGastoViewModel, aoVoltar: () -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                LancarGastoView(
                    vm = vm,
                    aoVoltar = aoVoltar,
                    camera = { fechar, escolher ->
                        CameraComprovanteView(
                            controlador = CameraFalsa(EstadoDaCamera.Pronta),
                            seletores = SeletoresFalsos(),
                            aoFechar = fechar,
                            aoEscolher = escolher,
                            aoAbrirConfiguracoes = {},
                        )
                    },
                )
            }
        }
        regra.waitForIdle()
    }

    private fun naoExiste(texto: String) =
        assertTrue("\"$texto\" não devia aparecer", regra.onAllNodes(hasText(texto)).fetchSemanticsNodes().isEmpty())

    @Test fun consentimentoMostraOsTextosEPermitirGravaTrue() {
        val c = ConsentimentoEmMemoria(null)
        desenhar(vm(c))
        regra.onNodeWithText(TextosConsentimento.TITULO).assertIsDisplayed()
        regra.onNodeWithText(TextosConsentimento.CORPO).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText(TextosConsentimento.DEPOIS).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText(TextosConsentimento.RECUSAR).assertIsDisplayed()

        regra.onNodeWithText(TextosConsentimento.PERMITIR).performClick()
        regra.waitForIdle()
        assertEquals(true, c.leituraAutomatica)
        regra.onNodeWithText(TextosCamera.ENQUADRE).assertIsDisplayed()
        naoExiste(TextosConsentimento.TITULO)
    }

    @Test fun agoraNaoGravaFalseEAbreACamera() {
        val c = ConsentimentoEmMemoria(null)
        desenhar(vm(c))
        regra.onNodeWithText(TextosConsentimento.RECUSAR).performClick()
        regra.waitForIdle()
        assertEquals(false, c.leituraAutomatica)
        regra.onNodeWithText(TextosCamera.ENQUADRE).assertIsDisplayed()
    }

    @Test fun consentimentoJaRespondidoNaoApareceDeNovo() {
        desenhar(vm(ConsentimentoEmMemoria(false)))
        naoExiste(TextosConsentimento.TITULO)
        regra.onNodeWithText(TextosCamera.ENQUADRE).assertIsDisplayed()
    }

    @Test fun lancarSemFotoNuncaMostraOConsentimento() {
        desenhar(vm(ConsentimentoEmMemoria(null), comFoto = false))
        naoExiste(TextosConsentimento.TITULO)
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        regra.onNodeWithText("Novo gasto").assertIsDisplayed()
        regra.onNode(hasContentDescription("Adicionar comprovante")).assertIsDisplayed()
    }

    @Test fun fotografarAbreOConfirmarLendoComRegiaoAoVivo() {
        val modelo = vm(ConsentimentoEmMemoria(true))
        desenhar(modelo)
        regra.onNodeWithContentDescription("Tirar foto").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Refazer foto").assertIsDisplayed()
        val aoVivo = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        regra.onNode(hasText("Lendo o comprovante com o Google Gemini") and aoVivo).assertIsDisplayed()
        regra.onNode(hasContentDescription("Comprovante anexado. Trocar ou remover")).assertIsDisplayed()
        assertEquals("Padaria Local", modelo.estado.value.rascunho.titulo)

        // A pessoa corrige o valor; a resposta do servidor não o sobrescreve.
        modelo.mudarValor("50,00")
        servidor.complete(Unit)
        regra.waitForIdle()
        regra.onNode(hasText("Lido do comprovante. Confira.") and aoVivo).assertIsDisplayed()
        assertEquals("50,00", modelo.estado.value.rascunho.valorTexto)
        assertEquals("Padaria do Zé", modelo.estado.value.rascunho.titulo)
    }

    @Test fun refazerFotoVoltaACamera() {
        desenhar(vm(ConsentimentoEmMemoria(false)))
        regra.onNodeWithContentDescription("Tirar foto").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Comprovante anexado").assertIsDisplayed()
        regra.onNodeWithText("Refazer foto").performClick()
        regra.waitForIdle()
        regra.onNodeWithText(TextosCamera.ENQUADRE).assertIsDisplayed()
    }

    @Test fun fecharACameraSemNadaFechaOLancar() {
        var fechou = false
        desenhar(vm(ConsentimentoEmMemoria(true))) { fechou = true }
        regra.onNodeWithContentDescription("Fechar").performClick()
        regra.waitForIdle()
        assertTrue(fechou)
    }
}
