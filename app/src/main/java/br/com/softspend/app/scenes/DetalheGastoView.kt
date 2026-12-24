package br.com.softspend.app.scenes

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.componentes.ValorMonetario
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.EstadoEnvio
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.horaCurta
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import br.com.softspend.app.viewmodels.EstadoNotaDetalhe
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Mensagem do diálogo "Apagar este gasto?": "{título}, {BRL}. O gasto sai da viagem." */
internal fun mensagemApagarGasto(item: GastoComViagem): String =
    "${item.gasto.titulo}, ${formatarBRL(item.gasto.valor)}. O gasto sai da viagem."

/** Valor da linha "Data": "23/07, 13:42" (a data do dia + a hora do `criadoEm` no [fuso]). */
internal fun textoDataDoGasto(item: GastoComViagem, fuso: ZoneId): String =
    "${dataCurta(item.dia.data)}, ${horaCurta(item.gasto.criadoEm, fuso)}"

/** "Pago: Do próprio bolso" embaixo do valor; `null` (nenhuma linha) sem marca. */
internal fun textoPagoPor(quemPagou: QuemPagou?): String? = quemPagou?.let { "Pago: ${it.rotulo}" }

/** A linha "Comprovante" com nota boa também é o jeito de "Trocar/Remover" (§7.5). */
private const val ROTULO_OPCOES = "Trocar ou remover comprovante"

/**
 * `DetalheGastoView.swift` do iOS (docs/telas-android.md §7.6 e
 * docs/comprovante-android.md §8.4): o bloco da foto no topo, a lista com a
 * linha "Comprovante" e "Apagar gasto". "Editar" abre `lancar/{cicloId}/{gastoId}`.
 */
