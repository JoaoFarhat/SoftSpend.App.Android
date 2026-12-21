package br.com.softspend.app.scenes

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoFormulario
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.componentes.MenuDeMoedas
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.models.diaPorExtenso
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** Texto dos dias embaixo das datas (§7.3, item 3). */
internal fun textoDiasDaViagem(dias: Int): String = when {
    dias < 1 -> "A volta precisa ser no dia da ida ou depois"
    dias == 1 -> "1 dia"
    else -> "$dias dias, contando ida e volta"
}

/** Frase do diálogo "Encurtar a viagem?". */
internal fun textoEncurtar(gastos: Int): String =
    if (gastos == 1) "1 gasto de dia fora das novas datas será excluído."
    else "$gastos gastos de dias fora das novas datas serão excluídos."

/**
 * `NewCicloView.swift` do iOS (docs/telas-android.md §7.3): Nova viagem e
 * Editar viagem. Tela cheia sem a barra de abas; "Cancelar" (e o Voltar do
 * sistema) fecha sem perguntar. O estado inteiro é do [NovaViagemViewModel].
 */
@Composable
fun NewCicloView(vm: NovaViagemViewModel, aoVoltar: () -> Unit) {
    val estado by vm.estado.collectAsState()
    val foco = LocalFocusManager.current
    // Calendário aberto: "ida", "volta" ou nenhum (um por vez).
    var dataAberta by rememberSaveable { mutableStateOf<String?>(null) }
    val focoDestino = remember { FocusRequester() }
    val focoIda = remember { FocusRequester() }
    val focoVolta = remember { FocusRequester() }
    val focoTotal = remember { FocusRequester() }
    var totalFocado by remember { mutableStateOf(false) }
    var diariaFocada by remember { mutableStateOf(false) }

    // Salvou: o estado já foi zerado no ViewModel; a tela só fecha.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }

    // O foco vai ao campo do erro de validação (§8): o enum decide, não a frase.
    LaunchedEffect(estado.erroSalvar) {
        val alvo = when (estado.campoErro) {
            FormularioViagem.CampoErro.DESTINO -> focoDestino
            FormularioViagem.CampoErro.IDA -> focoIda
            FormularioViagem.CampoErro.VOLTA -> focoVolta
            FormularioViagem.CampoErro.TOTAL -> focoTotal
            null -> null
        }
        alvo?.let { runCatching { it.requestFocus() } }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .background(coresTema.fundo)
            .imePadding(),
    ) {
        BarraTopo(
            titulo = if (estado.editando) "Editar viagem" else "Nova viagem",
            aoCancelar = {
                foco.clearFocus()
                aoVoltar()
            },
        )

        val form = estado.formulario
        if (estado.leituraFalhou) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                FalhaDeLeitura(aoTentarDeNovo = { vm.tentarLerDeNovo() })
            }
        } else if (form == null) {
            // Editar: a viagem ainda não chegou do banco.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = coresTema.marca)
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.p),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Espaco.g + 10.dp)
                    .padding(top = Espaco.p, bottom = Espaco.g)
                    .larguraLegivel(),
            ) {
                CampoFormulario(rotulo = "Destino") {
                    BasicTextField(
                        value = form.destino,
                        onValueChange = { vm.mudarDestino(it) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 17.sp, color = coresTema.texto),
                        cursorBrush = SolidColor(coresTema.marcaTexto),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { runCatching { focoTotal.requestFocus() } }),
                        decorationBox = { campo ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (form.destino.isEmpty()) {
                                    Text("Cidade, UF", fontSize = 17.sp, color = coresTema.textoFraco)
                                }
                                campo()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .focusRequester(focoDestino)
                            .semantics { contentDescription = "Destino" },
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(Espaco.p), modifier = Modifier.fillMaxWidth()) {
                    BotaoData("Ida", form.ida, focoIda, Modifier.weight(1f)) {
                        foco.clearFocus()
                        dataAberta = if (dataAberta == "ida") null else "ida"
                    }
                    BotaoData("Volta", form.volta, focoVolta, Modifier.weight(1f)) {
                        foco.clearFocus()
                        dataAberta = if (dataAberta == "volta") null else "volta"
                    }
                }

                Text(
                    text = textoDiasDaViagem(form.dias),
                    fontSize = 15.sp,
                    color = if (form.dias < 1) coresTema.estouro else coresTema.textoFraco,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                )

                CampoValor(
                    rotulo = "Total da viagem",
                    rotuloAcessivel = "Total da viagem, em reais",
                    texto = form.totalTexto,
                    destaque = true,
                    destacado = totalFocado,
                    aoMudar = { vm.editarTotal(it) },
                    aoMudarFoco = { focado ->
                        if (totalFocado && !focado) vm.formatarCampos()
                        totalFocado = focado
                    },
                    campoModifier = Modifier.focusRequester(focoTotal),
                )

                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .clearAndSetSemantics { contentDescription = "Total e diária ligados: um calcula o outro" },
                ) {
                    Icon(Icons.Filled.SwapVert, contentDescription = null, tint = coresTema.textoFraco, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("um calcula o outro", fontSize = 15.sp, color = coresTema.textoFraco)
                }

                CampoValor(
                    rotulo = "Diária",
                    rotuloAcessivel = "Diária, em reais",
                    texto = form.diariaTexto,
                    destaque = false,
                    destacado = diariaFocada,
                    aoMudar = { vm.editarDiaria(it) },
                    aoMudarFoco = { focado ->
                        if (diariaFocada && !focado) vm.formatarCampos()
                        diariaFocada = focado
                    },
                )

                estado.textoSugestao?.let { texto ->
                    LinhaSugestaoDiaria(texto = texto, aoUsar = { vm.usarSugestao() })
                }

                CampoMoedaDaViagem(
                    moeda = form.moeda,
                    aoEscolher = {
                        foco.clearFocus()
                        vm.escolherMoeda(it)
                    },
                )

                estado.erroSalvar?.let { erro ->
                    Text(
                        text = erro,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = coresTema.estouro,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Espaco.p)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            dataAberta?.let { qual ->
                val ehIda = qual == "ida"
                SeletorDeData(
                    titulo = if (ehIda) "Ida" else "Volta",
                    selecionada = if (ehIda) form.ida else form.volta,
                    intervalo = if (ehIda) form.intervaloIda else form.intervaloVolta,
                    aoEscolher = { data ->
                        dataAberta = null
                        if (ehIda) vm.mudarIda(data) else vm.mudarVolta(data)
                    },
                    aoFechar = { dataAberta = null },
                )
            }
        }

        // Rodapé fixo: acima do teclado (`imePadding` da coluna).
        if (!estado.leituraFalhou) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(coresTema.fundo)
                    .padding(horizontal = Espaco.g + 2.dp, vertical = Espaco.p),
                contentAlignment = Alignment.Center,
            ) {
                BotaoPrincipalCarregando(
                    titulo = if (estado.editando) "Salvar alterações" else "Criar viagem",
                    carregando = estado.salvando,
                    onClick = {
                        foco.clearFocus()
                        vm.salvar()
                    },
                    enabled = !estado.salvando && estado.formulario != null,
                    modifier = Modifier.larguraLegivel(),
                )
            }
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })

    // Encurtar com gastos fora das novas datas: confirma antes de excluir.
    if (estado.gastosEmRisco > 0) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarEncurtar() },
                title = { Text("Encurtar a viagem?") },
                text = { Text(textoEncurtar(estado.gastosEmRisco)) },
                confirmButton = {
                    TextButton(onClick = { vm.confirmarEncurtar() }) {
                        Text("Salvar e excluir", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarEncurtar() }) {
                        Text("Cancelar")
                    }
                },
            )
        }
    }
}

