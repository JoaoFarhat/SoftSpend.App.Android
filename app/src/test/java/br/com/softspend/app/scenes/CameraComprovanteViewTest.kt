package br.com.softspend.app.scenes

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.services.ControladorDeCamera
import br.com.softspend.app.services.EstadoDaCamera
import br.com.softspend.app.services.SituacaoDaCamera
import br.com.softspend.app.tema.SoftSpendTema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A câmera falsa (§12.7): fica no estado que o teste manda e devolve [foto] ao fotografar. */
internal class CameraFalsa(estado: EstadoDaCamera, temFlash: Boolean = false, falhouFoto: Boolean = false) : ControladorDeCamera {
    val estadoAtual = MutableStateFlow(SituacaoDaCamera(estado = estado, temFlash = temFlash, falhouFoto = falhouFoto))
    override val situacao: StateFlow<SituacaoDaCamera> = estadoAtual
    var fotos = 0
    var flashes = 0
    val foto: Bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)

    override fun alternarFlash() {
        flashes++
        estadoAtual.value = estadoAtual.value.copy(flash = !estadoAtual.value.flash)
    }

    override suspend fun fotografar(): Bitmap? {
        fotos++
        return foto
    }
}

/** Os seletores falsos: só contam os toques. */
internal class SeletoresFalsos(override val temCamera: Boolean = true) : SeletoresDeComprovante {
    val chamadas = mutableListOf<String>()
    override fun abrirFotos() { chamadas += "fotos" }
    override fun abrirArquivos() { chamadas += "arquivos" }
    override fun tirarFotoComCameraDoSistema() { chamadas += "sistema" }
}

/**
 * A tela da câmera do comprovante (docs/comprovante-android.md §7.2 e §12.7)
 * nos quatro estados, com um controlador falso: textos, "Abrir
 * Configurações", "Usar a câmera do sistema", flash e o obturador desligado
 * fora do `Pronta`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraComprovanteViewTest {
    @get:Rule val regra = createComposeRule()

    private val escolhidos = mutableListOf<ResultadoComprovante>()
    private var fechou = false
    private var configuracoes = 0

    private fun desenhar(camera: CameraFalsa, seletores: SeletoresFalsos = SeletoresFalsos()) {
        regra.setContent {
            SoftSpendTema(escuro = true) {
                CameraComprovanteView(
                    controlador = camera,
                    seletores = seletores,
                    aoFechar = { fechou = true },
                    aoEscolher = { escolhidos += it },
                    aoAbrirConfiguracoes = { configuracoes++ },
                )
            }
        }
        regra.waitForIdle()
    }

    @Test fun preparandoMostraOsControlesEOObturadorDesligado() {
        desenhar(CameraFalsa(EstadoDaCamera.Preparando))
        regra.onNodeWithText("Comprovante").assertIsDisplayed()
        regra.onNodeWithText("Enquadre o comprovante inteiro").assertIsDisplayed()
        regra.onNodeWithText("Galeria").assertIsDisplayed()
        regra.onNodeWithText("Sem foto").assertIsDisplayed()
        regra.onNodeWithContentDescription("Tirar foto").assertIsNotEnabled()
        regra.onNodeWithContentDescription("Fechar").assertIsDisplayed()
    }

    @Test fun prontaFotografaEDevolveAFoto() {
        val camera = CameraFalsa(EstadoDaCamera.Pronta)
        desenhar(camera)
        regra.onNodeWithContentDescription("Tirar foto").assertIsEnabled().performClick()
        regra.waitForIdle()
        assertEquals(1, camera.fotos)
        val escolhido = escolhidos.single()
        assertTrue(escolhido is ResultadoComprovante.Foto)
        assertTrue((escolhido as ResultadoComprovante.Foto).imagem === camera.foto)
    }

    @Test fun indisponivelAvisaEOfereceACameraDoSistema() {
        val seletores = SeletoresFalsos(temCamera = true)
        desenhar(CameraFalsa(EstadoDaCamera.Indisponivel), seletores)
        regra.onNodeWithText(TextosCamera.INDISPONIVEL).assertIsDisplayed()
        regra.onNodeWithContentDescription("Tirar foto").assertIsNotEnabled()
        regra.onNodeWithText(TextosCamera.CAMERA_DO_SISTEMA).performClick()
        assertEquals(listOf("sistema"), seletores.chamadas)
    }

    @Test fun indisponivelSemCameraNenhumaNaoOfereceACameraDoSistema() {
        desenhar(CameraFalsa(EstadoDaCamera.Indisponivel), SeletoresFalsos(temCamera = false))
        regra.onNodeWithText(TextosCamera.INDISPONIVEL).assertIsDisplayed()
        assertTrue(regra.onAllNodes(androidx.compose.ui.test.hasText(TextosCamera.CAMERA_DO_SISTEMA)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun semPermissaoAvisaEAbreAsConfiguracoes() {
        desenhar(CameraFalsa(EstadoDaCamera.SemPermissao))
        regra.onNodeWithText(TextosCamera.SEM_PERMISSAO).assertIsDisplayed()
        regra.onNodeWithContentDescription("Tirar foto").assertIsNotEnabled()
        regra.onNodeWithText(TextosCamera.ABRIR_CONFIGURACOES).performClick()
        assertEquals(1, configuracoes)
        // A galeria e o "Sem foto" continuam.
        regra.onNodeWithText("Galeria").assertIsDisplayed()
        regra.onNodeWithText("Sem foto").assertIsDisplayed()
    }

    @Test fun galeriaAbreFotosEArquivos() {
        val seletores = SeletoresFalsos()
        desenhar(CameraFalsa(EstadoDaCamera.SemPermissao), seletores)
        regra.onNodeWithText("Galeria").performClick()
        regra.onNodeWithText("Fotos").performClick()
        regra.onNodeWithText("Galeria").performClick()
        regra.onNodeWithText("Arquivos").performClick()
        assertEquals(listOf("fotos", "arquivos"), seletores.chamadas)
    }

    @Test fun semFotoEFecharDevolvemOQueAPessoaEscolheu() {
        desenhar(CameraFalsa(EstadoDaCamera.Pronta))
        regra.onNodeWithText("Sem foto").performClick()
        assertEquals(listOf<ResultadoComprovante>(ResultadoComprovante.SemFoto), escolhidos)
        regra.onNodeWithContentDescription("Fechar").performClick()
        assertTrue(fechou)
    }

    @Test fun semFlashNaoMostraOBotao() {
        val semFlash = CameraFalsa(EstadoDaCamera.Pronta, temFlash = false)
        desenhar(semFlash)
        assertTrue(regra.onAllNodes(hasContentDescription("Ligar flash")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun flashLigaEDesliga() {
        val camera = CameraFalsa(EstadoDaCamera.Pronta, temFlash = true)
        desenhar(camera)
        regra.onNodeWithContentDescription("Ligar flash").performClick()
        regra.waitForIdle()
        assertEquals(1, camera.flashes)
        regra.onNodeWithContentDescription("Desligar flash").assertIsDisplayed()
    }

    @Test fun fotoQueFalhouMostraOAviso() {
        desenhar(CameraFalsa(EstadoDaCamera.Pronta, falhouFoto = true))
        regra.onNodeWithText(TextosCamera.FALHOU_FOTO).assertIsDisplayed()
    }
}