@Composable
fun DetalheGastoView(
    vm: DetalheGastoViewModel,
    aoVoltar: () -> Unit,
    irPara: (String) -> Unit = {},
) {
    val estado by vm.estado.collectAsState()
    var adicionando by remember { mutableStateOf(false) }
    var opcoes by remember { mutableStateOf(false) }
    var ampliada by remember { mutableStateOf(false) }
    val seletores = rememberSeletoresDeComprovante { vm.receberComprovante(it) }

    // Apagou: o estado já foi limpo no ViewModel; a tela só volta.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }

    // "Lançar de novo" navega uma vez: a rota é consumida antes de ir.
    LaunchedEffect(estado.rotaLancarDeNovo) {
        val rota = estado.rotaLancarDeNovo ?: return@LaunchedEffect
        vm.lancarDeNovoNavegado()
        irPara(rota)
    }

    val item = estado.gasto
    Box(Modifier.fillMaxSize().background(coresTema.fundo)) {
        Column(Modifier.fillMaxSize()) {
            BarraDeNavegacao(titulo = "", aoVoltar = aoVoltar) {
                if (item != null) {
                    TextButton(
                        onClick = { irPara("lancar/${item.viagem.id}/${item.gasto.id}") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Editar", fontSize = 17.sp, color = coresTema.marcaTexto)
                    }
                }
            }
            when {
                estado.leituraFalhou -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    FalhaDeLeitura(aoTentarDeNovo = { vm.tentarLerDeNovo() })
                }
                estado.carregando -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = coresTema.marca)
                }
                item == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Gasto não encontrado", fontSize = 17.sp, color = coresTema.textoFraco)
                }
                else -> Conteudo(
                    item = item,
                    lancadoPor = estado.lancadoPor,
                    nota = estado.nota,
                    apagando = estado.apagando,
                    aoAmpliar = { ampliada = true },
                    aoAdicionar = { adicionando = true },
                    aoOpcoes = { opcoes = true },
                    aoDescartar = { vm.pedirDescarte() },
                    aoLancarDeNovo = { vm.lancarDeNovo() },
                    aoApagar = { vm.pedirApagar() },
                    aoTentarDeNovo = { vm.tentarEnviarDeNovo() },
                )
            }
        }

        // A foto em tela cheia por cima de tudo (o fullScreenCover do iOS).
        val imagemAmpliada = when (val n = estado.nota) {
            is EstadoNotaDetalhe.FotoLocal -> n.imagem
            is EstadoNotaDetalhe.FotoServidor -> n.imagem
            else -> null
        }
        LaunchedEffect(imagemAmpliada) { if (imagemAmpliada == null) ampliada = false }
        if (ampliada && imagemAmpliada != null) {
            FotoAmpliadaView(imagem = imagemAmpliada, aoFechar = { ampliada = false })
        }
    }

    if (estado.confirmandoApagar && item != null) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarApagar() },
                title = { Text("Apagar este gasto?") },
                text = { Text(mensagemApagarGasto(item)) },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarApagar() }) {
                        Text("Apagar gasto", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarApagar() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    if (estado.confirmandoDescarte) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarDescarte() },
                title = { Text("Descartar a nota?") },
                text = { Text("A nota guardada não abre neste aparelho e sai do gasto. Não tem desfazer.") },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarDescarte() }) {
                        Text("Descartar nota", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarDescarte() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    if (adicionando) {
        DialogoAdicionarComprovante(seletores = seletores, aoFechar = { adicionando = false })
    }
    if (opcoes) {
        DialogoOpcoesComprovante(
            aoTrocar = { adicionando = true },
            aoRemover = { vm.removerComprovante() },
            aoFechar = { opcoes = false },
        )
    }

    // Falha ao apagar, anexar, remover ou descartar: "Não deu certo" (o alerta próprio da tela no iOS).
    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

@Composable
private fun Conteudo(
    item: GastoComViagem,
    lancadoPor: String?,
    nota: EstadoNotaDetalhe,
    apagando: Boolean,
    aoAmpliar: () -> Unit,
    aoAdicionar: () -> Unit,
    aoOpcoes: () -> Unit,
    aoDescartar: () -> Unit,
    aoLancarDeNovo: () -> Unit,
    aoApagar: () -> Unit,
    aoTentarDeNovo: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Espaco.g)
            .larguraLegivel(),
    ) {
        // O bloco da foto vem antes do nome (§8.4).
        BlocoNota(nota, aoAmpliar = aoAmpliar, aoAdicionar = aoAdicionar, aoDescartar = aoDescartar)

        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = Espaco.g + 2.dp).padding(top = Espaco.p),
        ) {
            Text(
                item.gasto.titulo,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.semantics { heading() },
            )
            ValorMonetario(item.gasto.valor, destaque = true, cor = coresTema.texto)
            // Gasto em outra moeda: o valor original e a cotação guardada, menor ("€ 12,50 a 6,21").
            item.gasto.textoConversao?.let { conversao ->
                Text(conversao, fontSize = 15.sp, color = coresTema.textoFraco)
            }
            // Viagem compartilhada: quem lançou ("Lançado por Ana" / "Lançado por você"); gasto antigo, nada.
            lancadoPor?.let { texto ->
                Text(texto, fontSize = 15.sp, color = coresTema.textoFraco)
            }
            // Quem pagou ("Pago: Do próprio bolso"); sem marca, nada.
            textoPagoPor(item.gasto.quemPagou)?.let { texto ->
                Text(texto, fontSize = 15.sp, color = coresTema.textoFraco)
            }
        }

        val forma = RoundedCornerShape(Raio.lista)
        Column(
            modifier = Modifier
                .padding(top = Espaco.g)
                .padding(horizontal = Espaco.g + 2.dp)
                .clip(forma)
                .background(coresTema.superficie),
        ) {
            Linha("Data") { Text(textoDataDoGasto(item, fusoDoCelular()), fontSize = 17.sp, color = coresTema.texto) }
            Divisoria()
            Linha("Categoria") { Text(item.gasto.categoria.nomeLocalizado, fontSize = 17.sp, color = coresTema.texto) }
            Divisoria()
            // Com nota boa a linha abre o "Trocar/Remover" (§7.5); "não abre" e
            // "indisponível" ficam só de leitura (a saída da ilegível é o "Descartar nota" do bloco).
            Linha(
                "Comprovante",
                aoTocar = if (
                    item.gasto.comprovanteAnexado &&
                    nota !is EstadoNotaDetalhe.Ilegivel &&
                    nota !is EstadoNotaDetalhe.Indisponivel
                ) {
                    aoOpcoes
                } else {
                    null
                },
            ) {
                when {
                    nota is EstadoNotaDetalhe.Ilegivel ->
                        Text("não abre", fontSize = 17.sp, color = coresTema.estouro)
                    item.gasto.comprovanteAnexado -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = coresTema.ok, modifier = Modifier.size(18.dp))
                        Text("anexado", fontSize = 17.sp, color = coresTema.ok, modifier = Modifier.padding(start = 4.dp))
                    }
                    else -> TextButton(onClick = aoAdicionar, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Adicionar comprovante", fontSize = 17.sp, color = coresTema.marcaTexto)
                    }
                }
            }
            Divisoria()
            Linha("Envio") { Envio(item.gasto.estadoEnvio) }
            // Gasto que parou de enviar (P4): as duas saídas embaixo da linha, uma
            // em cima da outra (com letra 2x cada uma quebra a própria linha).
            if (item.gasto.estadoEnvio == EstadoEnvio.ParouDeEnviar) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(Espaco.p),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Espaco.g)
                        .padding(bottom = Espaco.m),
                ) {
                    BotaoSecundario(titulo = "Tentar de novo", onClick = aoTentarDeNovo)
                    TextButton(
                        onClick = aoApagar,
                        enabled = !apagando,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Apagar", fontSize = 17.sp, color = coresTema.estouro, textAlign = TextAlign.Center)
                    }
                }
            }
        }

        Spacer(Modifier.height(Espaco.g))
        TextButton(
            onClick = aoLancarDeNovo,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Lançar de novo", fontSize = 17.sp, color = coresTema.marcaTexto)
        }
        TextButton(
            onClick = aoApagar,
            enabled = !apagando,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Apagar gasto", fontSize = 17.sp, color = coresTema.estouro)
        }
    }
}

