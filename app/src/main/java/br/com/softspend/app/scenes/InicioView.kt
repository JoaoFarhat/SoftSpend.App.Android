package br.com.softspend.app.scenes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import br.com.softspend.app.componentes.AlertaPendencia
import br.com.softspend.app.componentes.AvatarIniciais
import br.com.softspend.app.componentes.BotaoCircular
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.CartaoPassagem
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.componentes.LinhaGasto
import br.com.softspend.app.componentes.SimboloBilhete
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.diaPorExtenso
import br.com.softspend.app.models.intervaloViagem
import br.com.softspend.app.models.periodoPorExtenso
import br.com.softspend.app.models.textoComprasSemViagem
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.viewmodels.EstadoInicio
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu

/** Texto da linha do dia tocado ("{21 de julho}: gastou R$ 40", §7.1.1). */
private fun textoDiaTocado(dia: DiaResumo): String {
    val data = diaPorExtenso(dia.data)
    return when {
        dia.futuro -> "$data: ainda não chegou"
        dia.estourou -> "$data: gastou ${formatarBRL(dia.gasto)}, passou ${formatarBRLCurto(dia.passou)}"
        else -> "$data: gastou ${formatarBRL(dia.gasto)}"
    }
}

/**
 * `InicioView.swift` do iOS (docs/telas-android.md §7.1): logo + avatar (menu
 * da conta), a passagem, o aviso de "N gastos sem foto", a lista de hoje e o
 * rodapé por estado. Puxar para atualizar roda o `sync(forcar = true)`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InicioView(
    vm: InicioViewModel,
    usuario: UsuarioMenu,
    sincronizando: Boolean,
    aoSair: () -> Unit = {},
    irPara: (String) -> Unit = {},
) {
    val estado by vm.estado.collectAsState()
    val scroll = rememberScrollState()

    // Voltar para o Início relê a fila "sem viagem" (§10.3): ela pode ter
    // recebido compras enquanto o app estava em segundo plano.
    LifecycleResumeEffect(Unit) {
        vm.recarregarFila()
        onPauseOrDispose { }
    }

    PullToRefreshBox(
        isRefreshing = sincronizando,
        onRefresh = { vm.puxarParaAtualizar() },
        modifier = Modifier.fillMaxSize().background(coresTema.fundo),
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(horizontal = Espaco.g),
                ) {
                    TopoInicio(usuario, aoPerfil = { irPara("perfil") }, aoSair = aoSair)

                    val resumo = estado.resumo
                    when {
                        estado.leituraFalhou -> {
                            Box(Modifier.fillMaxWidth().heightIn(min = 320.dp), contentAlignment = Alignment.Center) {
                                FalhaDeLeitura(aoTentarDeNovo = { vm.tentarLerDeNovo() })
                            }
                        }
                        estado.viagem == null && estado.carregando -> {
                            Box(Modifier.fillMaxWidth().heightIn(min = 320.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = coresTema.marca)
                            }
                        }
                        estado.viagem == null || resumo == null -> {
                            AvisoOuFalhaDaFila(
                                quantidade = estado.comprasFila.size,
                                falhou = estado.leituraDaFilaFalhou,
                                aoVer = { vm.abrirFila() },
                                aoTentarDeNovo = { vm.recarregarFila() },
                            )
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth().padding(vertical = Espaco.g),
                            ) {
                                Text(
                                    "Nenhuma viagem agora",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = coresTema.texto,
                                    modifier = Modifier.padding(top = Espaco.g).semantics { heading() },
                                )
                                Text(
                                    "Crie a viagem antes de sair para acompanhar quanto ainda dá para gastar a cada dia.",
                                    fontSize = 15.sp,
                                    color = coresTema.textoFraco,
                                    modifier = Modifier.padding(top = Espaco.m),
                                )
                            }
                        }
                        else -> {
                            val intervalo = intervaloViagem(estado.viagem!!, fusoDoCelular())
                            val periodo = intervalo?.let { periodoPorExtenso(it.first, it.second) } ?: estado.viagem!!.periodo
                            CartaoPassagem(
                                resumo = resumo,
                                destino = estado.viagem!!.titulo,
                                periodo = periodo,
                                aoTocarDia = { vm.tocarDia(it) },
                                modifier = Modifier.padding(top = Espaco.m),
                            )
                            estado.diaTocado?.let { tocado ->
                                Text(
                                    textoDiaTocado(tocado),
                                    fontSize = 13.sp,
                                    color = coresTema.textoFraco,
                                    modifier = Modifier
                                        .padding(top = Espaco.m)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }

                            AvisoOuFalhaDaFila(
                                quantidade = estado.comprasFila.size,
                                falhou = estado.leituraDaFilaFalhou,
                                aoVer = { vm.abrirFila() },
                                aoTentarDeNovo = { vm.recarregarFila() },
                            )

                            when (val e = resumo.estado) {
                                is EstadoViagem.Antes -> {
                                    SecaoTitulo("Antes de viajar")
                                    Text(
                                        "Fotografe todo comprovante na hora, mesmo os pequenos.",
                                        fontSize = 15.sp, color = coresTema.textoFraco,
                                        modifier = Modifier.padding(top = Espaco.m),
                                    )
                                    Text(
                                        "Táxi e aplicativo: peça o recibo por e-mail.",
                                        fontSize = 15.sp, color = coresTema.textoFraco,
                                        modifier = Modifier.padding(top = Espaco.p),
                                    )
                                }
                                is EstadoViagem.Durante -> {
                                    AlertaPendencia(
                                        quantidade = resumo.semComprovante.size,
                                        aoAdicionar = { irPara("todos_gastos?filtro=sem_comprovante") },
                                        modifier = Modifier.padding(top = Espaco.g),
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().padding(top = Espaco.g + Espaco.m),
                                    ) {
                                        SecaoTitulo("Hoje", modifier = Modifier)
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            "Todos os gastos",
                                            fontSize = 15.sp,
                                            color = coresTema.marcaTexto,
                                            modifier = Modifier
                                                .widthIn(min = 48.dp)
                                                .heightIn(min = 48.dp)
                                                .clickable(role = Role.Button) { irPara("todos_gastos?filtro=todos") }
                                                .padding(vertical = 12.dp),
                                        )
                                    }
                                    if (estado.gastosDeHoje.isEmpty()) {
                                        Text(
                                            "Nenhum gasto hoje",
                                            fontSize = 15.sp,
                                            color = coresTema.textoFraco,
                                            modifier = Modifier.padding(vertical = Espaco.g),
                                        )
                                    } else {
                                        for (gasto in estado.gastosDeHoje) {
                                            LinhaGastoComMenu(
                                                gasto = gasto,
                                                aoAbrir = { irPara("gasto/${gasto.id}") },
                                                aoApagar = { vm.apagarGasto(gasto.id) },
                                            )
                                        }
                                    }
                                }
                                EstadoViagem.Encerrada -> {
                                    AlertaPendencia(
                                        quantidade = resumo.semComprovante.size,
                                        aoAdicionar = { irPara("todos_gastos?filtro=sem_comprovante") },
                                        modifier = Modifier.padding(top = Espaco.g),
                                    )
                                }
                                EstadoViagem.SemViagem -> {}
                            }
                        }
                    }
                    Spacer(Modifier.padding(bottom = Espaco.g).heightIn(min = 48.dp))
                }
            }
            RodapeInicio(estado, irPara)
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })

    // A folha "Compras sem viagem" (§10.3); fecha sozinha quando a última sai.
    if (estado.filaAberta && estado.comprasFila.isNotEmpty()) {
        ComprasSemViagemView(
            compras = estado.comprasFila,
            destinos = estado.destinosCompras,
            aoFechar = { vm.fecharFila() },
            aoLancar = { vm.lancar(it) },
            aoDescartar = { vm.descartar(it) },
            fuso = fusoDoCelular(),
        )
    }
}

/**
 * O rodapé fixo do Início (o `safeAreaInset(edge: .bottom)` do iOS): a lista
 * rola, mas a ação principal nunca fica cortada pela barra de abas.
 */
