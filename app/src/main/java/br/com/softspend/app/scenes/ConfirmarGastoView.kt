package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoFormulario
import br.com.softspend.app.componentes.cor
import br.com.softspend.app.componentes.icone
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.FaixaDiaria
import br.com.softspend.app.models.diaComSemana
import br.com.softspend.app.models.diaPorExtenso
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.viewmodels.EstadoLancarGasto
import br.com.softspend.app.viewmodels.LancarGastoViewModel

/** Status do cabeçalho (§7.5): na fase 4 só "Novo gasto" / "Editar gasto". */
internal fun textoStatusLancar(editando: Boolean): String = if (editando) "Editar gasto" else "Novo gasto"

/** Rótulo do TalkBack do campo "Data": "Data, 23 de julho" (sem dia: "Data, não escolhida"). */
internal fun rotuloCampoData(estado: EstadoLancarGasto): String =
    "Data, ${estado.diaEscolhido?.let { diaPorExtenso(it.data) } ?: "não escolhida"}"

/**
 * `LancarGastoView` do iOS na fase 4: só o caminho **sem foto**, que abre
 * direto na etapa "confirmar" (`comFoto: false`). A fase 5 põe aqui a câmera e
 * o consentimento antes do [ConfirmarGastoView].
 */
@Composable
fun LancarGastoView(vm: LancarGastoViewModel, aoVoltar: () -> Unit) {
    ConfirmarGastoView(vm = vm, rotuloVoltar = "Cancelar", aoVoltar = aoVoltar)
}

/**
 * `ConfirmarGastoView.swift` do iOS (docs/telas-android.md §7.5): lançar e
 * editar gasto. Tela cheia sem a barra de abas; "Cancelar" (e o Voltar do
 * sistema) fecha sem perguntar. O estado inteiro é do [LancarGastoViewModel].
 */
@Composable
fun ConfirmarGastoView(vm: LancarGastoViewModel, rotuloVoltar: String, aoVoltar: () -> Unit) {
    val estado by vm.estado.collectAsState()
    val foco = LocalFocusManager.current
    val rascunho = estado.rascunho

    // Salvou: o estado já foi zerado no ViewModel; a tela só fecha.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(coresTema.fundo)
            .imePadding(),
    ) {
        BarraVoltar(rotuloVoltar) {
            foco.clearFocus()
            aoVoltar()
        }

        when {
            estado.carregando -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = coresTema.marca)
            }
            estado.gastoNaoEncontrado -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Gasto não encontrado", fontSize = 17.sp, color = coresTema.textoFraco)
            }
            else -> Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.m),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Espaco.g + 2.dp)
                    .padding(bottom = Espaco.g)
                    .larguraLegivel(),
            ) {
                Cabecalho(estado, aoMudarValor = { vm.mudarValor(it) })

                rascunho.erroValor?.let { TextoAlerta(it) }
                rascunho.aviso?.let { TextoAlerta(it) }

                CampoFormulario(rotulo = "Descrição") {
                    BasicTextField(
                        value = rascunho.titulo,
                        onValueChange = { vm.mudarTitulo(it) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 17.sp, color = coresTema.texto),
                        cursorBrush = SolidColor(coresTema.marcaTexto),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done,
                        ),
                        decorationBox = { campo ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (rascunho.titulo.isEmpty()) {
                                    Text("Ex.: almoço, táxi", fontSize = 17.sp, color = coresTema.textoFraco)
                                }
                                campo()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Descrição" },
                    )
                }

                CampoData(estado, aoEscolher = { vm.escolherDia(it) })

                Categorias(escolhida = rascunho.categoria, aoEscolher = { vm.escolherCategoria(it) })

                estado.faixa?.let { FaixaSobra(it) }
            }
        }

        // Rodapé fixo, acima do teclado (`imePadding` da coluna).
        if (!estado.carregando && !estado.gastoNaoEncontrado) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(coresTema.fundo)
                    .padding(horizontal = Espaco.g + 2.dp, vertical = Espaco.p),
                contentAlignment = Alignment.Center,
            ) {
                BotaoPrincipalCarregando(
                    titulo = if (estado.editando) "Salvar alterações" else "Salvar gasto",
                    carregando = rascunho.salvando,
                    onClick = {
                        foco.clearFocus()
                        vm.salvar()
                    },
                    enabled = rascunho.podeSalvar,
                    modifier = Modifier.larguraLegivel(),
                )
            }
        }
    }
}

/** "Cancelar" com a seta, à esquerda (na fase 5, com foto, "Refazer foto"). */
@Composable
private fun BarraVoltar(rotulo: String, aoVoltar: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = Espaco.p),
    ) {
        TextButton(onClick = aoVoltar, modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = coresTema.marcaTexto)
            Text(rotulo, fontSize = 17.sp, color = coresTema.marcaTexto)
        }
    }
}

