package br.com.softspend.app.scenes

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/** Os textos da tela 8 do iOS (docs/comprovante-android.md §8.1). */
object TextosConsentimento {
    const val TITULO = "Ler o comprovante ou a fatura para você?"
    const val CORPO = "A foto ou o arquivo vai para o Claude (Anthropic), uma IA que lê os dados."
    const val FATURA = "Da fatura, só fica o que você confirmar."
    const val DEPOIS = "Dá para mudar em Perfil e ajustes."
    const val PERMITIR = "Permitir leitura"
    const val RECUSAR = "Agora não, preencho eu"
}

/**
 * `ConsentimentoLeituraView.swift` do iOS (tela 8): pergunta, uma vez, se a
 * foto ou o arquivo pode ir para a leitura automática (Claude (Anthropic)).
 * Exigência da LGPD. Tela cheia no Lançar com foto e folha dentro do
 * Confirmar; nunca no caminho "Lançar sem foto".
 *
 * [aoResponder]: `true` = "Permitir leitura"; `false` = "Agora não, preencho eu".
 */
@Composable
fun ConsentimentoLeituraView(
    aoResponder: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    estadoRolagem: ScrollState = rememberScrollState(),
) {
    val ladoIcone = (48 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Column(modifier = modifier.fillMaxSize().background(coresTema.fundo)) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(estadoRolagem)
                .padding(horizontal = 24.dp)
                .padding(top = 72.dp, bottom = Espaco.g)
                .larguraLegivel(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ladoIcone)
                    .background(coresTema.marcaFundo, RoundedCornerShape(Raio.lista)),
            ) {
                Icon(Icons.Outlined.Description, contentDescription = null, tint = coresTema.marcaTexto)
            }
            Text(
                TextosConsentimento.TITULO,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.padding(top = 28.dp).semantics { heading() },
            )
            Text(
                TextosConsentimento.CORPO,
                fontSize = 17.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.m),
            )
            Text(
                TextosConsentimento.FATURA,
                fontSize = 17.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.m),
            )
            Text(
                TextosConsentimento.DEPOIS,
                fontSize = 17.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.m),
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(Espaco.p),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .background(coresTema.fundo)
                .padding(horizontal = Espaco.g + 2.dp)
                .padding(bottom = Espaco.p)
                .larguraLegivel(),
        ) {
            BotaoPrincipal(TextosConsentimento.PERMITIR, onClick = { aoResponder(true) })
            TextButton(
                onClick = { aoResponder(false) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    TextosConsentimento.RECUSAR,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = coresTema.textoFraco,
                )
            }
        }
    }
}