@Composable
private fun RodapeInicio(estado: EstadoInicio, irPara: (String) -> Unit) {
    val viagem = estado.viagem
    val resumo = estado.resumo
    val mostrar = when {
        estado.leituraFalhou -> false
        viagem == null && estado.carregando -> false
        viagem == null || resumo == null -> true
        resumo.estado == EstadoViagem.SemViagem -> false
        // Viagem compartilhada: o convidado não edita a viagem (o "Editar viagem" de antes da ida some).
        resumo.estado is EstadoViagem.Antes && viagem.ehConvidado -> false
        else -> true
    }
    if (mostrar) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(coresTema.fundo)
                .padding(horizontal = Espaco.g)
                .padding(top = Espaco.p, bottom = Espaco.p),
        ) {
            when {
                viagem == null || resumo == null -> {
                    BotaoPrincipal("Nova viagem", onClick = { irPara("nova_viagem") })
                }
                else -> when (resumo.estado) {
                    is EstadoViagem.Antes -> {
                        BotaoSecundario(
                            "Editar viagem",
                            onClick = { irPara("editar_viagem/${viagem!!.id}") },
                        )
                    }
                    is EstadoViagem.Durante -> {
                        val cicloId = viagem!!.id
                        BotoesDeLancar(
                            aoFotografar = { irPara("lancar/$cicloId?comFoto=true") },
                            aoLancarSemFoto = { irPara("lancar/$cicloId") },
                        )
                    }
                    EstadoViagem.Encerrada -> {
                        BotaoPrincipal(
                            "Fechar viagem",
                            onClick = { irPara("fechar_viagem/${viagem!!.id}") },
                        )
                    }
                    EstadoViagem.SemViagem -> Unit
                }
            }
        }
    }
}

/**
 * O lugar da fila no Início: com a leitura boa, o aviso de sempre; com o
 * arquivo ilegível, a falha com "Tentar de novo" — nunca uma fila vazia falsa.
 */
