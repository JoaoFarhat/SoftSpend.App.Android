package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.models.diaPorExtenso
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRLCurto
import kotlin.math.max

/** O que o TalkBack lê numa barra: "21 de julho, passou R$ 38" (`textoAcessivelBarra` do iOS). */
fun textoAcessivelBarra(dia: DiaResumo): String {
    val data = diaPorExtenso(dia.data)
    val prefixo = if (dia.ehHoje) "Hoje, $data" else data
    return when {
        dia.futuro -> "$prefixo, ainda não chegou"
        dia.estourou -> "$prefixo, passou ${formatarBRLCurto(dia.passou)}"
        else -> "$prefixo, gastou ${formatarBRLCurto(dia.gasto)}"
    }
}

private val espacamentoBarras = 6.dp
private val larguraToqueBarras = 48.dp

internal fun barrasCabemSemRolar(largura: Dp, quantidade: Int): Boolean {
    if (quantidade <= 0) return true
    val larguraMinima = larguraToqueBarras * quantidade + espacamentoBarras * (quantidade - 1)
    return largura >= larguraMinima
}

/**
 * Uma barra por dia da viagem; altura = gasto / diária (teto em 125%).
 * Hoje em `marca`, dia que passou em `estouro`, normal em `barraDia`,
 * futuro tracejado (`BarrasPorDia` do iOS).
 */
@Composable
fun BarrasPorDia(dias: List<DiaResumo>, aoTocar: (DiaResumo) -> Unit, modifier: Modifier = Modifier) {
    if (dias.isEmpty()) return

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (barrasCabemSemRolar(maxWidth, dias.size)) {
            Row(horizontalArrangement = Arrangement.spacedBy(espacamentoBarras), verticalAlignment = Alignment.Bottom) {
                for (dia in dias) {
                    ColunaDia(dia, aoTocar, modifier = Modifier.weight(1f))
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(espacamentoBarras),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                for (dia in dias) {
                    ColunaDia(dia, aoTocar, modifier = Modifier.width(larguraToqueBarras))
                }
            }
        }
    }
}

@Composable
private fun ColunaDia(dia: DiaResumo, aoTocar: (DiaResumo) -> Unit, modifier: Modifier = Modifier) {
    val alturaDiaria = (50 * LocalDensity.current.fontScale).dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .semantics {
                contentDescription = textoAcessivelBarra(dia)
            }
            .clickable(onClickLabel = "Ver o total do dia", role = Role.Button) { aoTocar(dia) }
            .heightIn(min = 48.dp),
    ) {
        Box(contentAlignment = Alignment.BottomCenter, modifier = Modifier.height(alturaDiaria * 1.25f).fillMaxWidth()) {
            val forma = RoundedCornerShape(4.dp)
            if (dia.futuro) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(alturaDiaria * 0.9f)
                        .tracejado(cor = coresTema.barraDia, raio = 4.dp),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(max(alturaDiaria.value * dia.proporcao.toFloat(), 3f).dp)
                        .clip(forma)
                        .background(
                            when {
                                dia.ehHoje -> coresTema.marca
                                dia.estourou -> coresTema.estouro
                                else -> coresTema.barraDia
                            },
                        ),
                )
            }
        }
        Text(
            text = "${dia.data.dayOfMonth}",
            fontSize = 11.sp,
            fontWeight = if (dia.ehHoje) FontWeight.Bold else FontWeight.Normal,
            color = when {
                dia.ehHoje -> coresTema.marcaTexto
                dia.estourou && !dia.futuro -> coresTema.estouro
                else -> coresTema.textoFraco
            },
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** O contorno tracejado da barra futura (o `dash` do iOS). */
private fun Modifier.tracejado(cor: androidx.compose.ui.graphics.Color, raio: androidx.compose.ui.unit.Dp): Modifier =
    drawBehind {
        drawRoundRect(
            color = cor,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(raio.toPx()),
            style = Stroke(
                width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
            ),
        )
    }
