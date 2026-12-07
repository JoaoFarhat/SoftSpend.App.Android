package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/**
 * A barra das telas empilhadas numa aba (o `navigationBarTitleDisplayMode(.inline)`
 * do iOS): seta "Voltar", o título pequeno (cabeçalho) com o [subtitulo] numa
 * segunda linha e as [acoes] à direita. Cresce com a fonte grande.
 */
@Composable
fun BarraDeNavegacao(
    titulo: String,
    aoVoltar: () -> Unit,
    modifier: Modifier = Modifier,
    subtitulo: String? = null,
    acoes: @Composable RowScope.() -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(coresTema.fundo)
            .heightIn(min = 56.dp)
            .padding(horizontal = Espaco.p / 2),
    ) {
        IconButton(
            onClick = aoVoltar,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Voltar" },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = coresTema.marcaTexto)
        }
        Column(Modifier.weight(1f).padding(horizontal = Espaco.p / 2)) {
            if (titulo.isNotEmpty()) {
                Text(
                    text = titulo,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = coresTema.texto,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (!subtitulo.isNullOrEmpty()) {
                Text(
                    text = subtitulo,
                    fontSize = 13.sp,
                    color = coresTema.textoFraco,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        acoes()
    }
}
