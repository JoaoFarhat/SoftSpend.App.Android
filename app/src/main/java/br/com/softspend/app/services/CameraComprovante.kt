package br.com.softspend.app.services

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Os estados da câmera do comprovante (docs/comprovante-android.md §7.2). */
enum class EstadoDaCamera { Preparando, Pronta, Indisponivel, SemPermissao }

/** O que a tela da câmera desenha. */
data class SituacaoDaCamera(
    val estado: EstadoDaCamera = EstadoDaCamera.Preparando,
    /** A câmera traseira tem flash: só então o botão aparece. */
    val temFlash: Boolean = false,
    val flash: Boolean = false,
    /** Uma foto em andamento: o segundo toque não tira outra. */
    val fotografando: Boolean = false,
    /** A última foto falhou (ou passou de 10 s): "Não foi possível tirar a foto…". */
    val falhouFoto: Boolean = false,
) {
    val podeFotografar: Boolean get() = estado == EstadoDaCamera.Pronta && !fotografando
}

/**
 * A câmera vista pela tela (`CameraComprovante` do iOS). A real é a
 * [CameraComprovante] (CameraX); os testes usam uma falsa em cada estado.
 */
interface ControladorDeCamera {
    val situacao: StateFlow<SituacaoDaCamera>

    fun alternarFlash()

    /** Tira a foto, já de pé; `null` = falhou (o aviso fica na [situacao]) ou não estava pronta. */
    suspend fun fotografar(): Bitmap?
}

/**
 * A câmera própria do comprovante com CameraX (§7.2): `Preview` +
 * `ImageCapture` na câmera traseira, ligados ao ciclo de vida da tela.
 *
 * A foto **nunca vira arquivo** (D4): `takePicture` com
 * `OnImageCapturedCallback` entrega o JPEG em memória, que é decodificado com
 * a rotação do `ImageInfo` (§4.2); o `ImageProxy` fecha sempre.
 */
class CameraComprovante(private val contexto: Context) : ControladorDeCamera {
    private val _situacao = MutableStateFlow(SituacaoDaCamera())
    override val situacao: StateFlow<SituacaoDaCamera> = _situacao.asStateFlow()

    private var provedor: ProcessCameraProvider? = null
    private var captura: ImageCapture? = null
    private var camera: Camera? = null
    private var executor: ExecutorDasFotos? = null

    /** `false` depois de [soltar]: um `ligar` que chega atrasado não abre a câmera. */
    private var ativa = false

    /** Com a permissão: a tela mostra a prévia (com o indicador) para [ligar] ter onde abrir. */
    fun preparar() {
        if (_situacao.value.estado != EstadoDaCamera.Pronta) {
            _situacao.update { it.copy(estado = EstadoDaCamera.Preparando) }
        }
    }

    /** Sem a permissão (negada agora ou antes). */
    fun semPermissao() {
        _situacao.update { it.copy(estado = EstadoDaCamera.SemPermissao) }
    }

    /** Sem câmera traseira, ou a sessão não abriu. */
    fun indisponivel() {
        _situacao.update { it.copy(estado = EstadoDaCamera.Indisponivel) }
    }

