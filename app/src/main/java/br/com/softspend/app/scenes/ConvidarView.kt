package br.com.softspend.app.scenes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.ConvidarViewModel
import br.com.softspend.app.viewmodels.FrasesDoConvite
import kotlinx.coroutines.delay

/**
 * "Convidar" (viagem compartilhada, só o dono): abre com o aviso de que gerar
 * cancela o código anterior e o botão "Gerar código". Com código na tela: o
 * código grande, "Copiar", "Compartilhar", "Gerar novo código" e "Cancelar
 * convite". O código só existe nesta tela.
 */
@Composable
fun ConvidarView(vm: ConvidarViewModel, aoVoltar: () -> Unit) {
    val estado by vm.estado.collectAsState()
    val contexto = LocalContext.current
    var copiado by remember { mutableStateOf(false) }

    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }
    LaunchedEffect(copiado) {
        if (copiado) {
            delay(2_000)
            copiado = false
        }
    }
    // O código mudou (novo ou cancelado): o "Copiado" era do anterior.
    LaunchedEffect(estado.codigo) { copiado = false }

    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Convidar", aoVoltar = aoVoltar)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g)
                .padding(bottom = Espaco.g),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Espaco.m),
                modifier = Modifier.larguraLegivel().padding(top = Espaco.g),
            ) {
                val codigo = estado.codigo
                when {
                    codigo != null -> {
                        Text(
                            codigo,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 4.sp,
                            textAlign = TextAlign.Center,
                            color = coresTema.texto,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(Raio.lista))
                                .background(coresTema.superficie)
                                .padding(vertical = Espaco.g)
                                // O TalkBack soletra: "Código do convite: A B C D 2 3 4 5".
                                .clearAndSetSemantics {
                                    contentDescription = "Código do convite: ${codigo.toList().joinToString(" ")}"
                                },
                        )
                        Text(FrasesDoConvite.VALIDADE, fontSize = 15.sp, color = coresTema.textoFraco)
                        BotaoPrincipal(
                            if (copiado) "Copiado" else "Copiar",
                            onClick = { if (copiarCodigo(contexto, codigo)) copiado = true },
                            enabled = !estado.ocupado,
                        )
                        BotaoSecundario(
                            "Compartilhar",
                            onClick = { estado.textoParaCompartilhar?.let { compartilharConvite(contexto, it) } },
                            enabled = !estado.ocupado,
                        )
                        Text(
                            FrasesDoConvite.AVISO_GERAR_NOVO,
                            fontSize = 13.sp,
                            color = coresTema.textoFraco,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = Espaco.g),
                        )
                        BotaoSecundario("Gerar novo código", onClick = { vm.gerar() }, enabled = !estado.ocupado)
                        TextButton(
                            onClick = { vm.cancelar() },
                            enabled = !estado.ocupado,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Cancelar convite", color = coresTema.estouro, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    estado.gerando -> Box(Modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = coresTema.marca,
                            modifier = Modifier.semantics { contentDescription = "Gerando o código" },
                        )
                    }
                    else -> {
                        Text(
                            FrasesDoConvite.AVISO_GERAR_NOVO,
                            fontSize = 13.sp,
                            color = coresTema.textoFraco,
                            textAlign = TextAlign.Center,
                        )
                        BotaoPrincipal("Gerar código", onClick = { vm.gerar() }, enabled = !estado.ocupado)
                    }
                }
            }
        }
    }

    if (estado.pedirAssinatura) {
        DialogoDeAssinatura(aoFechar = { vm.assinaturaVista() })
    }
    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/**
 * O `403 subscription_required` do convite: o aviso de assinatura (o app ainda
 * não tem a tela de planos; o [br.com.softspend.app.services.AcessoAssinatura]
 * é quem a abrirá).
 */
@Composable
internal fun DialogoDeAssinatura(aoFechar: () -> Unit) {
    QuandoDestrancado {
        AlertDialog(
            onDismissRequest = aoFechar,
            title = { Text("Assinatura") },
            text = { Text(FrasesDoConvite.AVISO_ASSINATURA) },
            confirmButton = {
                TextButton(onClick = aoFechar) { Text("OK", color = coresTema.marcaTexto) }
            },
        )
    }
}

/**
 * Copia o código marcado como sensível: no Android 13+ a prévia da área de
 * transferência não o mostra. `false` se o sistema recusou.
 */
private fun copiarCodigo(contexto: Context, codigo: String): Boolean = runCatching {
    val clip = ClipData.newPlainText("Código do convite", codigo)
    clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_SENSIVEL, true) }
    contexto.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}.isSuccess

/** "Compartilhar": a folha do sistema com o texto do convite. */
private fun compartilharConvite(contexto: Context, texto: String) {
    val envio = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, texto)
    }
    runCatching { contexto.startActivity(Intent.createChooser(envio, null)) }
}

/** `ClipDescription.EXTRA_IS_SENSITIVE` (API 33), escrito à mão para valer em qualquer versão. */
private const val EXTRA_SENSIVEL = "android.content.extra.IS_SENSITIVE"
