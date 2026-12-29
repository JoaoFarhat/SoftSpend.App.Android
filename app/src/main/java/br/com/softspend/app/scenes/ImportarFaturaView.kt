package br.com.softspend.app.scenes

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.EstiloSelo
import br.com.softspend.app.componentes.IconeCategoria
import br.com.softspend.app.componentes.Selo
import br.com.softspend.app.componentes.ValorMonetario
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.OpenFinanceMatchStatus
import br.com.softspend.app.models.TipoCompraFatura
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.InterpretadorComprovante
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.viewmodels.CompraConferencia
import br.com.softspend.app.viewmodels.ConsentimentoFatura
import br.com.softspend.app.viewmodels.EstadoImportarFatura
import br.com.softspend.app.viewmodels.EtapaFatura
import br.com.softspend.app.viewmodels.ImportarFaturaViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Os textos da tela do iOS (docs/comprovante-android.md §9.3). */
object TextosFatura {
    const val TITULO = "Importar fatura"
    const val ESCOLHENDO_TITULO = "Conferir a fatura do cartão"
    const val ESCOLHENDO_CORPO = "Escolha a fatura em PDF, OFX ou CSV. O SoftSpend compara as compras com os gastos da " +
        "viagem e mostra o que falta — nada é criado antes de você tocar em Importar.\n\nPDF protegido por senha " +
        "funciona: o app pede a senha na hora e não a guarda."
    const val AVISO_TITULO = "A fatura passa pela IA"
    const val AVISO_CORPO = "A fatura vai para o Claude (Anthropic) para ler as compras. Pode ter seu nome e endereço. O " +
        "arquivo não fica guardado no SoftSpend, só as compras que você confirmar. OFX e CSV não vão para a IA."
    const val SENHA_TITULO = "Fatura protegida por senha"
    const val SENHA_CORPO = "Digite a senha do PDF. Ela vai só na requisição — o app não a guarda nem mostra de novo."
    const val SENHA_INCORRETA = "Senha incorreta. Tente de novo — ela vai só na requisição e não é guardada."
    const val SENHA_ROTULO = "Senha do PDF"
    const val PRONTO_TITULO = "Fatura importada"
    /** O iOS fala do selo "Na fatura", que nenhuma tela mostra; aqui só o que acontece (§9.4). */
    const val PRONTO_RODAPE = "Os gastos novos aparecem na viagem com os outros; o vínculo com a fatura foi registrado."
    const val ERRO_TITULO = "Não foi dessa vez"
    const val SEM_VENCIMENTO = "O arquivo não trouxe o vencimento da fatura — informe a data para importar."
    const val NENHUMA_COMPRA = "Nenhuma compra foi lida deste arquivo."
}

/**
 * "Importar fatura do cartão" (`ImportarFaturaView.swift` do iOS;
 * docs/comprovante-android.md §9): tela cheia sem a barra de abas. Toda a
 * regra está no [ImportarFaturaViewModel]; aqui só a montagem.
 */
@Composable
fun ImportarFaturaView(vm: ImportarFaturaViewModel, aoFechar: () -> Unit) {
    val estado by vm.estado.collectAsState()
    val senha by vm.senha.collectAsState()
    val contexto = LocalContext.current
    val seletor = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // Cancelar o seletor fica na tela atual.
        if (uri != null) vm.receberArquivo(uri)
    }
    // Sair da tela cancela a leitura e esquece a senha (a importação segue, D7).
    DisposableEffect(vm) { onDispose { vm.sairDaTela() } }

    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraFatura(aoFechar)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            ConteudoFatura(
                estado = estado,
                senha = senha,
                vm = vm,
                escolherArquivo = {
                    abrirSeletorSemCair(
                        abrir = { seletor.launch(ArquivoFatura.TIPOS_DO_SELETOR) },
                        aoFalhar = { Toast.makeText(contexto, FALHA_ABRIR_SELETOR, Toast.LENGTH_SHORT).show() },
                    )
                },
                aoFechar = aoFechar,
            )
        }
    }
}