// MARK: Bloco do topo (§8.4)

@Composable
private fun BlocoNota(
    nota: EstadoNotaDetalhe,
    aoAmpliar: () -> Unit,
    aoAdicionar: () -> Unit,
    aoDescartar: () -> Unit,
) {
    // O `@ScaledMetric` do iOS: a altura acompanha a fonte.
    val altura = (230 * LocalDensity.current.fontScale).dp
    val forma = RoundedCornerShape(Raio.lista)
    val margem = Modifier.padding(horizontal = Espaco.g + 2.dp).padding(top = Espaco.p)
    when (nota) {
        is EstadoNotaDetalhe.Ilegivel -> CaixaAviso(margem, forma) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = coresTema.alertaTexto)
            Text("A nota não abre neste aparelho", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
            TextButton(onClick = aoDescartar, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Descartar nota", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.estouro)
            }
        }
        is EstadoNotaDetalhe.Indisponivel -> CaixaAviso(margem, forma) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = coresTema.alertaTexto)
            Text(
                "A nota não está disponível agora. Tente de novo em instantes.",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = coresTema.texto,
                textAlign = TextAlign.Center,
            )
        }
        is EstadoNotaDetalhe.SemComprovante -> CaixaAdicionar(margem, forma, aoAdicionar)
        is EstadoNotaDetalhe.Pdf -> Box(
            contentAlignment = Alignment.Center,
            modifier = margem
                .fillMaxWidth()
                .height(altura)
                .clip(forma)
                .background(coresTema.superficie)
                .semantics(mergeDescendants = true) { contentDescription = "Comprovante em PDF" },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Description, contentDescription = null, tint = coresTema.textoFraco)
                Text("PDF anexado", fontSize = 17.sp, color = coresTema.textoFraco)
            }
        }
        else -> CaixaFoto(margem, forma, altura, nota, aoAmpliar)
    }
}

