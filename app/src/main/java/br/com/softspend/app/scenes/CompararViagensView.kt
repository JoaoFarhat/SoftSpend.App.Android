package br.com.softspend.app.scenes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.cor
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.viewmodels.ComparacaoViagensViewModel
import br.com.softspend.app.viewmodels.EstadoComparacaoViagens
import br.com.softspend.app.viewmodels.ModeloComparacaoViagens
import br.com.softspend.app.viewmodels.ViagemNaComparacao
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/** Altura do gráfico (barras + rótulos), a mesma do iOS. */
private val ALTURA_GRAFICO = 240.dp

/** Largura mínima de cada viagem no gráfico; passou da tela, rola na horizontal. */
private val LARGURA_POR_VIAGEM = 76.dp

/** Etiqueta de teste do gráfico (que não aparece para o TalkBack). */
internal const val TAG_GRAFICO_COMPARACAO = "grafico_comparacao"

/** A partir de 150% o total não cabe ao lado do título: os dois passam para coluna. */
internal fun empilharLinhaComparacao(fontScale: Float): Boolean = fontScale >= 1.5f

/**
 * "Comparar viagens" (`Scenes/CompararViagensView.swift` do iOS;
 * docs/telas-dividir-e-comparar.md §2.1): barras empilhadas por categoria,
 * tabela com total, média e dias acima da diária, e destaque da viagem tocada.
 * Só lê o que já está no aparelho ([ComparacaoViagensViewModel]); nada de
 * rede e nenhum título ou valor em log.
 */
@Composable
fun CompararViagensView(vm: ComparacaoViagensViewModel, aoVoltar: () -> Unit) {
    val estado by vm.estado.collectAsState()
    val selecionada by vm.selecionada.collectAsState()
    // Nova a cada troca de destaque: gráfico e tabela redesenham com a regra do ViewModel.
    val opacidade: (UUID) -> Float = remember(selecionada) { { id: UUID -> vm.opacidade(id) } }

    Column(modifier = Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Comparar viagens", aoVoltar = aoVoltar)

        when (val atual = estado) {
            EstadoComparacaoViagens.Carregando ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = coresTema.marca)
                }
            is EstadoComparacaoViagens.Erro ->
                Rolavel { ErroDaLeitura(atual.mensagem, aoTentarDeNovo = { vm.tentarDeNovo() }) }
            is EstadoComparacaoViagens.Pronto ->
                Rolavel {
                    if (atual.modelo.comparavel) {
                        Conteudo(
                            modelo = atual.modelo,
                            selecionada = selecionada,
                            opacidade = opacidade,
                            aoTocar = { vm.alternarSelecao(it) },
                        )
                    } else {
                        Vazio(aoVerViagens = aoVoltar)
                    }
                }
        }
    }
}

/** A coluna rolável dos estados, com as margens do iOS. */
@Composable
private fun Rolavel(conteudo: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.g),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Espaco.g + 2.dp, vertical = Espaco.g),
    ) {
        conteudo()
    }
}

@Composable
private fun ErroDaLeitura(mensagem: String, aoTentarDeNovo: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .padding(top = 28.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.alertaFundo)
            .padding(Espaco.g),
    ) {
        Text(mensagem, fontSize = 17.sp, color = coresTema.alertaTexto)
        BotaoSecundario(titulo = "Tentar de novo", onClick = aoTentarDeNovo)
    }
}

@Composable
private fun Vazio(aoVerViagens: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .padding(top = 28.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(Espaco.g),
    ) {
        Text(
            "Compare suas viagens",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            "Encerre pelo menos 2 viagens com gastos para ver uma ao lado da outra.",
            fontSize = 17.sp,
            color = coresTema.textoFraco,
        )
        BotaoPrincipal("Ver viagens", onClick = aoVerViagens)
    }
}

@Composable
private fun Conteudo(
    modelo: ModeloComparacaoViagens,
    selecionada: UUID?,
    opacidade: (UUID) -> Float,
    aoTocar: (UUID) -> Unit,
) {
    modelo.avisoIncompletas?.let { aviso ->
        Text(
            aviso,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.alertaTexto,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Raio.lista))
                .background(coresTema.alertaFundo)
                .padding(horizontal = Espaco.g, vertical = 14.dp),
        )
    }
    modelo.viagem(selecionada)?.takeIf { it.textoPorcentagens.isNotEmpty() }?.let { viagem ->
        Text(
            viagem.textoPorcentagens,
            fontSize = 15.sp,
            color = coresTema.texto,
            modifier = Modifier
                .padding(horizontal = Espaco.p)
                .semantics {
                    contentDescription = "Divisão de ${viagem.tituloCurto}: ${viagem.textoPorcentagens}"
                    liveRegion = LiveRegionMode.Polite
                },
        )
    }
    GraficoComparacao(modelo.viagens, opacidade, aoTocar)
    Tabela(modelo.viagens, selecionada, opacidade, aoTocar)
}

/**
 * Uma barra empilhada por viagem, na ordem da lista (a mais recente à
 * esquerda); segmentos com a cor da categoria e altura proporcional ao maior
 * total. A proporção é calculada em [BigDecimal]; `Float` só no desenho.
 * O gráfico não é lido pelo TalkBack: a tabela lê cada viagem inteira.
 */