/** A barra: "Fechar" à esquerda, "Importar fatura" no meio (o `.inline` do iOS). */
@Composable
private fun BarraFatura(aoFechar: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Espaco.p / 2)) {
        TextButton(onClick = aoFechar, modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp)) {
            Text("Fechar", fontSize = 17.sp, color = coresTema.marcaTexto)
        }
        Text(
            TextosFatura.TITULO,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.texto,
            modifier = Modifier.align(Alignment.Center).semantics { heading() },
        )
    }
}

@Composable
private fun ConteudoFatura(
    estado: EstadoImportarFatura,
    senha: String,
    vm: ImportarFaturaViewModel,
    escolherArquivo: () -> Unit,
    aoFechar: () -> Unit,
) {
    when (val etapa = estado.etapa) {
        EtapaFatura.Escolhendo -> TelaTexto(
            icone = Icons.Outlined.UploadFile,
            titulo = TextosFatura.ESCOLHENDO_TITULO,
            corpo = TextosFatura.ESCOLHENDO_CORPO,
            aviso = estado.avisoAssinatura,
        ) { BotaoPrincipal("Escolher arquivo", onClick = escolherArquivo) }

        is EtapaFatura.Consentindo -> when (etapa.tipo) {
            ConsentimentoFatura.PERGUNTA -> ConsentimentoLeituraView(aoResponder = vm::responderConsentimento)
            ConsentimentoFatura.AVISO_FATURA -> TelaTexto(
                icone = Icons.Outlined.Description,
                titulo = TextosFatura.AVISO_TITULO,
                corpo = TextosFatura.AVISO_CORPO,
            ) {
                BotaoPrincipal("Continuar", onClick = vm::continuarAvisoFatura)
                BotaoTexto("Agora não", vm::voltarParaEscolha)
            }
        }

        EtapaFatura.Lendo -> Aguardando("Lendo a fatura…", "A leitura por IA pode demorar até um minuto. Nada é gravado agora.")
        EtapaFatura.PedindoSenha -> PedindoSenha(estado.senhaIncorreta, senha, vm)
        EtapaFatura.Conferindo -> Conferencia(estado, vm)
        EtapaFatura.Importando -> Aguardando("Importando…", "Gravando a fatura e criando os gastos marcados.")
        EtapaFatura.Pronto -> TelaTexto(
            icone = Icons.Filled.CheckCircle,
            titulo = TextosFatura.PRONTO_TITULO,
            corpo = "${estado.resumoImportacao}\n\n${TextosFatura.PRONTO_RODAPE}",
        ) { BotaoPrincipal("Fechar", onClick = aoFechar) }

        is EtapaFatura.Erro -> TelaTexto(
            icone = Icons.Outlined.WarningAmber,
            titulo = TextosFatura.ERRO_TITULO,
            corpo = etapa.mensagem,
        ) {
            BotaoPrincipal("Escolher outro arquivo", onClick = vm::voltarParaEscolha)
            BotaoTexto("Fechar", aoFechar)
        }
    }
}

// region Telas de mensagem

/** Moldura das telas de uma mensagem: ícone, título grande e corpo, botões fixos embaixo. */
@Composable
private fun TelaTexto(
    icone: ImageVector,
    titulo: String,
    corpo: String,
    aviso: String? = null,
    botoes: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 72.dp, bottom = Espaco.g)
                .larguraLegivel(),
        ) {
            IconeDaTela(icone)
            Text(
                titulo,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.padding(top = 28.dp).semantics { heading() },
            )
            Text(corpo, fontSize = 17.sp, color = coresTema.textoFraco, modifier = Modifier.padding(top = Espaco.m))
            if (aviso != null) Faixa(aviso, Modifier.padding(top = Espaco.g))
        }
        Rodape(botoes)
    }
}

