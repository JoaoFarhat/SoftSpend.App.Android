package br.com.softspend.app.scenes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.CampoFormulario
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.MenuDeMoedas
import br.com.softspend.app.componentes.cor
import br.com.softspend.app.componentes.icone
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.FaixaDiaria
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.models.diaComSemana
import br.com.softspend.app.models.diaPorExtenso
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.viewmodels.EstadoLancarGasto
import br.com.softspend.app.viewmodels.EtapaLancar
import br.com.softspend.app.viewmodels.LancarGastoViewModel

/**
 * Status do cabeçalho (o `textoStatus` do iOS, docs/comprovante-android.md
 * §8.3), nessa ordem: lendo, lido, editar, comprovante anexado, novo. O aviso
 * de para onde a foto vai aparece em **toda** leitura.
 */
internal fun textoStatusLancar(estado: EstadoLancarGasto): String = when {
    estado.lendo -> "Lendo o comprovante com IA"
    estado.rascunho.leuComprovante -> "Lido do comprovante. Confira."
    estado.editando -> "Editar gasto"
    estado.temComprovante -> "Comprovante anexado"
    else -> "Novo gasto"
}

/** Rótulo da miniatura para o TalkBack. */
internal fun rotuloMiniatura(estado: EstadoLancarGasto): String =
    if (estado.temComprovante) "Comprovante anexado. Trocar ou remover" else "Adicionar comprovante"

/** Rótulo do TalkBack do campo "Data": "Data, 23 de julho" (sem dia: "Data, não escolhida"). */
internal fun rotuloCampoData(estado: EstadoLancarGasto): String =
    "Data, ${estado.diaEscolhido?.let { diaPorExtenso(it.data) } ?: "não escolhida"}"

/** A moeda do rascunho na lista do [GastoEmMoeda] (Real quando fora dela). */
private fun moedaDoRascunho(estado: EstadoLancarGasto): GastoEmMoeda.Moeda? = GastoEmMoeda.moeda(estado.rascunho.moeda)

/** Rótulo do TalkBack do valor: "Valor em reais" / "Valor em euro". */
internal fun rotuloCampoValor(estado: EstadoLancarGasto): String =
    if (estado.rascunho.emReais) "Valor em reais" else "Valor em ${moedaDoRascunho(estado)?.nome?.lowercase() ?: "reais"}"

/** Rótulo do TalkBack do seletor de moeda: "Moeda, Euro". */
internal fun rotuloSeletorMoeda(estado: EstadoLancarGasto): String = "Moeda, ${moedaDoRascunho(estado)?.nome ?: "Real"}"

/** Rótulo do TalkBack do campo da cotação: "Cotação, reais por 1 euro". */
internal fun rotuloCampoCotacao(estado: EstadoLancarGasto): String =
    "Cotação, reais por 1 ${moedaDoRascunho(estado)?.nome?.lowercase() ?: "unidade"}"

/** "· = R$ 77,63" ao lado da cotação; `null` sem cotação válida. */
internal fun textoConvertido(estado: EstadoLancarGasto): String? =
    if (estado.rascunho.cotacao != null) "· = ${formatarBRL(estado.rascunho.valor)}" else null

/**
 * O apoio embaixo da cotação (o `textoApoioCotacao` do iOS): buscando,
 * faltando, a última usada ou o aviso de que a cotação não tem IOF.
 */
internal fun textoApoioCotacao(estado: EstadoLancarGasto): String {
    val r = estado.rascunho
    if (estado.buscandoCotacao && r.cotacaoTexto.isEmpty()) {
        return "Buscando a cotação do dia."
    }
    if (r.faltaCotacao) return "Digite a cotação (reais por 1 ${moedaDoRascunho(estado)?.simbolo.orEmpty()}) para salvar."
    return when (val origem = r.origemCotacao) {
        is RascunhoGasto.OrigemCotacao.BancoCentral -> MoedaNaTela.textoAvisoPtax(origem.data)
        RascunhoGasto.OrigemCotacao.UltimaUsada -> "Última cotação que você usou nesta moeda; ajuste se quiser."
        RascunhoGasto.OrigemCotacao.Digitada, RascunhoGasto.OrigemCotacao.Guardada, null -> ""
    }
}

/** A câmera de verdade (CameraX); os testes trocam por uma falsa. */
typealias TelaDaCamera = @Composable (aoFechar: () -> Unit, aoEscolher: (ResultadoComprovante) -> Unit) -> Unit

/**
 * `LancarGastoView` do iOS (docs/comprovante-android.md §8.2): consentimento
 * (só na primeira vez) → câmera → confirmar. O "+" e "Lançar sem foto" abrem
 * direto no confirmar. A câmera é sempre escura; as outras etapas seguem o
 * tema do app. O Voltar do sistema faz o mesmo que o botão de voltar da etapa.
 */