    /** Liga a câmera traseira à [previa] e ao ciclo de vida de [dono] (a permissão já foi dada). */
    fun ligar(dono: LifecycleOwner, previa: PreviewView) {
        ativa = true
        _situacao.update { it.copy(estado = EstadoDaCamera.Preparando) }
        val futuro = try {
            ProcessCameraProvider.getInstance(contexto)
        } catch (e: Exception) {
            registrar("provedor", e)
            indisponivel()
            return
        }
        futuro.addListener({
            if (!ativa) return@addListener
            try {
                val p = futuro.get()
                provedor = p
                if (!p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    indisponivel()
                    return@addListener
                }
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previa.surfaceProvider)
                val resolucao = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(LARGURA_MAXIMA, ALTURA_MAXIMA), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER),
                    )
                    .build()
                val novaCaptura = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(resolucao)
                    .setTargetRotation(previa.display?.rotation ?: Surface.ROTATION_0)
                    .build()
                novaCaptura.flashMode = if (_situacao.value.flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                p.unbindAll()
                val ligada = p.bindToLifecycle(dono, CameraSelector.DEFAULT_BACK_CAMERA, preview, novaCaptura)
                captura = novaCaptura
                camera = ligada
                if (executor == null) executor = ExecutorDasFotos()
                _situacao.update {
                    it.copy(estado = EstadoDaCamera.Pronta, temFlash = ligada.cameraInfo.hasFlashUnit())
                }
            } catch (e: Exception) {
                registrar("ligar", e)
                indisponivel()
            }
        }, ContextCompat.getMainExecutor(contexto))
    }

    /** A tela girou: a foto sai de pé na orientação nova. */
    fun girar(rotacao: Int) {
        captura?.targetRotation = rotacao
    }

    /** Sair da tela solta a câmera e o que estiver em voo. */
    fun soltar() {
        ativa = false
        try {
            provedor?.unbindAll()
        } catch (e: Exception) {
            registrar("soltar", e)
        }
        captura = null
        camera = null
        // Uma foto em voo ainda recebe a resposta: o executor encerrado roda o
        // callback na hora (fecha o `ImageProxy`), em vez de recusar.
        executor?.encerrar()
        executor = null
        _situacao.update { it.copy(fotografando = false) }
    }

    override fun alternarFlash() {
        val s = _situacao.value
        if (s.estado != EstadoDaCamera.Pronta || !s.temFlash) return
        val ligado = !s.flash
        captura?.flashMode = if (ligado) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        _situacao.update { it.copy(flash = ligado) }
    }

    override suspend fun fotografar(): Bitmap? {
        val cap = captura ?: return null
        val exec = executor ?: return null
        if (!_situacao.value.podeFotografar) return null
        _situacao.update { it.copy(fotografando = true, falhouFoto = false) }
        try {
            val foto = withTimeoutOrNull(LIMITE_DA_FOTO_MS) { capturar(cap, exec) }
            if (foto == null) _situacao.update { it.copy(falhouFoto = true) }
            return foto
        } finally {
            _situacao.update { it.copy(fotografando = false) }
        }
    }

    /** O JPEG em memória → bitmap de pé. O `ImageProxy` fecha sempre, também no erro. */
    private suspend fun capturar(cap: ImageCapture, exec: ExecutorDasFotos): Bitmap? {
        val lida = suspendCancellableCoroutine<Pair<ByteArray, Int>?> { continuacao ->
            // A tela saiu (`soltar`) entre o toque e o disparo: o `takePicture`
            // pode lançar; vira "foto falhou", nunca derruba o app.
            dispararFoto(falhou = { e ->
                registrar("disparar a foto", e)
                if (continuacao.isActive) continuacao.resume(null)
            }) {
                cap.takePicture(
                exec,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val resultado = try {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            bytes to image.imageInfo.rotationDegrees
                        } catch (e: Exception) {
                            registrar("ler a foto", e)
                            null
                        } finally {
                            image.close()
                        }
                        // Cancelada (passou de 10 s ou a tela saiu): o resume é ignorado.
                        continuacao.resume(resultado)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        registrar("tirar a foto", exception)
                        continuacao.resume(null)
                    }
                },
                )
            }
        } ?: return null
        return withContext(Dispatchers.Default) { NotaFiscal.decodificar(lida.first, lida.second) }
    }

    private fun registrar(onde: String, e: Throwable) {
        Log.w(TAG, "$onde: falhou (${e::class.simpleName})")
    }

    companion object {
        private const val TAG = "CameraComprovante"

        /** ~12 MP (§7.2): o `ResolutionSelector` desce para a mais próxima abaixo. */
        const val LARGURA_MAXIMA = 4000
        const val ALTURA_MAXIMA = 3000

        /** Passou disto, desiste da foto (§7.2). */
        const val LIMITE_DA_FOTO_MS = 10_000L
    }
}

/**
 * Chama [tirar]; se ele lançar (o executor já foi encerrado, a captura já
 * foi solta), entrega a exceção a [falhou] em vez de derrubar o app.
 */
internal inline fun dispararFoto(falhou: (Exception) -> Unit, tirar: () -> Unit) {
    try {
        tirar()
    } catch (e: Exception) {
        falhou(e)
    }
}

/**
 * O executor dos callbacks da foto, que **nunca recusa** tarefa: enquanto
 * ativo, roda numa thread própria; depois de [encerrar] (a tela saiu com
 * uma foto em voo), roda a tarefa na hora, na thread de quem chamou. Assim o
 * callback atrasado do CameraX não vira `RejectedExecutionException` e o
 * `ImageProxy` sempre fecha.
 */
internal class ExecutorDasFotos(
    private val criar: () -> ExecutorService = { Executors.newSingleThreadExecutor() },
) : Executor {
    private val trava = Any()
    private var fila: ExecutorService? = criar()

    override fun execute(tarefa: Runnable) {
        val atual = synchronized(trava) { fila }
        if (atual == null) {
            tarefa.run()
            return
        }
        try {
            atual.execute(tarefa)
        } catch (e: RejectedExecutionException) {
            // Encerrado entre a leitura da fila e o `execute`.
            tarefa.run()
        }
    }

    /** Para de aceitar tarefas na thread própria (as que já estão na fila terminam). */
    fun encerrar() {
        synchronized(trava) {
            fila?.shutdown()
            fila = null
        }
    }
}
