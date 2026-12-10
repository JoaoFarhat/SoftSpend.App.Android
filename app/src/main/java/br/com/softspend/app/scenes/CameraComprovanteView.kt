package br.com.softspend.app.scenes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.services.CameraComprovante
import br.com.softspend.app.services.ControladorDeCamera
import br.com.softspend.app.services.EstadoDaCamera
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import kotlinx.coroutines.launch

/** Os textos da tela 9 do iOS, com "Ajustes" → "Configurações" (D8). */
object TextosCamera {
    const val TITULO = "Comprovante"
    const val ENQUADRE = "Enquadre o comprovante inteiro"
    const val FALHOU_FOTO = "Não foi possível tirar a foto. Tente de novo ou use a galeria."
    const val INDISPONIVEL = "Câmera indisponível neste aparelho. Escolha uma foto na galeria ou lance sem foto."
    const val SEM_PERMISSAO = "O SoftSpend não tem acesso à câmera. Libere em Configurações ou escolha uma foto na galeria."
    const val ABRIR_CONFIGURACOES = "Abrir Configurações"
    const val CAMERA_DO_SISTEMA = "Usar a câmera do sistema"
}

// A câmera é sempre escura, nos dois temas (§7.2): branco e preto puros aqui
// não são "cor solta" de tema, são o visor.
private val fundoDoVisor = Color.Black
private val fundoDoAviso = lerp(Color.Black, Color.White, 0.11f)
private val textoDoVisor = Color.White

/**
 * A câmera do Lançar com foto (`CameraComprovanteView.swift` do iOS, tela 9):
 * a câmera própria (CameraX) com a permissão pedida ao entrar, "Galeria"
 * (fotos ou arquivos) e "Sem foto". Sem câmera ou sem permissão, as duas
 * saídas continuam. Sair solta a câmera.
 */
@Composable
fun CameraDoLancar(aoFechar: () -> Unit, aoEscolher: (ResultadoComprovante) -> Unit) {
    val contexto = LocalContext.current
    val dono = LocalLifecycleOwner.current
    val controlador = remember { CameraComprovante(contexto.applicationContext) }
    val temCamera = remember { temCameraNoAparelho(contexto) }
    var permitida by remember { mutableStateOf(temPermissaoDeCamera(contexto)) }
    var previa by remember { mutableStateOf<PreviewView?>(null) }
    val seletores = rememberSeletoresDeComprovante(aoEscolher)

    val pedirPermissao = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { concedida ->
        permitida = concedida
        if (!concedida) controlador.semPermissao()
    }

    // Pede a permissão ao entrar (depois do consentimento). Sem câmera nenhuma, nem pergunta.
    LaunchedEffect(Unit) {
        when {
            !temCamera -> controlador.indisponivel()
            !permitida -> pedirPermissao.launch(Manifest.permission.CAMERA)
        }
    }

    // Voltou das Configurações com a câmera liberada: liga sem sair da tela.
    DisposableEffect(dono) {
        val observador = LifecycleEventObserver { _, evento ->
            if (evento == Lifecycle.Event.ON_RESUME && !permitida && temCamera && temPermissaoDeCamera(contexto)) {
                permitida = true
            }
        }
        dono.lifecycle.addObserver(observador)
        onDispose { dono.lifecycle.removeObserver(observador) }
    }

    // Com a permissão, a moldura mostra a prévia (e o indicador) para o CameraX ter onde ligar.
    LaunchedEffect(permitida) {
        if (permitida && temCamera) controlador.preparar()
    }
    LaunchedEffect(permitida, previa) {
        val vista = previa
        if (permitida && temCamera && vista != null) controlador.ligar(dono, vista)
    }

    // A foto sai de pé na orientação nova (o app não é recriado ao girar).
    val orientacao = LocalConfiguration.current.orientation
    LaunchedEffect(orientacao, previa) {
        previa?.display?.rotation?.let { controlador.girar(it) }
    }

    DisposableEffect(Unit) { onDispose { controlador.soltar() } }

    CameraComprovanteView(
        controlador = controlador,
        seletores = seletores,
        aoFechar = aoFechar,
        aoEscolher = aoEscolher,
        aoAbrirConfiguracoes = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", contexto.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { contexto.startActivity(intent) }
        },
        previa = { modifier ->
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previa = this
                    }
                },
                modifier = modifier,
                onRelease = { vista -> if (previa === vista) previa = null },
            )
        },
    )
}