@Composable
private fun Rodape(botoes: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .background(coresTema.fundo)
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(bottom = Espaco.p)
            .larguraLegivel(),
        content = botoes,
    )
}

@Composable
private fun BotaoTexto(titulo: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(titulo, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.textoFraco)
    }
}

@Composable
private fun IconeDaTela(icone: ImageVector) {
    val lado = (48 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(lado).background(coresTema.marcaFundo, RoundedCornerShape(Raio.lista)),
    ) {
        Icon(icone, contentDescription = null, tint = coresTema.marcaTexto)
    }
}

@Composable
private fun Aguardando(titulo: String, detalhe: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().padding(Espaco.g).larguraLegivel(),
    ) {
        CircularProgressIndicator(color = coresTema.marca)
        Text(titulo, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
        Text(detalhe, fontSize = 15.sp, color = coresTema.textoFraco, textAlign = TextAlign.Center)
    }
}

// endregion

// region Senha do PDF

/** A senha só em memória: teclado de senha, sem sugestão nem autocorreção, fora do estado salvo. */
@Composable
private fun PedindoSenha(senhaIncorreta: Boolean, senha: String, vm: ImportarFaturaViewModel) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 72.dp, bottom = Espaco.g)
                .larguraLegivel(),
        ) {
            IconeDaTela(Icons.Outlined.Lock)
            Text(
                TextosFatura.SENHA_TITULO,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.padding(top = 28.dp).semantics { heading() },
            )
            Text(
                if (senhaIncorreta) TextosFatura.SENHA_INCORRETA else TextosFatura.SENHA_CORPO,
                fontSize = 17.sp,
                color = if (senhaIncorreta) coresTema.estouro else coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.m),
            )
            Column(
                Modifier
                    .padding(top = Espaco.g)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Raio.lista))
                    .background(coresTema.superficie)
                    .padding(horizontal = Espaco.g, vertical = Espaco.m),
            ) {
                Text(
                    TextosFatura.SENHA_ROTULO,
                    fontSize = 13.sp,
                    color = coresTema.textoFraco,
                    modifier = Modifier.clearAndSetSemantics { },
                )
                TextField(
                    value = senha,
                    onValueChange = vm::digitarSenha,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { vm.enviarSenha() }),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, color = coresTema.texto),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = coresTema.marcaTexto,
                    ),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = TextosFatura.SENHA_ROTULO },
                )
            }
        }
        Rodape { BotaoPrincipal("Ler fatura", onClick = vm::enviarSenha, enabled = senha.isNotBlank()) }
    }
}

// endregion

// region Conferência

@Composable
private fun Conferencia(estado: EstadoImportarFatura, vm: ImportarFaturaViewModel) {
    var foraAberto by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .larguraLegivel(),
        ) {
            item(key = "cabecalho") { Cabecalho(estado) }
            item(key = "avisos") { Avisos(estado) }
            if (estado.precisaVencimento) {
                item(key = "vencimento") { CampoVencimento(estado.vencimentoInformado, vm::informarVencimento) }
            }
            if (estado.compras.isEmpty()) {
                item(key = "sem_compras") {
                    Text(
                        TextosFatura.NENHUMA_COMPRA,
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
            } else {
                if (estado.jaLancadas.isNotEmpty()) {
                    item(key = "secao_ja_lancadas") { Secao("Já lançadas") }
                    comprasDoGrupo("ja_lancada", estado.jaLancadas) { LinhaJaLancada(it, vm) }
                }
                if (estado.faltam.isNotEmpty() || estado.estornosEEncargos.isNotEmpty()) {
                    item(key = "secao_faltam") {
                        Secao("Faltam na viagem") {
                            if (estado.faltam.isNotEmpty()) {
                                TextButton(
                                    onClick = { if (estado.todasFaltamMarcadas) vm.desmarcarTodas() else vm.marcarTodas() },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        if (estado.todasFaltamMarcadas) "Desmarcar todas" else "Marcar todas",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = coresTema.marcaTexto,
                                    )
                                }
                            }
                        }
                    }
                    if (estado.faltam.isNotEmpty()) comprasDoGrupo("faltam", estado.faltam) { LinhaFaltam(it, vm) }
                    if (estado.estornosEEncargos.isNotEmpty()) {
                        item(key = "espaco_estornos") { Spacer(Modifier.height(Espaco.p)) }
                        comprasDoGrupo("outros", estado.estornosEEncargos) { LinhaOutros(it) }
                    }
                }
                if (estado.foraDaViagem.isNotEmpty()) {
                    item(key = "secao_fora") {
                        SecaoFora(estado.foraDaViagem.size, foraAberto) { foraAberto = !foraAberto }
                    }
                    if (foraAberto) comprasDoGrupo("fora", estado.foraDaViagem) { LinhaOutros(it, fora = true) }
                }
            }
            item(key = "fim") { Spacer(Modifier.height(Espaco.g)) }
        }
        Rodape { BotaoPrincipal("Importar", onClick = vm::tocarImportar) }
    }
}