/** Miniatura (a caixa vazia da câmera na fase 4), o status e o valor grande com "R$". */
@Composable
private fun Cabecalho(estado: EstadoLancarGasto, aoMudarValor: (String) -> Unit) {
    val escala = LocalDensity.current.fontScale
    val largura = (52 * escala).dp
    val tamanhoValor = (38 * escala).sp
    val forma = RoundedCornerShape(Raio.selo)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier.fillMaxWidth().padding(top = Espaco.p),
    ) {
        // Fase 4: sem comprovante, a miniatura é decorativa (a fase 5 liga o toque).
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(largura)
                .heightIn(min = largura * 1.3f)
                .clip(forma)
                .background(coresTema.superficie)
                .border(0.5.dp, coresTema.borda, forma)
                .clearAndSetSemantics { },
        ) {
            Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = coresTema.textoFraco)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(textoStatusLancar(estado.editando), fontSize = 15.sp, color = coresTema.textoFraco)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val estilo = TextStyle(fontSize = tamanhoValor, fontWeight = FontWeight.Bold, color = coresTema.texto)
                Text("R$", style = estilo, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
                BasicTextField(
                    value = estado.rascunho.valorTexto,
                    onValueChange = aoMudarValor,
                    singleLine = true,
                    textStyle = estilo,
                    cursorBrush = SolidColor(coresTema.marcaTexto),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                    decorationBox = { campo ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (estado.rascunho.valorTexto.isEmpty()) {
                                Text("0,00", style = estilo.copy(color = coresTema.textoFraco), maxLines = 1)
                            }
                            campo()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Valor em reais" },
                )
            }
        }
    }
}

/** Aviso em `alertaTexto` acima da Descrição (teto do valor e falha ao salvar), anunciado pelo TalkBack. */
@Composable
private fun TextoAlerta(texto: String) {
    Text(
        text = texto,
        fontSize = 13.sp,
        color = coresTema.alertaTexto,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** "Data": menu com os dias da viagem ("Quarta, 23/07"); o escolhido tem check. */
@Composable
private fun CampoData(estado: EstadoLancarGasto, aoEscolher: (java.util.UUID) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    val forma = RoundedCornerShape(Raio.lista)
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(forma)
                .background(coresTema.superficie)
                .clickable(role = Role.Button, onClickLabel = "escolher o dia") { aberto = true }
                .semantics(mergeDescendants = true) { contentDescription = rotuloCampoData(estado) }
                .padding(horizontal = Espaco.g, vertical = Espaco.m),
        ) {
            // Quem fala é a linha inteira ("Data, 23 de julho"); os textos visíveis ficam fora.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                Text("Data", fontSize = 17.sp, color = coresTema.textoFraco)
                Spacer(Modifier.weight(1f).width(Espaco.p))
                Text(
                    estado.diaEscolhido?.let { diaComSemana(it.data) } ?: "Escolher",
                    fontSize = 17.sp,
                    color = coresTema.texto,
                )
                Icon(
                    Icons.Filled.UnfoldMore,
                    contentDescription = null,
                    tint = coresTema.textoFraco,
                    modifier = Modifier.padding(start = Espaco.p).size(18.dp),
                )
            }
        }
        DropdownMenu(expanded = aberto, onDismissRequest = { aberto = false }) {
            for (dia in estado.dias) {
                val escolhido = dia.id == estado.rascunho.diaId
                DropdownMenuItem(
                    text = { Text(diaComSemana(dia.data)) },
                    trailingIcon = if (escolhido) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        aberto = false
                        aoEscolher(dia.id)
                    },
                    modifier = Modifier.semantics { selected = escolhido },
                )
            }
        }
    }
}

/** "Categoria" (cabeçalho) e os chips, um por categoria, quebrando linha (`FluxoQuebrado` do iOS). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Categorias(escolhida: Categoria, aoEscolher: (Categoria) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Espaco.p)) {
        Text(
            "Categoria",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.texto,
            modifier = Modifier.padding(top = Espaco.p).semantics { heading() },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Espaco.p),
            verticalArrangement = Arrangement.spacedBy(Espaco.p),
        ) {
            for (categoria in Categoria.entries) {
                val selecionada = categoria == escolhida
                val forma = RoundedCornerShape(Raio.campo)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(forma)
                        .background(if (selecionada) categoria.cor else coresTema.superficie2)
                        .clickable(role = Role.Button) { aoEscolher(categoria) }
                        .semantics(mergeDescendants = true) { selected = selecionada }
                        .padding(horizontal = Espaco.m + 2.dp, vertical = Espaco.p + 2.dp),
                ) {
                    val corTexto = if (selecionada) coresTema.sobreCor else coresTema.texto
                    Icon(categoria.icone, contentDescription = null, tint = corTexto, modifier = Modifier.size(18.dp))
                    Text(categoria.nomeLocalizado, fontSize = 17.sp, color = corTexto)
                }
            }
        }
    }
}

/** "Hoje ainda sobra **R$ 40,00** depois deste" / "Passa **R$ 10,00** da diária". */
@Composable
private fun FaixaSobra(faixa: FaixaDiaria) {
    val passou = faixa is FaixaDiaria.Passa
    val texto = buildAnnotatedString {
        when (faixa) {
            is FaixaDiaria.Passa -> {
                append("Passa ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(formatarBRL(faixa.valor)) }
                append(" da diária")
            }
            is FaixaDiaria.Sobra -> {
                append("Hoje ainda sobra ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(formatarBRL(faixa.valor)) }
                append(" depois deste")
            }
        }
    }
    Text(
        text = texto,
        fontSize = 17.sp,
        color = if (passou) coresTema.alertaTexto else coresTema.ok,
        modifier = Modifier
            .padding(top = Espaco.p)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(if (passou) coresTema.alertaFundo else coresTema.okFundo)
            .padding(horizontal = Espaco.g, vertical = Espaco.m + 2.dp),
    )
}
