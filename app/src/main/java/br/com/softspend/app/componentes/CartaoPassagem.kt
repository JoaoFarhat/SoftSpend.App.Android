package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.DiaResumo
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.codigoCidade
import br.com.softspend.app.models.frasePrevisao
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.Tipografia
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto

/**
 * A passagem: o único objeto marcado da tela (raio 20, recortes, picote) —
 * `CartaoPassagem` do iOS, §7.1.1. Sem origem (o app ainda não guarda):
 * lado único "Para {cidade}" + o código de 3 letras do destino.
 */
@Composable
fun CartaoPassagem(
    resumo: ResumoViagem,
    destino: String,
    periodo: String,
    modifier: Modifier = Modifier,
    origem: String? = null,
    aoTocarDia: (DiaResumo) -> Unit = {},
) {
    val escala = LocalDensity.current.fontScale
    val tamanhoCodigo = 30.sp
    val tamanhoDestaque = 38.sp
    val alturaCodigo = (30 * escala).dp
    val recorte = 20.dp

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(Raio.passagem))
            .background(coresTema.superficie),
    ) {
        // Rota
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Espaco.g)
                .padding(top = Espaco.g)
                .semantics(mergeDescendants = true) {
                    contentDescription = if (origem != null) {
                        "De ${nomeCidade(origem)} para ${nomeCidade(destino)}"
                    } else {
                        "Para ${nomeCidade(destino)}"
                    }
                },
        ) {
            if (origem != null) {
                LadoPassagem(nomeCidade(origem), codigoCidade(origem), alinhadoAEsquerda = true, tamanhoCodigo = tamanhoCodigo)
                Spacer(Modifier.weight(1f))
                Icon(Icons.Filled.Flight, null, tint = coresTema.marca, modifier = Modifier.size((18 * escala).dp).padding(bottom = alturaCodigo * 0.45f))
                Spacer(Modifier.weight(1f))
                LadoPassagem(nomeCidade(destino), codigoCidade(destino), alinhadoAEsquerda = false, tamanhoCodigo = tamanhoCodigo)
            } else {
                LadoPassagem("Para ${nomeCidade(destino)}", codigoCidade(destino), alinhadoAEsquerda = true, tamanhoCodigo = tamanhoCodigo)
                Icon(Icons.Filled.Flight, null, tint = coresTema.marca, modifier = Modifier.size((18 * escala).dp).padding(bottom = alturaCodigo * 0.12f, start = Espaco.m))
                Spacer(Modifier.weight(1f))
            }
        }

        // Linha do período
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Espaco.g)
                .padding(top = 6.dp, bottom = Espaco.m)
                .semantics(mergeDescendants = true) {},
        ) {
            Text(periodo, fontSize = 15.sp, color = coresTema.textoFraco, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(textoDias(resumo), fontSize = 15.sp, color = coresTema.textoFraco, maxLines = 1)
        }

        // Picote
        Box(modifier = Modifier.fillMaxWidth().height(recorte).semantics { contentDescription = "" }) {
            val borda = coresTema.borda
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.Center)
                    .padding(horizontal = recorte / 2 + 6.dp)
                    .drawBehind {
                        drawLine(
                            color = borda,
                            start = Offset(0f, size.height / 2),
                            end = Offset(size.width, size.height / 2),
                            strokeWidth = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 5.dp.toPx())),
                        )
                    },
            )
            Box(Modifier.size(recorte).align(Alignment.CenterStart).offset(x = -recorte / 2).clip(CircleShape).background(coresTema.fundo))
            Box(Modifier.size(recorte).align(Alignment.CenterEnd).offset(x = recorte / 2).clip(CircleShape).background(coresTema.fundo))
        }

        // Bloco do estado
        Box(modifier = Modifier.padding(horizontal = Espaco.g).padding(top = Espaco.m, bottom = Espaco.g)) {
            when (val estado = resumo.estado) {
                is EstadoViagem.Durante -> {
                    Column {
                        val livre = resumo.livreHoje
                        if (livre.signum() >= 0) {
                            Column(Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Ainda dá para gastar hoje, ${formatarBRL(livre)}"
                            }) {
                                Text("Ainda dá para gastar hoje", fontSize = 15.sp, color = coresTema.textoFraco)
                                ValorMonetario(livre, destaque = true)
                            }
                        } else {
                            BasicText(
                                "Passou ${formatarBRL(livre.negate())} hoje",
                                style = Tipografia.larga(tamanhoDestaque, FontWeight.Bold).copy(
                                    letterSpacing = (-0.4).sp,
                                    color = coresTema.estouro,
                                ),
                                maxLines = 1,
                                autoSize = TextAutoSize.StepBased(minFontSize = tamanhoDestaque * 0.5f, maxFontSize = tamanhoDestaque),
                                modifier = Modifier.semantics { contentDescription = "Passou ${formatarBRL(livre.negate())} hoje" },
                            )
                        }
                        Text(
                            "Você gastou ${formatarBRL(resumo.gastoHoje)} dos ${formatarBRLCurto(resumo.diaria)} de hoje",
                            fontSize = 13.sp,
                            color = coresTema.textoFraco,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        BarrasPorDia(dias = resumo.dias, aoTocar = aoTocarDia, modifier = Modifier.padding(top = Espaco.m + 4.dp))
                        resumo.saldoPrevisto?.let { saldo ->
                            Text(
                                frasePrevisao(saldo),
                                fontSize = 13.sp,
                                color = if (saldo.signum() < 0) coresTema.estouro else coresTema.textoFraco,
                                modifier = Modifier.padding(top = Espaco.p),
                            )
                        }
                    }
                }
                is EstadoViagem.Antes -> {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(
                            if (estado.diasFaltando == 1) "Começa" else "Começa em",
                            fontSize = 15.sp,
                            color = coresTema.textoFraco,
                        )
                        BasicText(
                            if (estado.diasFaltando == 1) "amanhã" else "${estado.diasFaltando} dias",
                            style = Tipografia.larga(tamanhoDestaque, FontWeight.Bold).copy(
                                letterSpacing = (-0.4).sp,
                                color = coresTema.texto,
                            ),
                            maxLines = 1,
                            autoSize = TextAutoSize.StepBased(minFontSize = tamanhoDestaque * 0.7f, maxFontSize = tamanhoDestaque),
                        )
                        Text(
                            "${formatarBRLCurto(resumo.total)} para ${quantidadeDias(resumo)}, ${formatarBRLCurto(resumo.diaria)} por dia",
                            fontSize = 13.sp,
                            color = coresTema.textoFraco,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                EstadoViagem.Encerrada -> {
                    Column {
                        Text("Viagem encerrada", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = coresTema.texto)
                        Text(
                            "Você gastou ${formatarBRL(resumo.gastoTotal)} dos ${formatarBRLCurto(resumo.total)}",
                            fontSize = 13.sp,
                            color = coresTema.textoFraco,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                EstadoViagem.SemViagem -> {
                    Text("Nenhuma viagem agora", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
                }
            }
        }
    }
}

/** Um lado da rota: o rótulo pequeno e o código de 3 letras na fonte larga. */
@Composable
private fun LadoPassagem(rotulo: String, codigo: String, alinhadoAEsquerda: Boolean, tamanhoCodigo: androidx.compose.ui.unit.TextUnit) {
    Column(horizontalAlignment = if (alinhadoAEsquerda) Alignment.Start else Alignment.End) {
        Text(rotulo, fontSize = 13.sp, color = coresTema.textoFraco, maxLines = 1)
        Text(
            codigo,
            style = Tipografia.larga(tamanhoCodigo, FontWeight.ExtraBold),
            color = coresTema.texto,
            textAlign = if (alinhadoAEsquerda) TextAlign.Start else TextAlign.End,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** Lado direito da linha do período ("4º de 6 dias"); vazio antes da viagem. */
private fun textoDias(resumo: ResumoViagem): String = when (val e = resumo.estado) {
    is EstadoViagem.Durante -> "${e.dia}º de ${e.de} dias"
    is EstadoViagem.Antes -> ""
    else -> quantidadeDias(resumo)
}

private fun quantidadeDias(resumo: ResumoViagem): String {
    val n = resumo.dias.size
    return if (n == 1) "1 dia" else "$n dias"
}
