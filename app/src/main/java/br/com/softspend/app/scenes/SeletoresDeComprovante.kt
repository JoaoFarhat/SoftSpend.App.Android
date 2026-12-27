package br.com.softspend.app.scenes

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.services.ApagarDadosLocais
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.tema.coresTema
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Os jeitos de trazer a nota de fora da câmera própria (docs/comprovante-android.md
 * §7.3 a §7.5): "Fotos" (Photo Picker), "Arquivos" (seletor do sistema) e a
 * câmera do sistema. Nenhum pede permissão de armazenamento (D5).
 */
interface SeletoresDeComprovante {
    /** O aparelho tem alguma câmera (`FEATURE_CAMERA_ANY`). */
    val temCamera: Boolean

    /** "Fotos": `PickVisualMedia(ImageOnly)`. */
    fun abrirFotos()

    /** "Arquivos": `OpenDocument` com imagem e PDF. */
    fun abrirArquivos()

    /**
     * A câmera do sistema (`TakePicture`), a reserva do §7.4; sem câmera no
     * aparelho (ou sem app de câmera), abre as fotos.
     */
    fun tirarFotoComCameraDoSistema()
}

/** Tag de log desta parte (só a classe da exceção vai para o log). */
private const val TAG = "SeletoresDeComprovante"

internal const val FALHA_ABRIR_SELETOR =
    "Não foi possível abrir a escolha de arquivos. Confira se o app Arquivos do celular está ligado."

/**
 * Abre um seletor do sistema sem derrubar o app quando nenhum app atende.
 * Só `Exception` é esperada aqui; um `Error` segue subindo.
 */
internal fun abrirSeletorSemCair(abrir: () -> Unit, aoFalhar: () -> Unit) {
    try {
        abrir()
    } catch (e: Exception) {
        Log.w(TAG, "seletor do sistema: não abriu (${e::class.simpleName})")
        aoFalhar()
    }
}

/** O aparelho tem câmera (qualquer uma). */
fun temCameraNoAparelho(contexto: Context): Boolean =
    contexto.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

/**
 * Lê a foto que a câmera do sistema gravou em `cacheDir/camera/`, deixa de pé
 * (EXIF) e **apaga o arquivo sempre** (é a única exceção ao D4: o JPEG em
 * texto puro existe só entre a câmera do sistema e esta leitura).
 */
internal fun lerEApagarFotoDoSistema(arquivo: File, tirou: Boolean): Bitmap? = try {
    if (!tirou || !arquivo.isFile) {
        null
    } else {
        val tamanho = arquivo.length()
        if (tamanho <= 0 || tamanho > NotaFiscal.LIMITE_LEITURA_IMAGEM) null else NotaFiscal.decodificar(arquivo.readBytes())
    }
} catch (e: Exception) {
    Log.w(TAG, "câmera do sistema: não leu (${e::class.simpleName})")
    null
} finally {
    if (arquivo.exists() && !arquivo.delete()) Log.w(TAG, "câmera do sistema: arquivo não apagou (fica para a limpeza)")
}

/**
 * Os três seletores, ligados ao `ActivityResultRegistry` da tela. O resultado
 * chega em [aoEscolher]: `Arquivo(uri)` para fotos e arquivos (lidos depois
 * pelo `NotaFiscal.abrir`), `Foto(bitmap)` para a câmera do sistema.
 * Cancelar não faz nada.
 */
