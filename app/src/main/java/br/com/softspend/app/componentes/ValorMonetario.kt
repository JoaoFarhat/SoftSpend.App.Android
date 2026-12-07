package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import br.com.softspend.app.tema.Tipografia
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal

/**
 * Dinheiro em pt-BR com algarismos tabulares (`ValorMonetario` do iOS).
 *
 * [destaque] = o valor grande da tela (38sp bold, um por tela), encolhendo
 * até 70% em vez de quebrar (o `minimumScaleFactor` do iOS). A cor vem de
 * quem usa. [simbolo] com `false` tira o "R$ " ("104,60").
 */
@Composable
fun ValorMonetario(
    valor: BigDecimal,
    modifier: Modifier = Modifier,
    destaque: Boolean = false,
    simbolo: Boolean = true,
    /** A cor de quem usa (o `foregroundStyle` do iOS); sem ela, a do `Text` em volta. */
    cor: Color = Color.Unspecified,
) {
    val texto = if (simbolo) formatarBRL(valor) else formatarValorSemSimbolo(valor)
    val tamanhoDestaque = 38.sp * LocalDensity.current.fontScale
    Box(modifier = modifier) {
        if (destaque) {
            BasicText(
                text = texto,
                style = Tipografia.larga(tamanhoDestaque, FontWeight.Bold).copy(letterSpacing = (-0.4).sp, color = cor),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = tamanhoDestaque * 0.7f, maxFontSize = tamanhoDestaque),
                modifier = Modifier.semantics { contentDescription = formatarBRL(valor) },
            )
        } else {
            Text(
                text = texto,
                color = cor,
                maxLines = 1,
                modifier = Modifier.semantics { contentDescription = formatarBRL(valor) },
            )
        }
    }
}

// Reexportações para quem importa o componente (as funções moram no `tema`).
@Suppress("unused")
private val docs = listOf(::formatarBRL, ::formatarBRLCurto, ::formatarValorSemSimbolo)
