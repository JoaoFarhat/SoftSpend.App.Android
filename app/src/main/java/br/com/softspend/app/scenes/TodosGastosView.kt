package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.componentes.IconeCategoria
import br.com.softspend.app.componentes.IconeEstadoEnvio
import br.com.softspend.app.componentes.ValorMonetario
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.FiltroGastos
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.SecaoGastosDia
import br.com.softspend.app.models.rotuloAcessivelLinhaCompacta
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.EstadoTodosGastos
import br.com.softspend.app.viewmodels.TodosGastosViewModel

/**
 * `TodosGastosView.swift` do iOS (docs/telas-android.md §7.7): os gastos da
 * viagem por dia, com busca e filtros. [raiz] = a raiz da aba Gastos (título
 * grande, sem "Voltar"); aberta de outra tela, título pequeno na barra com o
 * subtítulo da viagem e as [acoes] (o menu do Detalhe da viagem). No Detalhe,
 * [leituraFalhouExterna] é a falha da leitura do próprio Detalhe — a lista
 * mostra o mesmo aviso e [aoTentarDeNovo] recomeça as duas leituras.
 */
@Composable
fun TodosGastosView(
    vm: TodosGastosViewModel,
    raiz: Boolean,
    irPara: (String) -> Unit = {},
    aoVoltar: () -> Unit = {},
    leituraFalhouExterna: Boolean = false,
    aoTentarDeNovo: () -> Unit = { vm.tentarLerDeNovo() },
    acoes: @Composable RowScope.() -> Unit = {},
    /** Bloco antes da busca (o "Quem está na viagem" do Detalhe da viagem compartilhada). */
    cabecalho: (@Composable () -> Unit)? = null,
) {
    val estado by vm.estado.collectAsState()
    val foco = LocalFocusManager.current
    val leituraFalhou = estado.leituraFalhou || leituraFalhouExterna

    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        if (!raiz) {
            BarraDeNavegacao(titulo = "Gastos", subtitulo = estado.subtitulo, aoVoltar = aoVoltar, acoes = acoes)
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            if (raiz) {
                item(key = "titulo") {
                    Column(Modifier.padding(horizontal = Espaco.g + 2.dp).padding(top = Espaco.m)) {
                        Text(
                            "Gastos",
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            color = coresTema.texto,
                            modifier = Modifier.semantics { heading() },
                        )
                        estado.subtitulo?.let { Text(it, fontSize = 15.sp, color = coresTema.textoFraco) }
                    }
                }
            }
            if (leituraFalhou) {
                item(key = "falha") {
                    Box(Modifier.fillMaxWidth().heightIn(min = 320.dp), contentAlignment = Alignment.Center) {
                        FalhaDeLeitura(aoTentarDeNovo = aoTentarDeNovo)
                    }
                }
            } else {
                if (cabecalho != null) {
                    item(key = "cabecalho") { cabecalho() }
                }
                item(key = "busca") {
                    CampoBusca(
                        texto = estado.busca,
                        aoMudar = { vm.mudarBusca(it) },
                        aoLimpar = { vm.limparBusca() },
                        aoBuscar = { foco.clearFocus() },
                    )
                }
                item(key = "filtros") {
                    Filtros(
                        estado = estado,
                        aoTodos = { vm.mostrarTodos() },
                        aoSemFoto = { vm.alternarSemFoto() },
                        aoCategoria = { vm.escolherCategoria(it) },
                    )
                }
                if (estado.secoes.isEmpty()) {
                    if (!estado.carregando) {
                        item(key = "vazio") { Vazio(estado.textoVazio) }
                    }
                } else {
                    items(estado.secoes, key = { it.data.toEpochDay() }) { secao ->
                        Cabecalho(secao)
                        ListaDoDia(secao, aoAbrir = { irPara("gasto/${it.id}") })
                    }
                }
            }
            item(key = "fim") { Spacer(Modifier.height(Espaco.g)) }
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/** "Buscar gasto ou local": lupa (decorativa), campo e o "x" "Limpar busca" quando há texto. */
@Composable
private fun CampoBusca(texto: String, aoMudar: (String) -> Unit, aoLimpar: () -> Unit, aoBuscar: () -> Unit) {
    val forma = RoundedCornerShape(Raio.campo)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.p)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(forma)
            .background(coresTema.superficie)
            .border(1.dp, coresTema.borda, forma)
            .padding(start = Espaco.m),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = coresTema.textoFraco, modifier = Modifier.size(20.dp))
        BasicTextField(
            value = texto,
            onValueChange = aoMudar,
            singleLine = true,
            textStyle = TextStyle(fontSize = 17.sp, color = coresTema.texto),
            cursorBrush = SolidColor(coresTema.marcaTexto),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { aoBuscar() }),
            decorationBox = { campo ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (texto.isEmpty()) Text("Buscar gasto ou local", fontSize = 17.sp, color = coresTema.textoFraco)
                    campo()
                }
            },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .padding(horizontal = Espaco.p)
                .semantics { contentDescription = "Buscar gasto ou local" },
        )
        if (texto.isNotEmpty()) {
            IconButton(onClick = aoLimpar, modifier = Modifier.size(48.dp).semantics { contentDescription = "Limpar busca" }) {
                Icon(Icons.Filled.Cancel, contentDescription = null, tint = coresTema.textoFraco)
            }
        }
    }
}

