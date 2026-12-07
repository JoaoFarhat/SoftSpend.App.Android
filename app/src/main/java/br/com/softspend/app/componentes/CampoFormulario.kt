package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/**
 * Campo agrupado dos formulários (`CampoFormulario` do `NewCicloView.swift`):
 * rótulo pequeno sobre o valor, superfície sem borda; [destacado] desenha a
 * borda da marca (o campo em edição). O rótulo some da árvore de
 * acessibilidade: quem está dentro leva o rótulo falado (§8).
 */
@Composable
fun CampoFormulario(
    rotulo: String,
    modifier: Modifier = Modifier,
    destacado: Boolean = false,
    conteudo: @Composable ColumnScope.() -> Unit,
) {
    val forma = RoundedCornerShape(Raio.lista)
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(forma)
            .background(coresTema.superficie)
            .border(1.5.dp, if (destacado) coresTema.marca else Color.Transparent, forma)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        Text(
            text = rotulo,
            fontSize = 13.sp,
            color = coresTema.textoFraco,
            modifier = Modifier.clearAndSetSemantics { },
        )
        conteudo()
    }
}