private fun temPermissaoDeCamera(contexto: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(contexto, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/**
 * O desenho da câmera (sem CameraX: o [controlador] diz o estado e a
 * [previa] é a imagem ao vivo). Fundo preto sempre; topo com ✕, "Comprovante"
 * e o flash; moldura 0,66 com a prévia ou o aviso; "Enquadre o comprovante
 * inteiro"; embaixo "Galeria", o obturador e "Sem foto". Deitado (ou tablet),
 * a moldura à esquerda e os controles à direita.
 */
@Composable
fun CameraComprovanteView(
    controlador: ControladorDeCamera,
    seletores: SeletoresDeComprovante,
    aoFechar: () -> Unit,
    aoEscolher: (ResultadoComprovante) -> Unit,
    aoAbrirConfiguracoes: () -> Unit,
    previa: @Composable (Modifier) -> Unit = {},
) {
    val situacao by controlador.situacao.collectAsState()
    val escopo = rememberCoroutineScope()
    val escolher by rememberUpdatedState(aoEscolher)
    val tirarFoto: () -> Unit = {
        escopo.launch {
            // A falha fica no controlador (a tela pode já ter saído).
            controlador.fotografar()?.let { escolher(ResultadoComprovante.Foto(it)) }
        }
    }
    val texto = if (situacao.falhouFoto) TextosCamera.FALHOU_FOTO else TextosCamera.ENQUADRE

    val mostrarFlash = situacao.estado == EstadoDaCamera.Pronta && situacao.temFlash
    BoxWithConstraints(Modifier.fillMaxSize().background(fundoDoVisor)) {
        val deitado = maxWidth > maxHeight
        if (deitado) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    Topo(mostrarFlash, situacao.flash, aoFechar, controlador::alternarFlash)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 30.dp, vertical = Espaco.p),
                    ) {
                        Moldura(situacao.estado, seletores, aoAbrirConfiguracoes, previa)
                    }
                    TextoDoVisor(texto, Modifier.padding(bottom = Espaco.g))
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(Espaco.g, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.widthIn(min = 140.dp).fillMaxHeight().padding(horizontal = Espaco.g),
                ) {
                    BotaoGaleria(seletores)
                    Obturador(habilitado = situacao.podeFotografar, aoTocar = tirarFoto)
                    BotaoSemFoto { escolher(ResultadoComprovante.SemFoto) }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxSize()) {
                Topo(mostrarFlash, situacao.flash, aoFechar, controlador::alternarFlash)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 30.dp, vertical = Espaco.g),
                ) {
                    Moldura(situacao.estado, seletores, aoAbrirConfiguracoes, previa)
                }
                TextoDoVisor(texto, Modifier.padding(bottom = Espaco.g))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Espaco.g).padding(bottom = Espaco.g),
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { BotaoGaleria(seletores) }
                    Obturador(habilitado = situacao.podeFotografar, aoTocar = tirarFoto)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        BotaoSemFoto { escolher(ResultadoComprovante.SemFoto) }
                    }
                }
            }
        }
    }
}

/** ✕ ("Fechar"), o título e o flash (só quando a câmera tem flash e está pronta). */
@Composable
private fun Topo(mostrarFlash: Boolean, flash: Boolean, aoFechar: () -> Unit, aoFlash: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Espaco.p).padding(top = Espaco.p),
    ) {
        IconButton(onClick = aoFechar, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Close, contentDescription = "Fechar", tint = textoDoVisor)
        }
        Text(
            TextosCamera.TITULO,
            fontSize = 17.sp,
            color = textoDoVisor.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (mostrarFlash) {
            IconButton(onClick = aoFlash, modifier = Modifier.size(48.dp)) {
                Icon(
                    if (flash) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                    contentDescription = if (flash) "Desligar flash" else "Ligar flash",
                    tint = textoDoVisor,
                )
            }
        } else {
            Spacer(Modifier.width(48.dp))
        }
    }
}