/** Emissor e final do cartão, fechamento, vencimento e total — o que a leitura achou. */
@Composable
private fun Cabecalho(estado: EstadoImportarFatura) {
    val fatura = estado.fatura
    val titulo = listOfNotNull(fatura?.emissor, fatura?.finalCartao?.let { "···$it" }).joinToString(" ")
    val detalhes = listOfNotNull(
        fatura?.fechamento?.let { "fecha ${dataCurta(it)}" },
        fatura?.vencimento?.let { "vence ${dataCurta(it)}" },
        fatura?.totalFatura?.let { "total ${formatarBRL(it)}" },
    )
    Column(
        Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.m)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        Text(titulo.ifEmpty { "Fatura lida" }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
        if (detalhes.isNotEmpty()) {
            Text(detalhes.joinToString(" · "), fontSize = 15.sp, color = coresTema.textoFraco)
        }
    }
}

/** Avisos da assinatura, dos gastos pendentes, do vencimento, do `soma_confere` e do servidor. */
@Composable
private fun Avisos(estado: EstadoImportarFatura) {
    val fatura = estado.fatura
    val textos = buildList {
        estado.avisoAssinatura?.let { add(it) }
        estado.avisoPendentes?.let { add("$it.") }
        if (estado.precisaVencimento) add(TextosFatura.SEM_VENCIMENTO)
        if (fatura?.somaConfere == false) {
            val diferenca = fatura.diferenca?.let { " (diferença de ${formatarBRL(it)})" }.orEmpty()
            add("Não consegui ler tudo: confira a lista antes de importar$diferenca.")
        }
        addAll(fatura?.avisos.orEmpty())
    }
    if (textos.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = Modifier.padding(horizontal = Espaco.g + 2.dp).padding(top = Espaco.m),
    ) {
        for (texto in textos) Faixa(texto)
    }
}

@Composable
private fun Faixa(texto: String, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.alertaFundo)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = coresTema.alertaTexto, modifier = Modifier.size(18.dp))
        Text(texto, fontSize = 15.sp, color = coresTema.alertaTexto)
    }
}