/** "Todos", "Sem foto (N)" e o menu "Categoria", em linha rolável. */
@Composable
private fun Filtros(
    estado: EstadoTodosGastos,
    aoTodos: () -> Unit,
    aoSemFoto: () -> Unit,
    aoCategoria: (Categoria) -> Unit,
) {
    var menuAberto by remember { mutableStateOf(false) }
    val escolhida = estado.categoriaEscolhida
    Row(
        horizontalArrangement = Arrangement.spacedBy(Espaco.p),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.m),
    ) {
        Chip("Todos", selecionado = estado.filtro == FiltroGastos.Todos, alerta = false, onClick = aoTodos)
        Chip(
            "Sem foto (${estado.semFoto})",
            selecionado = estado.filtro == FiltroGastos.SemComprovante,
            alerta = true,
            onClick = aoSemFoto,
        )
        Box {
            Chip(
                texto = escolhida?.nomeLocalizado ?: "Categoria",
                selecionado = escolhida != null,
                alerta = false,
                onClick = { menuAberto = true },
                rotulo = escolhida?.let { "Categoria, ${it.nomeLocalizado}" } ?: "Filtrar por categoria",
                seta = true,
            )
            QuandoDestrancado {
                DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                    DropdownMenuItem(
                        text = { Text("Todas as categorias") },
                        onClick = { menuAberto = false; aoTodos() },
                    )
                    for (categoria in Categoria.entries) {
                        val marcada = categoria == escolhida
                        DropdownMenuItem(
                            text = { Text(categoria.nomeLocalizado) },
                            trailingIcon = if (marcada) {
                                { Icon(Icons.Filled.Check, contentDescription = null) }
                            } else {
                                null
                            },
                            onClick = { menuAberto = false; aoCategoria(categoria) },
                            modifier = Modifier.semantics { selected = marcada },
                        )
                    }
                }
            }
        }
    }
}

/** Chip de filtro: escolhido em texto `fundo` sobre `texto` (invertido); "Sem foto" em cor de pendência. */
@Composable
private fun Chip(
    texto: String,
    selecionado: Boolean,
    alerta: Boolean,
    onClick: () -> Unit,
    rotulo: String? = null,
    seta: Boolean = false,
) {
    val corTexto = when {
        selecionado -> coresTema.fundo
        alerta -> coresTema.alertaTexto
        else -> coresTema.texto
    }
    val corFundo = when {
        selecionado -> coresTema.texto
        alerta -> coresTema.alertaFundo
        else -> coresTema.superficie2
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(corFundo)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                this.selected = selecionado
                if (rotulo != null) contentDescription = rotulo
            }
            .padding(horizontal = Espaco.m + 2.dp, vertical = 7.dp),
    ) {
        Text(texto, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = corTexto, maxLines = 1)
        if (seta) {
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = corTexto, modifier = Modifier.size(18.dp))
        }
    }
}

/** "Terça, 23" à esquerda; "80,00 de 450" (+ "+38" em `estouro`) à direita. Um nó, cabeçalho. */
@Composable
private fun Cabecalho(secao: SecaoGastosDia) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.g + 10.dp)
            .padding(top = 28.dp, bottom = Espaco.m)
            .clearAndSetSemantics {
                contentDescription = secao.rotuloAcessivel
                heading()
            },
    ) {
        Text(
            secao.titulo,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.weight(1f).width(Espaco.p))
        val cor = if (secao.estourou) coresTema.estouro else coresTema.textoFraco
        Text(secao.textoGasto, fontSize = 15.sp, color = cor, maxLines = 1)
        secao.textoPassou?.let {
            Text(it, fontSize = 15.sp, color = cor, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun ListaDoDia(secao: SecaoGastosDia, aoAbrir: (Gasto) -> Unit) {
    val forma = RoundedCornerShape(Raio.lista)
    // O `IconeCategoria` já cresce com a fonte (o `@ScaledMetric` de 36 do iOS).
    val tamanhoIcone = 36
    val escala = LocalDensity.current.fontScale
    Column(
        modifier = Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .fillMaxWidth()
            .clip(forma)
            .background(coresTema.superficie),
    ) {
        secao.gastos.forEachIndexed { i, gasto ->
            if (i > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = (tamanhoIcone * escala).dp + Espaco.g + Espaco.m)
                        .height(0.5.dp)
                        .background(coresTema.borda),
                )
            }
            LinhaGastoCompacta(gasto, tamanhoIcone, aoAbrir = { aoAbrir(gasto) })
        }
    }
}

/**
 * A linha de "Todos os gastos" (`LinhaGastoCompacta`, privada do iOS):
 * ícone, título (1 linha), ponto de alerta se falta a foto, estado de envio e
 * o valor sem "R$". Um nó só, com a frase inteira.
 */
@Composable
private fun LinhaGastoCompacta(gasto: Gasto, tamanhoIcone: Int, aoAbrir: () -> Unit) {
    val faltaFoto = !gasto.comprovanteAnexado
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = aoAbrir)
            .semantics(mergeDescendants = true) { contentDescription = rotuloAcessivelLinhaCompacta(gasto) }
            .padding(horizontal = Espaco.g, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Espaco.m),
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        ) {
            IconeCategoria(gasto.categoria, tamanho = tamanhoIcone)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    gasto.titulo,
                    fontSize = 17.sp,
                    color = coresTema.texto,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (faltaFoto) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(coresTema.alertaTexto))
                }
                IconeEstadoEnvio(gasto.estadoEnvio, Modifier.size(16.dp))
            }
            ValorMonetario(gasto.valor, simbolo = false, cor = coresTema.texto)
        }
    }
}

@Composable
private fun Vazio(texto: String) {
    Text(
        text = texto,
        fontSize = 17.sp,
        color = coresTema.textoFraco,
        modifier = Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = 28.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(Espaco.g),
    )
}
