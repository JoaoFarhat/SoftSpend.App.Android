package br.com.softspend.app.scenes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.app.Rotas
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.codigoCidade
import br.com.softspend.app.models.intervaloViagem
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.models.periodoPorExtenso
import br.com.softspend.app.models.rotuloCompartilhada
import br.com.softspend.app.models.rotuloDoPapel
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.AcessoSemPlanos
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.EstadoDetalheViagem
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.ViagensViewModel
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Estado da viagem à direita do código ("dia 4/6", "amanhã", "em N dias", "encerrada"). */
private fun estadoCurto(viagem: Viagem, hoje: LocalDate): String {
    val intervalo = intervaloViagem(viagem, fusoDoCelular()) ?: return ""
    val (ini, fim) = intervalo
    val total = ChronoUnit.DAYS.between(ini, fim).toInt() + 1
    return when {
        hoje < ini -> {
            val faltando = ChronoUnit.DAYS.between(hoje, ini).toInt()
            if (faltando == 1) "amanhã" else "em $faltando dias"
        }
        hoje > fim -> "encerrada"
        else -> "dia ${ChronoUnit.DAYS.between(ini, hoje).toInt() + 1}/$total"
    }
}

/** Frase única do TalkBack do cartão da viagem "Agora" (§7.2). */
private fun rotuloAgora(viagem: Viagem, hoje: LocalDate): String {
    val intervalo = intervaloViagem(viagem, fusoDoCelular())
    val periodo = intervalo?.let { periodoPorExtenso(it.first, it.second) } ?: viagem.periodo
    val posicao = intervalo?.let { (ini, fim) ->
        when {
            hoje < ini -> estadoCurto(viagem, hoje)
            hoje > fim -> "encerrada"
            else -> "dia ${ChronoUnit.DAYS.between(ini, hoje).toInt() + 1} de ${ChronoUnit.DAYS.between(ini, fim).toInt() + 1}"
        }
    } ?: ""
    val gasto = formatarBRLCurto(viagem.gastoTotal)
    val total = formatarBRLCurto(viagem.valorTotal)
    val frase = "${nomeCidade(viagem.titulo)}, $periodo${if (posicao.isEmpty()) "" else ", $posicao"}. Gastou $gasto de $total"
    return listOfNotNull(frase, rotuloCompartilhada(viagem)).joinToString(". ")
}

/** Linha de texto da viagem (Próximas/Anteriores): "{Cidade}, {20 a 25 de julho}". */
private fun linhaDeViagem(viagem: Viagem): String {
    val intervalo = intervaloViagem(viagem, fusoDoCelular())
    val periodo = intervalo?.let { periodoPorExtenso(it.first, it.second) } ?: viagem.periodo
    return "${nomeCidade(viagem.titulo)}, $periodo"
}

/**
 * `ViagensView.swift` do iOS (docs/telas-android.md §7.2): título "Viagens",
 * "Comparar" e "+" (Nova viagem) e as seções "Agora" / "Próximas" / "Anteriores".
 * O "Comparar" passa pelo [acesso] antes de abrir a rota (hoje sempre libera).
 */
