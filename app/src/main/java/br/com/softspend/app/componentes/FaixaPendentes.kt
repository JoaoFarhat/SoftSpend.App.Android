package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.textoAlteracoesAguardando
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/**
 * A faixa "N alterações aguardando envio" sobre a barra de abas
 * (docs/telas-android.md §6): mínimo de 28dp, cresce com a fonte, anunciada
 * pelo TalkBack quando a contagem muda (`liveRegion = Polite`).
 */
@Composable
fun FaixaPendentes(quantidade: Int, modifier: Modifier = Modifier) {
    if (quantidade <= 0) return
    Text(
        textoAlteracoesAguardando(quantidade),
        fontSize = 13.sp,
        color = coresTema.textoFraco,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 28.dp)
            .background(coresTema.superficie2)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Espaco.g, vertical = 4.dp),
    )
}