@Composable
private fun GraficoComparacao(
    viagens: List<ViagemNaComparacao>,
    opacidade: (UUID) -> Float,
    aoTocar: (UUID) -> Unit,
) {
    if (viagens.isEmpty()) return
    val cores: Map<Categoria, Color> = Categoria.entries.associateWith { it.cor }
    val maior = viagens.maxOf { it.gastoTotal }
    // Fração de cada segmento sobre o maior total, ainda em BigDecimal.
    val fracoes: List<List<Pair<Categoria, Float>>> = viagens.map { viagem ->
        viagem.segmentos.map { segmento ->
            val fracao = if (maior.signum() > 0) {
                segmento.valor.divide(maior, 6, RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }
            segmento.categoria to fracao.toFloat()
        }
    }
    val alfas = viagens.map { opacidade(it.id) }
    val ids = viagens.map { it.id }
    val tocar by rememberUpdatedState(aoTocar)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            // A etiqueta fica por fora da limpeza: só os testes a enxergam.
            .testTag(TAG_GRAFICO_COMPARACAO)
            .clearAndSetSemantics {},
    ) {
        val largura = maxOf(maxWidth, LARGURA_POR_VIAGEM * viagens.size)
        val larguraDaViagem = largura / viagens.size
        val rolagem = rememberScrollState()
        Box(if (largura > maxWidth) Modifier.horizontalScroll(rolagem) else Modifier) {
            Column(
                modifier = Modifier
                    .width(largura)
                    .height(ALTURA_GRAFICO)
                    .pointerInput(ids) {
                        detectTapGestures { toque ->
                            val indice = (toque.x / size.width * ids.size).toInt().coerceIn(0, ids.lastIndex)
                            tocar(ids[indice])
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxWidth().weight(1f).padding(top = Espaco.p)) {
                    val faixa = size.width / ids.size
                    val larguraBarra = minOf(faixa * 0.55f, 44.dp.toPx())
                    fracoes.forEachIndexed { i, segmentos ->
                        val x = faixa * i + (faixa - larguraBarra) / 2f
                        var base = size.height
                        for ((categoria, fracao) in segmentos) {
                            val altura = size.height * fracao
                            if (altura <= 0f) continue
                            drawRect(
                                color = cores.getValue(categoria),
                                topLeft = Offset(x, base - altura),
                                size = Size(larguraBarra, altura),
                                alpha = alfas[i],
                            )
                            base -= altura
                        }
                    }
                }
                Row(Modifier.padding(top = 6.dp)) {
                    for (viagem in viagens) {
                        Text(
                            viagem.tituloCurto,
                            fontSize = 12.sp,
                            color = coresTema.textoFraco,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(larguraDaViagem).padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Tabela(
    viagens: List<ViagemNaComparacao>,
    selecionada: UUID?,
    opacidade: (UUID) -> Float,
    aoTocar: (UUID) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie),
    ) {
        viagens.forEachIndexed { i, viagem ->
            if (i > 0) {
                Box(
                    Modifier
                        .padding(start = Espaco.g)
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(coresTema.borda),
                )
            }
            LinhaDaComparacao(
                viagem = viagem,
                destacada = selecionada == viagem.id,
                opacidade = opacidade(viagem.id),
                aoTocar = { aoTocar(viagem.id) },
            )
        }
    }
}

/** O título da viagem na tabela, com reticências só depois da segunda linha. */
@Composable
private fun TituloDaLinha(titulo: String, modifier: Modifier = Modifier) {
    Text(
        titulo,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        color = coresTema.texto,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Título e total lado a lado com a letra normal; a partir de 150%, em coluna
 * para o título caber inteiro e o total ficar alinhado à esquerda.
 */
@Composable
private fun TituloETotalDaLinha(viagem: ViagemNaComparacao) {
    if (empilharLinhaComparacao(LocalDensity.current.fontScale)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.Start,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TituloDaLinha(viagem.titulo)
            Text(formatarBRL(viagem.gastoTotal), fontSize = 17.sp, color = coresTema.texto)
        }
    } else {
        Row(verticalAlignment = Alignment.Top) {
            TituloDaLinha(viagem.titulo, Modifier.weight(1f))
            Spacer(Modifier.width(Espaco.p))
            Text(formatarBRL(viagem.gastoTotal), fontSize = 17.sp, color = coresTema.texto)
        }
    }
}

/** Uma viagem na tabela: lida pelo TalkBack como uma frase só ([ViagemNaComparacao.descricaoAcessivel]). */
@Composable
private fun LinhaDaComparacao(
    viagem: ViagemNaComparacao,
    destacada: Boolean,
    opacidade: Float,
    aoTocar: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(opacidade)
            .clickable(onClickLabel = "Mostra a divisão por categoria", role = Role.Button, onClick = aoTocar)
            .clearAndSetSemantics {
                contentDescription = viagem.descricaoAcessivel
                selected = destacada
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        TituloETotalDaLinha(viagem)
        Row(verticalAlignment = Alignment.Top) {
            Text(viagem.textoDias, fontSize = 15.sp, color = coresTema.textoFraco)
            Spacer(Modifier.width(Espaco.p))
            // Com a fonte grande a média quebra a linha em vez de cortar.
            Text(
                "Média ${formatarBRL(viagem.mediaPorDia)} por dia",
                fontSize = 15.sp,
                color = coresTema.textoFraco,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            viagem.textoDiasAcima,
            fontSize = 15.sp,
            color = if (viagem.diasAcimaDaDiaria > 0) coresTema.estouro else coresTema.textoFraco,
        )
    }
}