@Composable
fun LancarGastoView(
    vm: LancarGastoViewModel,
    aoVoltar: () -> Unit,
    camera: TelaDaCamera = { aoFechar, aoEscolher -> CameraDoLancar(aoFechar, aoEscolher) },
) {
    val estado by vm.estado.collectAsState()
    val fecharCamera = { if (vm.fecharCamera()) aoVoltar() }
    val voltarDoConfirmar = { if (vm.voltarDoConfirmar()) aoVoltar() }

    when (estado.etapa) {
        EtapaLancar.CONSENTIMENTO -> {
            BackHandler(onBack = aoVoltar)
            ConsentimentoLeituraView(aoResponder = { vm.responderConsentimento(it) })
        }
        EtapaLancar.CAMERA -> {
            BackHandler(onBack = fecharCamera)
            SoftSpendTema(escuro = true) {
                camera(fecharCamera) { vm.receberDaCamera(it) }
            }
        }
        EtapaLancar.CONFIRMAR -> {
            BackHandler(enabled = estado.comFoto, onBack = voltarDoConfirmar)
            ConfirmarGastoView(
                vm = vm,
                rotuloVoltar = if (estado.comFoto) "Refazer foto" else "Cancelar",
                aoVoltar = voltarDoConfirmar,
                aoConcluir = aoVoltar,
            )
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/**
 * `ConfirmarGastoView.swift` do iOS (docs/telas-android.md §7.5 e
 * docs/comprovante-android.md §8.3): lançar e editar gasto, com a miniatura
 * do comprovante e o status da leitura. Tela cheia sem a barra de abas;
 * "Cancelar" (e o Voltar do sistema) fecha sem perguntar. O estado inteiro é
 * do [LancarGastoViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmarGastoView(
    vm: LancarGastoViewModel,
    rotuloVoltar: String,
    aoVoltar: () -> Unit,
    aoConcluir: () -> Unit = aoVoltar,
) {
    val estado by vm.estado.collectAsState()
    val foco = LocalFocusManager.current
    val rascunho = estado.rascunho
    var adicionando by remember { mutableStateOf(false) }
    var opcoes by remember { mutableStateOf(false) }
    val seletores = rememberSeletoresDeComprovante { vm.anexarPeloConfirmar(it) }

    // Salvou: o estado já foi zerado no ViewModel; a tela só fecha.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoConcluir() }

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
            estado.leituraFalhou -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                ErroDeLeituraLancar(aoTentarDeNovo = { vm.tentarLerDeNovo() })
            }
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
                Cabecalho(
                    estado,
                    aoMudarValor = { vm.mudarValor(it) },
                    aoTrocarMoeda = { vm.trocarMoeda(it) },
                    aoTocarMiniatura = {
                        foco.clearFocus()
                        if (estado.temComprovante) opcoes = true else adicionando = true
                    },
                )

                if (!rascunho.emReais) LinhaCotacao(estado, aoMudar = { vm.mudarCotacao(it) })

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

                CampoQuemPagou(estado, aoEscolher = { vm.escolherQuemPagou(it) })

                estado.faixa?.let { FaixaSobra(it) }
            }
        }

        // Rodapé fixo, acima do teclado (`imePadding` da coluna).
        if (!estado.carregando && !estado.leituraFalhou && !estado.gastoNaoEncontrado) {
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
                    enabled = estado.podeSalvar,
                    modifier = Modifier.larguraLegivel(),
                )
            }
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
    // A foto anexada aqui num gasto novo, antes de a pessoa responder sobre a
    // leitura: a pergunta em folha. Fechar sem responder anexa sem ler.
    if (estado.perguntandoConsentimento) {
        val estadoFolha = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val estadoRolagem = rememberScrollState()
        QuandoDestrancado {
            ModalBottomSheet(
                onDismissRequest = { vm.consentimentoSemResposta() },
                sheetState = estadoFolha,
                containerColor = coresTema.fundo,
            ) {
                ConsentimentoLeituraView(
                    aoResponder = { vm.responderConsentimento(it) },
                    estadoRolagem = estadoRolagem,
                )
            }
        }
    }
}

/** O erro da primeira leitura, no lugar do formulário que ainda não pôde iniciar. */
@Composable
private fun ErroDeLeituraLancar(aoTentarDeNovo: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .padding(horizontal = Espaco.g + 2.dp)
            .larguraLegivel()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.alertaFundo)
            .padding(Espaco.g),
    ) {
        Text("Não foi possível ler suas viagens agora.", fontSize = 17.sp, color = coresTema.alertaTexto)
        BotaoSecundario(titulo = "Tentar de novo", onClick = aoTentarDeNovo)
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

/** Acima disto o símbolo grande da moeda e o valor não cabem lado a lado: passam para coluna. */
private const val ESCALA_VALOR_EM_COLUNA = 1.3f

/** Miniatura do comprovante, o status (com a leitura) e o valor grande com o seletor de moeda. */
@Composable
private fun Cabecalho(
    estado: EstadoLancarGasto,
    aoMudarValor: (String) -> Unit,
    aoTrocarMoeda: (String) -> Unit,
    aoTocarMiniatura: () -> Unit,
) {
    val escala = LocalDensity.current.fontScale
    val tamanhoValor = 38.sp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier.fillMaxWidth().padding(top = Espaco.p),
    ) {
        Miniatura(estado, aoTocar = aoTocarMiniatura)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Região ao vivo (educada): o TalkBack anuncia "Lendo…" e "Lido do comprovante. Confira.".
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                if (estado.lendo) {
                    CircularProgressIndicator(
                        color = coresTema.textoFraco,
                        strokeWidth = 1.5.dp,
                        modifier = Modifier.size(12.dp),
                    )
                }
                Text(textoStatusLancar(estado), fontSize = 15.sp, color = coresTema.textoFraco)
            }
            val estilo = TextStyle(fontSize = tamanhoValor, fontWeight = FontWeight.Bold, color = coresTema.texto)
            if (escala > ESCALA_VALOR_EM_COLUNA) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                    SeletorMoeda(estado, estilo, aoTrocarMoeda)
                    CampoValor(estado, estilo, aoMudarValor, modifier = Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SeletorMoeda(estado, estilo, aoTrocarMoeda)
                    CampoValor(estado, estilo, aoMudarValor, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** O valor grande editável do cabeçalho. */
@Composable
private fun CampoValor(
    estado: EstadoLancarGasto,
    estilo: TextStyle,
    aoMudarValor: (String) -> Unit,
    modifier: Modifier,
) {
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
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = rotuloCampoValor(estado) },
    )
}

/**
 * O símbolo da moeda com o menu das moedas (vem marcada a da viagem; o Real
 * fica sempre no topo). O TalkBack ouve "Moeda, Euro" e "lançar em outra moeda".
 */
@Composable
private fun SeletorMoeda(estado: EstadoLancarGasto, estilo: TextStyle, aoTrocar: (String) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    val rotulo = rotuloSeletorMoeda(estado)
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "lançar em outra moeda", enabled = !estado.rascunho.salvando) {
                    aberto = true
                }
                .semantics(mergeDescendants = true) { contentDescription = rotulo },
        ) {
            Text(
                moedaDoRascunho(estado)?.simbolo ?: "R$",
                style = estilo,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { },
            )
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = coresTema.textoFraco,
                modifier = Modifier.size(18.dp),
            )
        }
        MenuDeMoedas(aberto = aberto, moedaAtual = estado.rascunho.moeda, aoEscolher = aoTrocar, aoFechar = { aberto = false })
    }
}