@Composable
fun ViagensView(
    vm: ViagensViewModel,
    irPara: (String) -> Unit = {},
    acesso: AcessoAssinatura = AcessoSemPlanos,
) {
    val estado by vm.estado.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(coresTema.fundo)
            .padding(horizontal = Espaco.g),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
        ) {
            // O título ocupa o que sobra: com a fonte grande ele quebra a linha em
            // vez de empurrar "Comparar" e "+" para fora da tela.
            Text(
                "Viagens",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            // Sempre visível, como no iPhone: com menos de 2 viagens a tela mostra o estado vazio.
            TextButton(
                onClick = { if (acesso.exigirAcesso()) irPara(Rotas.COMPARAR_VIAGENS) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = "Comparar viagens" },
            ) {
                Text(
                    "Comparar",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = coresTema.marcaTexto,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            IconButton(
                onClick = { irPara("nova_viagem") },
                modifier = Modifier.size(48.dp).semantics { contentDescription = "Nova viagem" },
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = coresTema.marca)
            }
        }
        // Viagem compartilhada: entra na viagem de outra conta pelo código do convite.
        TextButton(
            onClick = { irPara(Rotas.ENTRAR_COM_CODIGO) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text("Entrar com código", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marcaTexto)
        }

        val semNenhuma = estado.agora == null && estado.proximas.isEmpty() && estado.anteriores.isEmpty()
        if (estado.leituraFalhou) {
            Box(Modifier.fillMaxWidth().heightIn(min = 320.dp), contentAlignment = Alignment.Center) {
                FalhaDeLeitura(aoTentarDeNovo = { vm.tentarLerDeNovo() })
            }
        } else if (semNenhuma && !estado.carregando) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(vertical = Espaco.g),
            ) {
                Text(
                    "Nenhuma viagem ainda",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = coresTema.texto,
                    modifier = Modifier.padding(top = Espaco.g),
                )
                BotaoPrincipal(
                    "Nova viagem",
                    onClick = { irPara("nova_viagem") },
                    modifier = Modifier.padding(top = Espaco.g),
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(Espaco.m)) {
                estado.agora?.let { agora ->
                    item(key = "agora") {
                        SecaoTitulo("Agora", modifier = Modifier.padding(top = Espaco.m))
                        CartaoAgora(
                            viagem = agora,
                            hoje = estado.hoje,
                            aoAbrir = { vm.abrirViagem(agora.id); irPara("viagem/${agora.id}") },
                            aoFechar = { irPara("fechar_viagem/${agora.id}") },
                            modifier = Modifier.padding(top = Espaco.m),
                        )
                    }
                }
                if (estado.proximas.isNotEmpty()) {
                    item(key = "proximas") { SecaoTitulo("Próximas", modifier = Modifier.padding(top = Espaco.m)) }
                    items(estado.proximas.size, key = { "prox_${estado.proximas[it].id}" }) { i ->
                        val v = estado.proximas[i]
                        LinhaDeViagem(
                            viagem = v,
                            valor = "total de ${formatarBRLCurto(v.valorTotal)}",
                            rotulo = "${linhaDeViagem(v)}, total de ${formatarBRLCurto(v.valorTotal)}",
                            mostrarPdf = false,
                            aoAbrir = { vm.abrirViagem(v.id); irPara("viagem/${v.id}") },
                            aoFechar = { irPara("fechar_viagem/${v.id}") },
                        )
                    }
                }
                if (estado.anteriores.isNotEmpty()) {
                    item(key = "anteriores") { SecaoTitulo("Anteriores", modifier = Modifier.padding(top = Espaco.m)) }
                    items(estado.anteriores.size, key = { "ant_${estado.anteriores[it].id}" }) { i ->
                        val v = estado.anteriores[i]
                        if (i == estado.anteriores.lastIndex) {
                            androidx.compose.runtime.LaunchedEffect(v.id) { vm.carregarMaisViagens() }
                        }
                        LinhaDeViagem(
                            viagem = v,
                            valor = formatarBRLCurto(v.gastoTotal),
                            rotulo = "${linhaDeViagem(v)}, gastou ${formatarBRLCurto(v.gastoTotal)}",
                            mostrarPdf = true,
                            aoAbrir = { vm.abrirViagem(v.id); irPara("viagem/${v.id}") },
                            aoFechar = { irPara("fechar_viagem/${v.id}") },
                        )
                    }
                }
                item { Spacer(Modifier.heightIn(min = 48.dp)) }
            }
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/** O cartão "Agora": contorno `marca`, código de 3 letras + estado, progresso e "{gasto} de {total}". */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CartaoAgora(
    viagem: Viagem,
    hoje: LocalDate,
    aoAbrir: () -> Unit,
    aoFechar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuAberto by remember { mutableStateOf(false) }
    val progresso = if (viagem.valorTotal > BigDecimal.ZERO) {
        viagem.gastoTotal.divide(viagem.valorTotal, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
    } else 0f
    Box(modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Raio.lista))
                .border(1.5.dp, coresTema.marca, RoundedCornerShape(Raio.lista))
                .semantics {
                    contentDescription = rotuloAgora(viagem, hoje)
                    customActions = listOf(
                        CustomAccessibilityAction("Abrir viagem") { aoAbrir(); true },
                        CustomAccessibilityAction("Fechar viagem e PDF") { aoFechar(); true },
                    )
                }
                .combinedClickable(onClick = aoAbrir, onLongClick = { menuAberto = true })
                .padding(Espaco.g),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(codigoCidade(viagem.titulo), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = coresTema.texto)
                Spacer(Modifier.weight(1f))
                Text(estadoCurto(viagem, hoje), fontSize = 15.sp, color = coresTema.textoFraco)
            }
            Text(linhaDeViagem(viagem), fontSize = 15.sp, color = coresTema.textoFraco, modifier = Modifier.padding(top = 2.dp))
            rotuloCompartilhada(viagem)?.let {
                Text(it, fontSize = 13.sp, color = coresTema.textoFraco, modifier = Modifier.padding(top = 2.dp))
            }
            LinearProgressIndicator(
                progress = { progresso },
                color = coresTema.marca,
                trackColor = coresTema.superficie2,
                modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
            )
            Text(
                "${formatarBRLCurto(viagem.gastoTotal)} de ${formatarBRLCurto(viagem.valorTotal)}",
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        QuandoDestrancado {
            DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                DropdownMenuItem(text = { Text("Abrir viagem") }, onClick = { menuAberto = false; aoAbrir() })
                DropdownMenuItem(text = { Text("Fechar viagem e PDF") }, onClick = { menuAberto = false; aoFechar() })
            }
        }
    }
}

/** Linha de viagem das seções Próximas/Anteriores (toque abre, longa dá o menu). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinhaDeViagem(
    viagem: Viagem,
    valor: String,
    rotulo: String,
    mostrarPdf: Boolean,
    aoAbrir: () -> Unit,
    aoFechar: () -> Unit,
) {
    var menuAberto by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(Raio.lista))
                .background(coresTema.superficie)
                .semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull(rotulo, rotuloCompartilhada(viagem)).joinToString(". ")
                    customActions = listOf(
                        CustomAccessibilityAction("Abrir viagem") { aoAbrir(); true },
                        CustomAccessibilityAction("Fechar viagem e PDF") { aoFechar(); true },
                    )
                }
                .combinedClickable(onClick = aoAbrir, onLongClick = { menuAberto = true })
                .padding(horizontal = Espaco.g, vertical = Espaco.m),
        ) {
            Column(Modifier.weight(1f)) {
                Text(linhaDeViagem(viagem), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
                Text(valor, fontSize = 13.sp, color = coresTema.textoFraco)
                rotuloCompartilhada(viagem)?.let { Text(it, fontSize = 13.sp, color = coresTema.textoFraco) }
            }
            if (mostrarPdf) {
                TextButton(
                    onClick = aoFechar,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "PDF de ${nomeCidade(viagem.titulo)}" },
                ) {
                    Text("PDF", color = coresTema.marcaTexto, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        QuandoDestrancado {
            DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                DropdownMenuItem(text = { Text("Abrir viagem") }, onClick = { menuAberto = false; aoAbrir() })
                DropdownMenuItem(text = { Text("Fechar viagem e PDF") }, onClick = { menuAberto = false; aoFechar() })
            }
        }
    }
}

/**
 * `DetalheViagemView` do `ViagensView.swift` (docs/telas-android.md §7.7): a
 * lista de Todos os gastos daquela viagem ([lista], com o mesmo `cicloId`) e o
 * menu "Ações da viagem". Não troca a viagem do Início.
 */
@Composable
fun DetalheViagemView(
    vm: DetalheViagemViewModel,
    lista: TodosGastosViewModel,
    aoVoltar: () -> Unit,
    irPara: (String) -> Unit = {},
) {
    val estado by vm.estado.collectAsState()
    var menuAberto by remember { mutableStateOf(false) }

    // Excluiu ou saiu da viagem: volta.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }

    // "A reembolsar" (só com gasto marcado em "Quem pagou") e, na viagem compartilhada,
    // "Quem está na viagem" (e o "Sair" do convidado); sem nenhum dos dois, nada muda.
    val aReembolsar = estado.textoAReembolsar
    val cabecalho: (@Composable () -> Unit)? = if (estado.participantes.isNotEmpty() || aReembolsar != null) {
        @Composable {
            Column {
                aReembolsar?.let { LinhaAReembolsar(it) }
                if (estado.participantes.isNotEmpty()) {
                    QuemEstaNaViagem(
                        estado = estado,
                        aoRemover = { vm.pedirRemover(it) },
                        aoSair = { vm.pedirSair() },
                    )
                }
            }
        }
    } else {
        null
    }

    TodosGastosView(
        vm = lista,
        raiz = false,
        irPara = irPara,
        aoVoltar = aoVoltar,
        leituraFalhouExterna = estado.leituraFalhou,
        aoTentarDeNovo = {
            vm.tentarLerDeNovo()
            lista.tentarLerDeNovo()
        },
        cabecalho = cabecalho,
    ) {
        val viagem = estado.viagem
        if (viagem != null && estado.podeConvidar) {
            TextButton(
                onClick = { irPara("convidar/${viagem.id}") },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Convidar", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marcaTexto)
            }
        }
        if (viagem != null) {
            Box {
                IconButton(
                    onClick = { menuAberto = true },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "Ações da viagem" },
                ) {
                    Icon(Icons.Filled.MoreVert, contentDescription = null, tint = coresTema.marcaTexto)
                }
                QuandoDestrancado {
                    DropdownMenu(expanded = menuAberto, onDismissRequest = { menuAberto = false }) {
                        DropdownMenuItem(
                            text = { Text("Lançar gasto") },
                            onClick = { menuAberto = false; irPara("lancar/${viagem.id}") },
                        )
                        DropdownMenuItem(
                            text = { Text("Importar fatura do cartão") },
                            onClick = { menuAberto = false; irPara("importar_fatura/${viagem.id}") },
                        )
                        DropdownMenuItem(
                            text = { Text("Fechar viagem e PDF") },
                            onClick = { menuAberto = false; irPara("fechar_viagem/${viagem.id}") },
                        )
                        // Editar (datas = criar/apagar dias) e excluir são só do dono.
                        if (estado.podeEditar) {
                            DropdownMenuItem(
                                text = { Text("Editar viagem") },
                                onClick = { menuAberto = false; irPara("editar_viagem/${viagem.id}") },
                            )
                            DropdownMenuItem(
                                text = { Text("Excluir viagem", color = coresTema.estouro) },
                                onClick = { menuAberto = false; vm.pedirExcluir() },
                            )
                        }
                        // O convidado sai (o dono nunca vê); sem conexão fica desligado.
                        if (estado.podeSair) {
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            "Sair da viagem",
                                            color = if (estado.acoesDeMembrosLigadas) coresTema.estouro else coresTema.textoFraco,
                                        )
                                        if (!estado.conectado) {
                                            Text(EstadoDetalheViagem.AVISO_SEM_CONEXAO, fontSize = 13.sp, color = coresTema.textoFraco)
                                        }
                                    }
                                },
                                enabled = estado.acoesDeMembrosLigadas,
                                onClick = { menuAberto = false; vm.pedirSair() },
                            )
                        }
                    }
                }
            }
        }
    }

    if (estado.confirmandoExcluir) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarExcluir() },
                title = { Text(estado.tituloExcluir) },
                text = { Text("A viagem e todos os gastos dela serão apagados.") },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarExcluir() }) {
                        Text("Excluir viagem", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarExcluir() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    estado.confirmandoRemover?.let {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarRemover() },
                title = { Text(estado.tituloRemover) },
                text = { Text(EstadoDetalheViagem.TEXTO_REMOVER) },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarRemover() }) {
                        Text("Remover", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarRemover() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    if (estado.confirmandoSair) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarSair() },
                title = { Text(EstadoDetalheViagem.TITULO_SAIR) },
                text = { Text(EstadoDetalheViagem.TEXTO_SAIR) },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarSair() }) {
                        Text("Sair da viagem", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarSair() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    // "Sair" esperou por gasto não enviado; com gasto em falha, "Abrir gasto" leva a ele (corrigir ou apagar).
    estado.saidaBloqueada?.let { bloqueio ->
        val agoraNao: (@Composable () -> Unit)? = if (bloqueio.gastoParaAbrir != null) {
            @Composable {
                TextButton(onClick = { vm.saidaBloqueadaLida() }) {
                    Text("Agora não", color = coresTema.marcaTexto)
                }
            }
        } else {
            null
        }
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.saidaBloqueadaLida() },
                title = { Text(EstadoDetalheViagem.TITULO_SAIDA_BLOQUEADA) },
                text = { Text(bloqueio.mensagem) },
                confirmButton = {
                    val gastoId = bloqueio.gastoParaAbrir
                    if (gastoId != null) {
                        TextButton(onClick = { vm.saidaBloqueadaLida(); irPara("gasto/$gastoId") }) {
                            Text(EstadoDetalheViagem.BOTAO_ABRIR_GASTO, color = coresTema.marcaTexto)
                        }
                    } else {
                        TextButton(onClick = { vm.saidaBloqueadaLida() }) {
                            Text("OK", color = coresTema.marcaTexto)
                        }
                    }
                },
                dismissButton = agoraNao,
            )
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/** "A reembolsar: R$ 123,45", no topo do Detalhe da viagem (fora do saldo, da diária e do teto). */
@Composable
private fun LinhaAReembolsar(texto: String) {
    Text(
        texto,
        fontSize = 17.sp,
        color = coresTema.texto,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.m)
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    )
}