@Composable
fun rememberSeletoresDeComprovante(aoEscolher: (ResultadoComprovante) -> Unit): SeletoresDeComprovante {
    val contexto = LocalContext.current
    val escolher by rememberUpdatedState(aoEscolher)
    val escopo = rememberCoroutineScope()
    // Só o caminho do arquivo temporário (nada do comprovante): sobrevive à
    // recriação enquanto o app da câmera está aberto.
    var arquivoDaCamera by rememberSaveable { mutableStateOf<String?>(null) }

    val fotos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) escolher(ResultadoComprovante.Arquivo(uri))
    }
    val arquivos = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) escolher(ResultadoComprovante.Arquivo(uri))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { tirou ->
        val caminho = arquivoDaCamera ?: return@rememberLauncherForActivityResult
        arquivoDaCamera = null
        escopo.launch {
            val foto = withContext(Dispatchers.IO) { lerEApagarFotoDoSistema(File(caminho), tirou) }
            if (foto != null) escolher(ResultadoComprovante.Foto(foto))
        }
    }

    fun avisarQueNaoAbriu() {
        Toast.makeText(contexto, FALHA_ABRIR_SELETOR, Toast.LENGTH_SHORT).show()
    }

    fun abrirFotosAgora() {
        abrirSeletorSemCair(
            abrir = { fotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            aoFalhar = ::avisarQueNaoAbriu,
        )
    }

    fun abrirCameraAgora() {
        val pasta = File(contexto.cacheDir, ApagarDadosLocais.PASTA_CAMERA)
        val arquivo = File(pasta, "foto-${UUID.randomUUID()}.jpg")
        try {
            pasta.mkdirs()
            val uri = FileProvider.getUriForFile(contexto, autoridadeDosArquivos(contexto), arquivo)
            arquivoDaCamera = arquivo.absolutePath
            abrirSeletorSemCair(
                abrir = { camera.launch(uri) },
                aoFalhar = {
                    arquivoDaCamera = null
                    arquivo.delete()
                    abrirFotosAgora()
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "câmera do sistema: não abriu (${e::class.simpleName})")
            arquivoDaCamera = null
            arquivo.delete()
            abrirFotosAgora()
        }
    }

    // Com a permissão CAMERA no manifesto, o Android recusa a câmera do
    // sistema enquanto ela não foi concedida: pede antes; negou, abre as fotos.
    val permissao = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { concedida ->
        if (concedida) abrirCameraAgora() else abrirFotosAgora()
    }

    return remember(contexto) {
        object : SeletoresDeComprovante {
            override val temCamera: Boolean = temCameraNoAparelho(contexto)

            override fun abrirFotos() = abrirFotosAgora()

            override fun abrirArquivos() {
                abrirSeletorSemCair(
                    abrir = { arquivos.launch(arrayOf("image/*", NotaFiscal.MIME_PDF)) },
                    aoFalhar = ::avisarQueNaoAbriu,
                )
            }

            override fun tirarFotoComCameraDoSistema() {
                when {
                    !temCamera -> abrirFotosAgora()
                    ContextCompat.checkSelfPermission(contexto, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED -> abrirCameraAgora()
                    else -> permissao.launch(Manifest.permission.CAMERA)
                }
            }
        }
    }
}

/** Um item de diálogo do tamanho de toque certo, à esquerda (o `confirmationDialog` do iOS). */
@Composable
private fun ItemDoDialogo(texto: String, cor: Color, aoTocar: () -> Unit) {
    TextButton(onClick = aoTocar, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(texto, fontSize = 17.sp, color = cor, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * "Adicionar comprovante" (o `escolherComprovante` do iOS, §7.5): "Tirar foto",
 * "Escolher das fotos", "Escolher arquivo" e "Cancelar".
 */
@Composable
fun DialogoAdicionarComprovante(seletores: SeletoresDeComprovante, aoFechar: () -> Unit) {
    QuandoDestrancado {
        AlertDialog(
            onDismissRequest = aoFechar,
            title = { Text("Adicionar comprovante") },
            text = {
                Column {
                    ItemDoDialogo("Tirar foto", coresTema.marcaTexto) {
                        aoFechar()
                        seletores.tirarFotoComCameraDoSistema()
                    }
                    ItemDoDialogo("Escolher das fotos", coresTema.marcaTexto) {
                        aoFechar()
                        seletores.abrirFotos()
                    }
                    ItemDoDialogo("Escolher arquivo", coresTema.marcaTexto) {
                        aoFechar()
                        seletores.abrirArquivos()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = aoFechar) { Text("Cancelar", color = coresTema.marcaTexto) }
            },
        )
    }
}

/** "Comprovante" (já há nota): "Trocar comprovante", "Remover comprovante" (destrutivo) e "Cancelar". */
@Composable
fun DialogoOpcoesComprovante(aoTrocar: () -> Unit, aoRemover: () -> Unit, aoFechar: () -> Unit) {
    QuandoDestrancado {
        AlertDialog(
            onDismissRequest = aoFechar,
            title = { Text("Comprovante") },
            text = {
                Column {
                    ItemDoDialogo("Trocar comprovante", coresTema.marcaTexto) {
                        aoFechar()
                        aoTrocar()
                    }
                    ItemDoDialogo("Remover comprovante", coresTema.estouro) {
                        aoFechar()
                        aoRemover()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = aoFechar) { Text("Cancelar", color = coresTema.marcaTexto) }
            },
        )
    }
}