@Composable
private fun AvisoOuFalhaDaFila(
    quantidade: Int,
    falhou: Boolean,
    aoVer: () -> Unit,
    aoTentarDeNovo: () -> Unit,
) {
    if (falhou) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().padding(top = Espaco.g),
        ) {
            FalhaDeLeitura(aoTentarDeNovo = aoTentarDeNovo)
        }
    } else {
        AvisoFila(quantidade = quantidade, aoVer = aoVer)
    }
}

/**
 * O aviso da fila "sem viagem" (`avisoFila` do iOS, §10.3): "N compras
 * esperando uma viagem" + "Ver" abre a folha. Como no iOS aparece em todos os
 * estados do Início — inclusive sem viagem ("Nenhuma viagem agora"), que é
 * quando a compra da fila mais precisa de destino.
 */
@Composable
private fun AvisoFila(quantidade: Int, aoVer: () -> Unit) {
    AlertaPendencia(
        quantidade = quantidade,
        aoAdicionar = aoVer,
        texto = textoComprasSemViagem(quantidade),
        rotulo = "Ver",
        dica = "Ver as compras",
        modifier = Modifier.fillMaxWidth().padding(top = Espaco.g),
    )
}

/** Acima disto a letra não cabe com os dois botões lado a lado: passam para coluna. */
private const val ESCALA_DA_COLUNA = 1.3f

/** Abaixo desta largura "Fotografar comprovante" não cabe ao lado do "+" (celular de 320 dp). */
private val LARGURA_DA_LINHA = 340.dp

/**
 * O rodapé da viagem em andamento (o `botoesRodape` do iOS, docs/comprovante-android.md
 * §8.5): "Fotografar comprovante" (principal) e o "+" redondo "Lançar sem foto"
 * lado a lado; com fonte grande (ou tela estreita), em coluna, e o "+" vira a
 * pílula com o texto.
 */
@Composable
private fun BotoesDeLancar(aoFotografar: () -> Unit, aoLancarSemFoto: () -> Unit, modifier: Modifier = Modifier) {
    val escala = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (escala > ESCALA_DA_COLUNA || maxWidth < LARGURA_DA_LINHA) {
            Column(verticalArrangement = Arrangement.spacedBy(Espaco.p), modifier = Modifier.fillMaxWidth()) {
                BotaoPrincipal("Fotografar comprovante", onClick = aoFotografar)
                BotaoSecundario("Lançar sem foto", onClick = aoLancarSemFoto, icone = Icons.Filled.Add)
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Espaco.p),
                modifier = Modifier.fillMaxWidth(),
            ) {
                BotaoPrincipal("Fotografar comprovante", onClick = aoFotografar, modifier = Modifier.weight(1f))
                BotaoCircular(Icons.Filled.Add, rotulo = "Lançar sem foto", onClick = aoLancarSemFoto)
            }
        }
    }
}

/** Topo: `SimboloBilhete` + "SoftSpend" (cabeçalho) e o avatar do menu da conta. */
@Composable
private fun TopoInicio(usuario: UsuarioMenu, aoPerfil: () -> Unit, aoSair: () -> Unit) {
    var menuAberto by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
        ) {
            SimboloBilhete(largura = 24.dp)
            Text(
                "SoftSpend",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.padding(start = Espaco.p),
            )
        }
        Spacer(Modifier.weight(1f))
        Box {
            AvatarIniciais(
                usuario = usuario,
                destacado = menuAberto,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { menuAberto = !menuAberto }
                    .padding(Espaco.p)
                    .semantics {
                        contentDescription = if (menuAberto) "Fechar menu da conta" else "Menu da conta"
                    },
            )
            QuandoDestrancado {
                DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                    Column(Modifier.padding(horizontal = Espaco.g, vertical = Espaco.p)) {
                        Text(
                            usuario.nome.ifEmpty { "Usuário" },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = coresTema.texto,
                        )
                        if (usuario.email.isNotEmpty()) {
                            Text(usuario.email, fontSize = 13.sp, color = coresTema.textoFraco)
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Perfil e ajustes") },
                        onClick = { menuAberto = false; aoPerfil() },
                    )
                    DropdownMenuItem(
                        text = { Text("Sair", color = coresTema.estouro) },
                        onClick = { menuAberto = false; aoSair() },
                    )
                }
            }
        }
    }
}

/** Título de seção ("Antes de viajar", "Hoje"), cabeçalho de acessibilidade. */
@Composable
internal fun SecaoTitulo(titulo: String, modifier: Modifier = Modifier) {
    Text(
        titulo,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = coresTema.texto,
        modifier = modifier.semantics { heading() },
    )
}

/** Linha de gasto com o menu "Apagar gasto" na pressão longa (§7.1.3). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinhaGastoComMenu(gasto: Gasto, aoAbrir: () -> Unit, aoApagar: () -> Unit) {
    var menuAberto by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Apagar gasto") { aoApagar(); true },
                    )
                }
                .combinedClickable(
                    onClick = aoAbrir,
                    onLongClick = { menuAberto = true },
                ),
        ) {
            LinhaGasto(gasto)
        }
        QuandoDestrancado {
            DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                DropdownMenuItem(
                    text = { Text("Apagar gasto", color = coresTema.estouro) },
                    onClick = { menuAberto = false; aoApagar() },
                )
            }
        }
    }
}
