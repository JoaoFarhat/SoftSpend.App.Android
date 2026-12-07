package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.UsuarioMenu

/**
 * Círculo com as iniciais (`AvatarIniciais` do iOS). Aberto (menu visível)
 * fica cheio em roxo. O tamanho acompanha a escala de fonte (`@ScaledMetric`).
 */
@Composable
fun AvatarIniciais(
    usuario: UsuarioMenu,
    modifier: Modifier = Modifier,
    destacado: Boolean = false,
    tamanho: Int = 40,
) {
    val lado = (tamanho * LocalDensity.current.fontScale).dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(lado)
            .clip(CircleShape)
            .background(if (destacado) coresTema.marcaBotao else coresTema.superficie),
    ) {
        Text(
            text = usuario.iniciais,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (destacado) coresTema.sobreCor else coresTema.texto,
            maxLines = 1,
        )
    }
}