/** "Vencimento da fatura" quando o arquivo não trouxe a data: vai no `POST /api/faturas`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CampoVencimento(data: LocalDate, aoEscolher: (LocalDate) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .padding(top = Espaco.m)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .clickable(role = Role.Button) { aberto = true }
            .heightIn(min = 48.dp)
            .padding(horizontal = Espaco.g, vertical = Espaco.m)
            .semantics(mergeDescendants = true) {},
    ) {
        Text("Vencimento da fatura", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto, modifier = Modifier.weight(1f))
        Text(dataComAno(data), fontSize = 17.sp, color = coresTema.marcaTexto)
    }
    if (aberto) {
        val estadoData = rememberDatePickerState(initialSelectedDateMillis = data.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        val estadoJanela = rememberSaveableStateHolder()
        QuandoDestrancado {
            DatePickerDialog(
                onDismissRequest = { aberto = false },
                confirmButton = {
                    TextButton(onClick = {
                        estadoData.selectedDateMillis?.let { aoEscolher(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                        aberto = false
                    }) { Text("OK", color = coresTema.marcaTexto) }
                },
                dismissButton = { TextButton(onClick = { aberto = false }) { Text("Cancelar", color = coresTema.marcaTexto) } },
            ) {
                estadoJanela.SaveableStateProvider("vencimento") {
                    DatePicker(state = estadoData)
                }
            }
        }
    }
}

private fun dataComAno(data: LocalDate): String = "%02d/%02d/%04d".format(data.dayOfMonth, data.monthValue, data.year)

@Composable
private fun Secao(titulo: String, acao: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Espaco.g + 10.dp, end = Espaco.g)
            .padding(top = 28.dp - Espaco.p, bottom = Espaco.p),
    ) {
        Text(
            titulo,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        acao()
    }
}

/** "Fora desta viagem (N)": recolhido e ignorado; toque abre e fecha. */
@Composable
private fun SecaoFora(quantidade: Int, aberto: Boolean, alternar: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = alternar)
            .heightIn(min = 48.dp)
            .padding(start = Espaco.g + 10.dp, end = Espaco.g)
            .padding(top = 28.dp - Espaco.p, bottom = Espaco.p)
            .clearAndSetSemantics {
                contentDescription = "$quantidade compras fora da viagem, ignoradas"
                stateDescription = if (aberto) "Aberto" else "Recolhido"
                heading()
            },
    ) {
        Text(
            "Fora desta viagem ($quantidade)",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = coresTema.textoFraco,
            modifier = Modifier.rotate(if (aberto) 90f else 0f),
        )
    }
}

/** Cartão de linhas com divisor, como as listas do app. */
private fun LazyListScope.comprasDoGrupo(
    prefixo: String,
    itens: List<CompraConferencia>,
    linha: @Composable (CompraConferencia) -> Unit,
) {
    items(
        count = itens.size,
        key = { indice -> "${prefixo}_${itens[indice].id}" },
    ) { indice ->
        ItemDoGrupo(indice, itens.size) { linha(itens[indice]) }
    }
}

@Composable
private fun ItemDoGrupo(indice: Int, quantidade: Int, conteudo: @Composable () -> Unit) {
    val forma = when {
        quantidade == 1 -> RoundedCornerShape(Raio.lista)
        indice == 0 -> RoundedCornerShape(topStart = Raio.lista, topEnd = Raio.lista)
        indice == quantidade - 1 -> RoundedCornerShape(bottomStart = Raio.lista, bottomEnd = Raio.lista)
        else -> RoundedCornerShape(0.dp)
    }
    Column(
        Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .fillMaxWidth()
            .clip(forma)
            .background(coresTema.superficie),
    ) {
        if (indice > 0) Box(Modifier.padding(start = 64.dp).fillMaxWidth().height(0.5.dp).background(coresTema.borda))
        conteudo()
    }
}

/** Descrição formatada, data curta, parcela e valor original. */
@Composable
private fun InfoCompra(compra: CompraLida, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(InterpretadorComprovante.formatarTitulo(compra.descricao), fontSize = 17.sp, color = coresTema.texto)
        val detalhes = listOfNotNull(dataCurta(compra.data), compra.textoParcela, compra.valorOriginal).joinToString(" · ")
        if (detalhes.isNotEmpty()) Text(detalhes, fontSize = 13.sp, color = coresTema.textoFraco)
    }
}