/**
 * "Cotação 6,21 · = R$ 77,63" (a `linhaCotacao` do iOS): a cotação é
 * editável com um toque; abaixo, o aviso de que ela não tem IOF. A busca
 * nunca mostra erro: sem sugestão, o campo fica vazio e o Salvar espera.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinhaCotacao(estado: EstadoLancarGasto, aoMudar: (String) -> Unit) {
    val estilo = TextStyle(fontSize = 17.sp, color = coresTema.marcaTexto)
    val r = estado.rascunho
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Cotação", fontSize = 17.sp, color = coresTema.textoFraco, modifier = Modifier.clearAndSetSemantics { })
            BasicTextField(
                value = r.cotacaoTexto,
                onValueChange = aoMudar,
                singleLine = true,
                textStyle = estilo,
                cursorBrush = SolidColor(coresTema.marcaTexto),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                decorationBox = { campo ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (r.cotacaoTexto.isEmpty()) {
                            Text("0,00", style = estilo.copy(color = coresTema.textoFraco), maxLines = 1)
                        }
                        campo()
                    }
                },
                modifier = Modifier
                    .widthIn(min = 64.dp, max = 160.dp)
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = rotuloCampoCotacao(estado) },
            )
            if (estado.buscandoCotacao) {
                CircularProgressIndicator(
                    color = coresTema.textoFraco,
                    strokeWidth = 1.5.dp,
                    modifier = Modifier.size(12.dp),
                )
            }
            textoConvertido(estado)?.let {
                Text(it, fontSize = 17.sp, color = coresTema.texto)
            }
        }
        // Região ao vivo (educada): "Buscando…", "PTAX de…", "Digite a cotação…" e "Última cotação…" são anunciados.
        val apoio = textoApoioCotacao(estado)
        if (apoio.isNotEmpty()) {
            Text(
                apoio,
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.fillMaxWidth().semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = apoio
                },
            )
        }
    }
}

/**
 * A miniatura 52 × 68 dp à esquerda do valor: a foto, o "doc" do PDF, a nota
 * salva no aparelho ou a foto do servidor (baixada pela `baixarMiniatura`), ou
 * a câmera vazia. Toque: "Adicionar comprovante" ou, com nota, "Trocar/Remover".
 */