/** A caixa dos avisos de nota (`notaIlegivelView` do iOS): ícone, mensagem e a saída, quando há. */
@Composable
private fun CaixaAviso(margem: Modifier, forma: RoundedCornerShape, conteudo: @Composable () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = margem
            .fillMaxWidth()
            .clip(forma)
            .background(coresTema.superficie)
            .padding(vertical = Espaco.g),
    ) {
        conteudo()
    }
}

/** "Sem comprovante": a caixa tracejada de 140 dp com a câmera e "Adicionar comprovante". */
@Composable
private fun CaixaAdicionar(margem: Modifier, forma: RoundedCornerShape, aoTocar: () -> Unit) {
    val borda = coresTema.borda
    val tracejado = Stroke(
        width = with(LocalDensity.current) { 1.5.dp.toPx() },
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f)),
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = margem
            .fillMaxWidth()
            .height(140.dp)
            .clip(forma)
            .background(coresTema.superficie)
            .drawTracejado(borda, tracejado, forma)
            .clickable(role = Role.Button, onClick = aoTocar)
            .semantics(mergeDescendants = true) {},
    ) {
        Spacer(Modifier.weight(1f))
        Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = coresTema.marcaTexto)
        Text("Adicionar comprovante", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marcaTexto)
        Spacer(Modifier.weight(1f))
    }
}

/** Contorno tracejado da caixa "Adicionar comprovante" (o `strokeBorder(dash: [4, 3])` do iOS). */
private fun Modifier.drawTracejado(cor: Color, estilo: Stroke, forma: RoundedCornerShape) =
    drawBehind {
        val meia = estilo.width / 2
        val raio = androidx.compose.ui.geometry.CornerRadius(
            (forma.topStart.toPx(size, this) - meia).coerceAtLeast(0f),
        )
        drawRoundRect(
            color = cor,
            topLeft = Offset(meia, meia),
            size = androidx.compose.ui.geometry.Size(size.width - estilo.width, size.height - estilo.width),
            cornerRadius = raio,
            style = estilo,
        )
    }

/**
 * A foto de 230 dp alinhada pelo topo (onde ficam loja, data e total), a foto
 * do servidor em cada fase ou o ícone de "doc com imagem". Só com imagem a
 * caixa é botão, mostra o selo "Ampliar" e abre a `FotoAmpliadaView`.
 */
@Composable
private fun CaixaFoto(
    margem: Modifier,
    forma: RoundedCornerShape,
    altura: Dp,
    nota: EstadoNotaDetalhe,
    aoAmpliar: () -> Unit,
) {
    val imagem = when (nota) {
        is EstadoNotaDetalhe.FotoLocal -> nota.imagem
        is EstadoNotaDetalhe.FotoServidor -> nota.imagem
        else -> null
    }
    val carregando = nota is EstadoNotaDetalhe.Carregando ||
        (nota is EstadoNotaDetalhe.FotoServidor && !nota.falhou)
    val descricao = when {
        imagem != null -> "Foto do comprovante. Ampliar"
        carregando -> "Carregando comprovante"
        else -> "Comprovante sem imagem"
    }
    Box(
        modifier = margem
            .fillMaxWidth()
            .height(altura)
            .clip(forma)
            .background(coresTema.superficie)
            .then(
                if (imagem != null) {
                    Modifier.clickable(role = Role.Button, onClick = aoAmpliar)
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = descricao },
    ) {
        when {
            imagem != null -> Image(
                bitmap = remember(imagem) { imagem.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
            carregando -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = coresTema.marca)
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Outlined.Article, contentDescription = null, tint = coresTema.textoFraco)
            }
        }
        if (imagem != null) {
            Text(
                "Ampliar",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Espaco.m)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(Raio.selo))
                    .padding(horizontal = Espaco.p, vertical = 4.dp),
            )
        }
    }
}