/** Linha da sugestão de diária, só na criação e só com o campo vazio. */
@Composable
private fun LinhaSugestaoDiaria(texto: String, aoUsar: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
    ) {
        Text(
            text = texto,
            fontSize = 13.sp,
            color = coresTema.textoFraco,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = aoUsar,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics {
                    onClick(label = "Preenche a diária com a sugestão") {
                        aoUsar()
                        true
                    }
                },
        ) {
            Text("Usar", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.marca)
        }
    }
}

/** "Cancelar" com a seta à esquerda e o título pequeno no meio (cabeçalho). */
@Composable
private fun BarraTopo(titulo: String, aoCancelar: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(coresTema.fundo)
            .heightIn(min = 56.dp)
            .padding(horizontal = Espaco.p),
    ) {
        TextButton(
            onClick = aoCancelar,
            modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = null,
                tint = coresTema.marcaTexto,
            )
            Text("Cancelar", fontSize = 17.sp, color = coresTema.marcaTexto)
        }
        Text(
            text = titulo,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.texto,
            modifier = Modifier
                .align(Alignment.Center)
                .semantics { heading() },
        )
    }
}

/** Ida/Volta: "20/07" no campo; o TalkBack ouve "Ida, 20 de julho". Toque abre o calendário. */
@Composable
private fun BotaoData(
    rotulo: String,
    data: LocalDate,
    focoData: FocusRequester,
    modifier: Modifier = Modifier,
    aoTocar: () -> Unit,
) {
    CampoFormulario(
        rotulo = rotulo,
        modifier = modifier
            .focusRequester(focoData)
            .focusable()
            .clickable(onClickLabel = "escolher a data", role = Role.Button, onClick = aoTocar)
            .semantics(mergeDescendants = true) { contentDescription = "$rotulo, ${diaPorExtenso(data)}" },
    ) {
        Text(
            text = dataCurta(data),
            fontSize = 17.sp,
            color = coresTema.texto,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** O que o campo "Moeda da viagem" mostra: "Real (R$)", "Euro (€)". */
internal fun textoMoedaDaViagem(codigo: String): String =
    GastoEmMoeda.moeda(codigo)?.let { MoedaNaTela.rotulo(it) } ?: "Real (R$)"

/** Rótulo do TalkBack do campo "Moeda da viagem": "Moeda da viagem, Euro". */
internal fun rotuloMoedaDaViagem(codigo: String): String =
    "Moeda da viagem, ${GastoEmMoeda.moeda(codigo)?.nome ?: "Real"}"

/** Apoio embaixo do campo "Moeda da viagem". */
internal const val APOIO_MOEDA_DA_VIAGEM = "Vem marcada ao lançar um gasto. Total e diária ficam em reais."

/**
 * "Moeda da viagem" (padrão Real, o `campoMoeda` do iOS): só escolhe a moeda
 * que vem marcada ao lançar um gasto. Trocar não mexe nos gastos já lançados.
 */
@Composable
private fun CampoMoedaDaViagem(moeda: String, aoEscolher: (String) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            CampoFormulario(
                rotulo = "Moeda da viagem",
                modifier = Modifier
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "escolher a moeda que vem marcada ao lançar um gasto",
                    ) { aberto = true }
                    .semantics(mergeDescendants = true) { contentDescription = rotuloMoedaDaViagem(moeda) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clearAndSetSemantics { }) {
                    Text(textoMoedaDaViagem(moeda), fontSize = 17.sp, color = coresTema.texto, modifier = Modifier.weight(1f))
                    Icon(
                        Icons.Filled.UnfoldMore,
                        contentDescription = null,
                        tint = coresTema.textoFraco,
                        modifier = Modifier.padding(start = Espaco.p).size(18.dp),
                    )
                }
            }
            MenuDeMoedas(aberto = aberto, moedaAtual = moeda, aoEscolher = aoEscolher, aoFechar = { aberto = false })
        }
        Text(
            APOIO_MOEDA_DA_VIAGEM,
            fontSize = 13.sp,
            color = coresTema.textoFraco,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** Total/Diária: "R$" + o campo de texto com teclado decimal; borda da marca enquanto em edição. */
@Composable
private fun CampoValor(
    rotulo: String,
    rotuloAcessivel: String,
    texto: String,
    destaque: Boolean,
    destacado: Boolean,
    aoMudar: (String) -> Unit,
    aoMudarFoco: (Boolean) -> Unit,
    campoModifier: Modifier = Modifier,
) {
    val tamanho = if (destaque) 22.sp else 17.sp
    val peso = if (destaque) FontWeight.Bold else FontWeight.Normal
    CampoFormulario(rotulo = rotulo, destacado = destacado) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "R$",
                fontSize = tamanho,
                fontWeight = peso,
                color = coresTema.texto,
                modifier = Modifier.clearAndSetSemantics { },
            )
            BasicTextField(
                value = texto,
                onValueChange = aoMudar,
                singleLine = true,
                textStyle = TextStyle(fontSize = tamanho, fontWeight = peso, color = coresTema.texto),
                cursorBrush = SolidColor(coresTema.marcaTexto),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                decorationBox = { campo ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (texto.isEmpty()) {
                            Text("0,00", fontSize = tamanho, fontWeight = peso, color = coresTema.textoFraco)
                        }
                        campo()
                    }
                },
                modifier = campoModifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .onFocusChanged { aoMudarFoco(it.isFocused) }
                    .semantics { contentDescription = rotuloAcessivel },
            )
        }
    }
}