/**
 * "Quem está na viagem" (só na viagem com convidados): dono primeiro, cada um
 * com o nome de usuário (nunca o e-mail) e "Dono"/"Convidado"; o dono tem
 * "Remover" em cada convidado e o convidado tem "Sair da viagem". Sem
 * conexão, os dois ficam desligados com "Precisa de conexão.".
 */
@Composable
private fun QuemEstaNaViagem(
    estado: EstadoDetalheViagem,
    aoRemover: (MembroDaViagem) -> Unit,
    aoSair: () -> Unit,
) {
    val ligado = estado.acoesDeMembrosLigadas
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.m),
    ) {
        Text(
            EstadoDetalheViagem.TITULO_PARTICIPANTES,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.texto,
            modifier = Modifier.semantics { heading() },
        )
        Column(
            modifier = Modifier
                .padding(top = Espaco.p)
                .fillMaxWidth()
                .clip(RoundedCornerShape(Raio.lista))
                .background(coresTema.superficie),
        ) {
            estado.participantes.forEach { membro ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = Espaco.g, vertical = Espaco.p),
                ) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                        Text(membro.username, fontSize = 17.sp, color = coresTema.texto)
                        Text(rotuloDoPapel(membro.papel), fontSize = 13.sp, color = coresTema.textoFraco)
                    }
                    if (estado.podeRemover(membro)) {
                        TextButton(
                            onClick = { aoRemover(membro) },
                            enabled = ligado,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Remover ${membro.username}" },
                        ) {
                            Text(
                                "Remover",
                                fontWeight = FontWeight.SemiBold,
                                color = if (ligado) coresTema.estouro else coresTema.textoFraco,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
        }
        estado.avisoSozinho?.let { aviso ->
            Text(
                aviso,
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.p),
            )
        }
        if (estado.podeSair) {
            TextButton(
                onClick = aoSair,
                enabled = ligado,
                modifier = Modifier.heightIn(min = 48.dp).padding(top = Espaco.p),
            ) {
                Text(
                    "Sair da viagem",
                    fontWeight = FontWeight.SemiBold,
                    color = if (ligado) coresTema.estouro else coresTema.textoFraco,
                )
            }
        }
        val temAcao = estado.podeSair || estado.participantes.any { estado.podeRemover(it) }
        if (temAcao && !estado.conectado) {
            Text(
                EstadoDetalheViagem.AVISO_SEM_CONEXAO,
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.p),
            )
        }
    }
}