/**
 * `FotoAmpliadaView` do iOS: o comprovante em tela cheia, com zoom por pinça
 * (1× a 6×), arrasto quando ampliada e toque duplo (2,5× / volta a 1×).
 */
@Composable
private fun FotoAmpliadaView(imagem: Bitmap, aoFechar: () -> Unit) {
    var escala by remember { mutableFloatStateOf(1f) }
    var deslocamento by remember { mutableStateOf(Offset.Zero) }
    var animacao by remember { mutableStateOf<Job?>(null) }
    val escopo = rememberCoroutineScope()
    BackHandler(onBack = aoFechar)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = escala
                    scaleY = escala
                    translationX = deslocamento.x
                    translationY = deslocamento.y
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            animacao?.cancel()
                            val alvo = if (escala > 1f) 1f else 2.5f
                            animacao = escopo.launch {
                                animate(escala, alvo, animationSpec = tween(durationMillis = 200)) { v, _ -> escala = v }
                                if (alvo == 1f) deslocamento = Offset.Zero
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        animacao?.cancel()
                        escala = (escala * zoom).coerceIn(1f, 6f)
                        deslocamento = if (escala > 1f) deslocamento + pan else Offset.Zero
                    }
                },
        ) {
            Image(
                bitmap = remember(imagem) { imagem.asImageBitmap() },
                contentDescription = "Foto do comprovante",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        TextButton(
            onClick = aoFechar,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(Espaco.g)
                .size(44.dp)
                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                .semantics { contentDescription = "Fechar" },
        ) {
            Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White)
        }
    }
}

/** Uma linha "rótulo valor" da lista: um único elemento de acessibilidade. */
@Composable
private fun Linha(rotulo: String, aoTocar: (() -> Unit)? = null, valor: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .then(
                if (aoTocar != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = ROTULO_OPCOES, onClick = aoTocar)
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Espaco.g, vertical = Espaco.p),
    ) {
        Text(rotulo, fontSize = 17.sp, color = coresTema.textoFraco)
        Spacer(Modifier.weight(1f).width(Espaco.p))
        valor()
    }
}

@Composable
private fun Divisoria() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = Espaco.g)
            .height(0.5.dp)
            .background(coresTema.borda),
    )
}

/** Estado de envio (§6.2): rótulo com o ícone e, na falha, o texto do erro embaixo. */
@Composable
private fun Envio(estado: EstadoEnvio) {
    val cor: Color = when (estado) {
        EstadoEnvio.Enviado -> coresTema.texto
        EstadoEnvio.Aguardando, EstadoEnvio.AguardandoAssinatura -> coresTema.textoFraco
        is EstadoEnvio.Falhou, EstadoEnvio.ApagadoEmOutroAparelho, EstadoEnvio.ParouDeEnviar -> coresTema.estouro
    }
    val icone = when (estado.simbolo) {
        EstadoEnvio.SimboloEnvio.NUVEM_CORTADA -> Icons.Filled.CloudOff
        EstadoEnvio.SimboloEnvio.CADEADO -> Icons.Filled.Lock
        EstadoEnvio.SimboloEnvio.ALERTA -> Icons.Filled.Warning
        null -> null
    }
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = Espaco.p)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icone != null) {
                Icon(icone, contentDescription = null, tint = cor, modifier = Modifier.size(18.dp))
            }
            Text(estado.rotulo, fontSize = 17.sp, color = cor, modifier = Modifier.padding(start = 4.dp))
        }
        estado.detalhe?.let {
            Text(it, fontSize = 12.sp, color = coresTema.textoFraco, textAlign = TextAlign.End)
        }
    }
}
