package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.textoGastosSemFoto
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/**
 * Faixa de pendência: texto + ação à direita. Some quando não há pendência
 * (`AlertaPendencia` do iOS, §7.1.2). O padrão é "N gastos sem foto" +
 * "Adicionar"; `texto`, `rotulo` e `dica` vêm de fora para outros avisos.
 */
@Composable
fun AlertaPendencia(
    quantidade: Int,
    aoAdicionar: () -> Unit,
    modifier: Modifier = Modifier,
    texto: String = textoGastosSemFoto(quantidade),
    rotulo: String = "Adicionar",
    dica: String = "Adicionar as fotos",
) {
    if (quantidade <= 0) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.alertaFundo)
            .semantics(mergeDescendants = true) {
                contentDescription = texto
                stateDescription = dica
                role = Role.Button
            }
            .clickable(onClick = aoAdicionar)
            .heightIn(min = 48.dp)
            .padding(horizontal = Espaco.g, vertical = 14.dp),
    ) {
        Text(texto, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = coresTema.alertaTexto, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text(rotulo, fontSize = 15.sp, color = coresTema.alertaTexto, maxLines = 1)
    }
}
