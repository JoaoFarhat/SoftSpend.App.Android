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
import java.text.BreakIterator

/**
 * Duas primeiras posições visíveis do nome (`prefix(2)` do iOS): o emoji
 * inteiro conta como uma e o acento combinado fica com a letra. Vazio vira "?".
 */
fun iniciaisDoNome(nome: String): String {
    val limpo = nome.trim()
    if (limpo.isEmpty()) return "?"

    val iterador = BreakIterator.getCharacterInstance().apply { setText(limpo) }
    var fim = iterador.first()
    var caracteres = 0
    while (caracteres < 2) {
        val proximo = iterador.next()
        if (proximo == BreakIterator.DONE) break
        fim = proximo
        caracteres += 1
    }
    return limpo.substring(0, fim).uppercase()
}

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
