package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.services.BANCO_PASSAGEIRO_MENSAGEM
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/** O texto da faixa do banco só em memória; o erro passageiro vale mais que a falta de espaço. */
fun textoDaFaixaDoBanco(semEspaco: Boolean, passageiro: Boolean): String? = when {
    passageiro -> BANCO_PASSAGEIRO_MENSAGEM
    semEspaco -> "Sem espaço no celular; libere espaço e abra de novo"
    else -> null
}

/**
 * Faixa fixa no topo quando o banco abriu só em memória (`avisoSemEspaco` do
 * `SoftexVamoApp` do iOS; no Android também cobre a abertura passageira). O
 * ícone é só visual; a frase muda quando a faixa aparece e é anunciada pelo
 * TalkBack (`liveRegion = Polite`).
 */
@Composable
fun FaixaBancoSoEmMemoria(texto: String?, modifier: Modifier = Modifier) {
    if (texto == null) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .fillMaxWidth()
            .background(coresTema.superficie)
            .statusBarsPadding()
            .padding(horizontal = Espaco.p, vertical = 6.dp),
    ) {
        Icon(
            Icons.Outlined.Storage,
            contentDescription = null,
            tint = coresTema.alertaTexto,
            modifier = Modifier
                .size(14.dp)
                .semantics { hideFromAccessibility() },
        )
        Text(
            texto,
            fontSize = 13.sp,
            color = coresTema.alertaTexto,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .weight(1f, fill = false)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
