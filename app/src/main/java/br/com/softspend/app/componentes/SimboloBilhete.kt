package br.com.softspend.app.componentes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import br.com.softspend.app.tema.coresTema

/**
 * Símbolo do logo (`SimboloBilhete` do `InicioView.swift` do iOS): bilhete
 * roxo cheio com os dois recortes laterais. Altura = largura × 0,66; cantos =
 * largura × 0,18; recortes = círculos de altura × 0,36 encostados nas bordas.
 */
@Composable
fun SimboloBilhete(largura: Dp = 24.dp, modifier: Modifier = Modifier) {
    val cor = coresTema.marca
    val altura = largura * 0.66f
    val raio = with(LocalDensity.current) { (largura * 0.18f).toPx() }
    val recorte = with(LocalDensity.current) { (altura * 0.36f).toPx() }
    Canvas(
        modifier = modifier
            .size(largura, altura)
            // Os recortes apagam dentro do grupo sem comer o fundo da tela.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .clearAndSetSemantics { },
    ) {
        drawRoundRect(cor, size = Size(size.width, size.height), cornerRadius = CornerRadius(raio))
        drawCircle(Color.Transparent, radius = recorte / 2, center = Offset(0f, size.height / 2), blendMode = BlendMode.Clear)
        drawCircle(
            Color.Transparent,
            radius = recorte / 2,
            center = Offset(size.width, size.height / 2),
            blendMode = BlendMode.Clear,
        )
    }
}