private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

private fun paraMillis(data: LocalDate): Long = data.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun paraData(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

/**
 * O `DatePicker` do Material 3 num diálogo (§11: no iOS é o calendário
 * gráfico inline), sempre em português e preso à janela do formulário
 * (`intervaloIda` / `intervaloVolta`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeletorDeData(
    titulo: String,
    selecionada: LocalDate,
    intervalo: ClosedRange<LocalDate>,
    aoEscolher: (LocalDate) -> Unit,
    aoFechar: () -> Unit,
) {
    val config = LocalConfiguration.current
    val emPortugues = remember(config) { Configuration(config).apply { setLocale(PT_BR) } }
    CompositionLocalProvider(LocalConfiguration provides emPortugues) {
        val selecionaveis = remember(intervalo) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = paraData(utcTimeMillis) in intervalo
                override fun isSelectableYear(year: Int): Boolean =
                    year in intervalo.start.year..intervalo.endInclusive.year
            }
        }
        val estadoData = rememberDatePickerState(
            initialSelectedDateMillis = paraMillis(selecionada),
            yearRange = intervalo.start.year..intervalo.endInclusive.year,
            selectableDates = selecionaveis,
        )
        val estadoJanela = rememberSaveableStateHolder()
        QuandoDestrancado {
            DatePickerDialog(
                onDismissRequest = aoFechar,
                confirmButton = {
                    TextButton(onClick = {
                        val escolhida = estadoData.selectedDateMillis
                        if (escolhida != null) aoEscolher(paraData(escolhida)) else aoFechar()
                    }) {
                        Text("OK", color = coresTema.marcaTexto)
                    }
                },
                dismissButton = {
                    TextButton(onClick = aoFechar) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            ) {
                estadoJanela.SaveableStateProvider("data") {
                    DatePicker(
                        state = estadoData,
                        showModeToggle = false,
                        title = {
                            Text(
                                titulo,
                                modifier = Modifier
                                    .padding(start = 24.dp, end = 12.dp, top = 16.dp)
                                    .semantics { heading() },
                            )
                        },
                    )
                }
            }
        }
    }
}