/** "Já lançadas": o selo do vínculo e os botões "Confirmar" (só no "Revisar") e "Desvincular". */
@Composable
private fun LinhaJaLancada(item: CompraConferencia, vm: ImportarFaturaViewModel) {
    Column(Modifier.padding(horizontal = Espaco.g, vertical = Espaco.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Espaco.m)) {
            IconeCategoria(item.compra.categoria)
            InfoCompra(item.compra, Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ValorMonetario(item.compra.valor, cor = coresTema.texto)
                SeloDoVinculo(item)
            }
        }
        if (!item.confirmada) {
            Row(horizontalArrangement = Arrangement.spacedBy(Espaco.p), modifier = Modifier.padding(start = 34.dp)) {
                if (item.compra.match?.matchStatus == OpenFinanceMatchStatus.REVIEW) {
                    TextButton(
                        onClick = { vm.confirmar(item.id) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics {
                            contentDescription = RotulosFatura.confirmar(item.compra.descricao, item.compra.valor)
                        },
                    ) {
                        Text("Confirmar", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marcaTexto)
                    }
                }
                TextButton(
                    onClick = { vm.desvincular(item.id) },
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        contentDescription = RotulosFatura.desvincular(item.compra.descricao, item.compra.valor)
                    },
                ) {
                    Text("Desvincular", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.textoFraco)
                }
            }
        }
    }
}

/** "Faltam": desmarcada por padrão; toque marca ou desmarca. A desvinculada ganha "Vincular de novo". */
@Composable
private fun LinhaFaltam(item: CompraConferencia, vm: ImportarFaturaViewModel) {
    Column(Modifier.padding(horizontal = Espaco.g, vertical = Espaco.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Espaco.m), verticalAlignment = Alignment.Top) {
            IconeCategoria(item.compra.categoria)
            InfoCompra(
                item.compra,
                Modifier.weight(1f).toggleable(
                    value = item.marcada,
                    role = Role.Checkbox,
                    onValueChange = { vm.alternarMarcada(item.id) },
                ),
            )
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ValorMonetario(item.compra.valor, cor = coresTema.texto)
                IconButton(
                    onClick = { vm.alternarMarcada(item.id) },
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = RotulosFatura.marcar(item.compra.descricao, item.compra.valor, item.marcada)
                    },
                ) {
                    Icon(
                        if (item.marcada) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                        contentDescription = null,
                        tint = if (item.marcada) coresTema.marca else coresTema.textoFraco,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
        if (item.desvinculada) {
            TextButton(
                onClick = { vm.revincular(item.id) },
                modifier = Modifier.padding(start = 34.dp).heightIn(min = 48.dp).semantics {
                    contentDescription = RotulosFatura.vincularDeNovo(item.compra.descricao, item.compra.valor)
                },
            ) {
                Text("Vincular de novo", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marcaTexto)
            }
        }
    }
}

/** Estorno ou encargo dentro da viagem, ou compra fora dela: só leitura. */
@Composable
private fun LinhaOutros(item: CompraConferencia, fora: Boolean = false) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .padding(horizontal = Espaco.g, vertical = Espaco.m)
            .alpha(if (fora) 0.55f else 1f),
    ) {
        IconeCategoria(item.compra.categoria)
        InfoCompra(item.compra, Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ValorMonetario(item.compra.valor, cor = coresTema.texto)
            if (item.compra.tipo != TipoCompraFatura.COMPRA) Selo(item.compra.tipo.rotulo, EstiloSelo.NEUTRO)
        }
    }
}

/** O selo do vínculo: "Revisar" vira "Confirmado" quando a pessoa confirma. */
@Composable
private fun SeloDoVinculo(item: CompraConferencia) {
    if (item.confirmada) {
        Selo(OpenFinanceMatchStatus.CONFIRMED.titulo, EstiloSelo.OK)
        return
    }
    val status = item.compra.match?.matchStatus ?: return
    when (status) {
        OpenFinanceMatchStatus.AUTO_MATCHED, OpenFinanceMatchStatus.CONFIRMED -> Selo(status.titulo, EstiloSelo.OK)
        OpenFinanceMatchStatus.REVIEW -> Selo(status.titulo, EstiloSelo.ALERTA)
        OpenFinanceMatchStatus.PENDENTE -> Selo(status.titulo, EstiloSelo.NEUTRO)
    }
}

// endregion
