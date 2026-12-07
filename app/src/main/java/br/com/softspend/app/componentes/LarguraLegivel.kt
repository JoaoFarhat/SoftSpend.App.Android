package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** `LarguraLegivel` do iOS: conteúdo para em 700 no tablet em vez de esticar. */
object LarguraLegivel {
    val maxima = 700.dp
}

/**
 * Limita a largura a [LarguraLegivel.maxima]; em tela mais estreita nada
 * muda. Aplicar no conteúdo dentro da rolagem — fundo e barras continuam de
 * ponta a ponta. A centralização fica com quem chama
 * (`horizontalAlignment = Alignment.CenterHorizontally`).
 */
fun Modifier.larguraLegivel(): Modifier = widthIn(max = LarguraLegivel.maxima).fillMaxWidth()
