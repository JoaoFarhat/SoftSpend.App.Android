package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/**
 * O conteúdo das telas quando a leitura contínua do banco quebra: nada de
 * rodinha, estado vazio ou valores velhos — só o aviso e a ação de tentar de
 * novo (o `BotaoSecundario` já passa de 48 dp de altura).
 */
@Composable
fun FalhaDeLeitura(aoTentarDeNovo: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            "Não foi possível ler suas viagens agora.",
            fontSize = 15.sp,
            color = coresTema.textoFraco,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        BotaoSecundario("Tentar de novo", onClick = aoTentarDeNovo)
    }
}