/** A moldura 0,66 com a prévia, o indicador ou o aviso. */
@Composable
private fun Moldura(
    estado: EstadoDaCamera,
    seletores: SeletoresDeComprovante,
    aoAbrirConfiguracoes: () -> Unit,
    previa: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .aspectRatio(PROPORCAO_DA_MOLDURA)
            .border(2.dp, textoDoVisor.copy(alpha = 0.85f), RoundedCornerShape(Raio.lista + 4.dp))
            .padding(6.dp)
            .clip(RoundedCornerShape(Raio.lista)),
    ) {
        // A prévia fica no mesmo lugar da composição em `Preparando` e `Pronta`:
        // o CameraX liga nela ainda preparando, e trocar de lugar criaria outra.
        if (estado == EstadoDaCamera.Preparando || estado == EstadoDaCamera.Pronta) previa(Modifier.fillMaxSize())
        when (estado) {
            EstadoDaCamera.Pronta -> Unit
            EstadoDaCamera.Preparando -> Box(
                Modifier.fillMaxSize().background(fundoDoAviso),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = textoDoVisor)
            }
            EstadoDaCamera.Indisponivel -> Aviso(TextosCamera.INDISPONIVEL) {
                // O aparelho tem câmera, mas a sessão própria não abriu: a do sistema (§7.4).
                if (seletores.temCamera) LinkDoAviso(TextosCamera.CAMERA_DO_SISTEMA) { seletores.tirarFotoComCameraDoSistema() }
            }
            EstadoDaCamera.SemPermissao -> Aviso(TextosCamera.SEM_PERMISSAO) {
                LinkDoAviso(TextosCamera.ABRIR_CONFIGURACOES, aoAbrirConfiguracoes)
            }
        }
    }
}

@Composable
private fun Aviso(texto: String, acao: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().background(fundoDoAviso).padding(Espaco.g + 4.dp),
    ) {
        Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = textoDoVisor.copy(alpha = 0.85f))
        Text(texto, fontSize = 15.sp, color = textoDoVisor.copy(alpha = 0.85f), textAlign = TextAlign.Center)
        acao()
    }
}

@Composable
private fun LinkDoAviso(texto: String, aoTocar: () -> Unit) {
    TextButton(onClick = aoTocar, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(texto, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = textoDoVisor)
    }
}

@Composable
private fun TextoDoVisor(texto: String, modifier: Modifier = Modifier) {
    Text(
        texto,
        fontSize = 15.sp,
        color = textoDoVisor.copy(alpha = 0.8f),
        textAlign = TextAlign.Center,
        modifier = modifier.padding(horizontal = Espaco.g),
    )
}

/** "Galeria": menu com "Fotos" e "Arquivos". */
@Composable
private fun BotaoGaleria(seletores: SeletoresDeComprovante) {
    var aberto by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { aberto = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Galeria", fontSize = 17.sp, color = textoDoVisor.copy(alpha = 0.9f))
        }
        QuandoDestrancado {
            DropdownMenu(expanded = aberto, onDismissRequest = { aberto = false }) {
                DropdownMenuItem(
                    text = { Text("Fotos") },
                    leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                    onClick = {
                        aberto = false
                        seletores.abrirFotos()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Arquivos") },
                    leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                    onClick = {
                        aberto = false
                        seletores.abrirArquivos()
                    },
                )
            }
        }
    }
}

@Composable
private fun BotaoSemFoto(aoTocar: () -> Unit) {
    TextButton(onClick = aoTocar, modifier = Modifier.heightIn(min = 48.dp)) {
        Text("Sem foto", fontSize = 17.sp, color = textoDoVisor.copy(alpha = 0.9f))
    }
}

/** O obturador redondo ("Tirar foto"): desligado fora do estado `Pronta` e durante uma foto. */
@Composable
private fun Obturador(habilitado: Boolean, aoTocar: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(LADO_DO_OBTURADOR + 16.dp)
            .alpha(if (habilitado) 1f else 0.35f)
            .border(3.dp, textoDoVisor, CircleShape)
            .clip(CircleShape)
            .clickable(enabled = habilitado, role = Role.Button, onClick = aoTocar)
            .semantics { contentDescription = "Tirar foto" },
    ) {
        Box(Modifier.size(LADO_DO_OBTURADOR).clip(CircleShape).background(textoDoVisor))
    }
}

private const val PROPORCAO_DA_MOLDURA = 0.66f
private val LADO_DO_OBTURADOR = 72.dp