@Composable
private fun Miniatura(estado: EstadoLancarGasto, aoTocar: () -> Unit) {
    val escala = LocalDensity.current.fontScale
    val largura = (52 * escala).dp
    val forma = RoundedCornerShape(Raio.selo)
    val imagem = estado.miniatura
    val rotulo = rotuloMiniatura(estado)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(largura)
            .heightIn(min = largura * 1.3f)
            .clip(forma)
            .background(if (estado.temComprovante) coresTema.superficie2 else coresTema.superficie)
            .border(0.5.dp, coresTema.borda, forma)
            .clickable(role = Role.Button, onClick = aoTocar)
            .semantics { contentDescription = rotulo },
    ) {
        when {
            imagem != null -> {
                val bitmap = remember(imagem) { imagem.asImageBitmap() }
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
            estado.comprovanteEhPdf -> Icon(Icons.Filled.Description, contentDescription = null, tint = coresTema.textoFraco)
            estado.temComprovante -> Icon(Icons.Outlined.Photo, contentDescription = null, tint = coresTema.textoFraco)
            else -> Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = coresTema.textoFraco)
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
        QuandoDestrancado {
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

/**
 * "Quem pagou": menu com "Não informado" (o padrão) e as três marcas; a
 * escolhida tem check. Embaixo, o texto de ajuda do iPhone. Ao editar, abre
 * na marca gravada.
 */
@Composable
private fun CampoQuemPagou(estado: EstadoLancarGasto, aoEscolher: (QuemPagou?) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    val forma = RoundedCornerShape(Raio.lista)
    val escolhida = estado.rascunho.quemPagou
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(forma)
                    .background(coresTema.superficie)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "escolher quem pagou",
                        enabled = !estado.rascunho.salvando,
                    ) { aberto = true }
                    .semantics(mergeDescendants = true) { contentDescription = rotuloCampoQuemPagou(escolhida) }
                    .padding(horizontal = Espaco.g, vertical = Espaco.m),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                    Text("Quem pagou", fontSize = 17.sp, color = coresTema.textoFraco)
                    Spacer(Modifier.weight(1f).width(Espaco.p))
                    Text(rotuloQuemPagou(escolhida), fontSize = 17.sp, color = coresTema.texto)
                    Icon(
                        Icons.Filled.UnfoldMore,
                        contentDescription = null,
                        tint = coresTema.textoFraco,
                        modifier = Modifier.padding(start = Espaco.p).size(18.dp),
                    )
                }
            }
            QuandoDestrancado {
                DropdownMenu(expanded = aberto, onDismissRequest = { aberto = false }) {
                    for (opcao in OPCOES_QUEM_PAGOU) {
                        val marcada = opcao == escolhida
                        DropdownMenuItem(
                            text = { Text(rotuloQuemPagou(opcao)) },
                            trailingIcon = if (marcada) {
                                { Icon(Icons.Filled.Check, contentDescription = null) }
                            } else {
                                null
                            },
                            onClick = {
                                aberto = false
                                aoEscolher(opcao)
                            },
                            modifier = Modifier.semantics { selected = marcada },
                        )
                    }
                }
            }
        }
        Text(AJUDA_QUEM_PAGOU, fontSize = 13.sp, color = coresTema.textoFraco, modifier = Modifier.fillMaxWidth())
    }
}

/** As opções do seletor "Quem pagou", nessa ordem; `null` = "Não informado". */
internal val OPCOES_QUEM_PAGOU: List<QuemPagou?> = listOf(null) + QuemPagou.entries

/** O texto de ajuda embaixo do seletor (letra por letra igual ao do iPhone). */
internal const val AJUDA_QUEM_PAGOU = "Só o que você pagou do próprio bolso entra no total a reembolsar."

/** "Do próprio bolso" / "Não informado". */
internal fun rotuloQuemPagou(quemPagou: QuemPagou?): String = quemPagou?.rotulo ?: "Não informado"

/** Rótulo do TalkBack do seletor: "Quem pagou, Cartão da empresa". */
internal fun rotuloCampoQuemPagou(quemPagou: QuemPagou?): String = "Quem pagou, ${rotuloQuemPagou(quemPagou)}"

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
