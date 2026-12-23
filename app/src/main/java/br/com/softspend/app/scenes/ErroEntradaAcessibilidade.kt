package br.com.softspend.app.scenes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView

/**
 * Decide se o erro deve ser falado agora. O par é (texto, tentativa): a
 * tentativa é quem marca um erro novo — o texto pode ser igual ao anterior.
 */
fun deveAnunciar(anterior: Pair<String?, Int>, atual: Pair<String?, Int>): Boolean =
    !atual.first.isNullOrEmpty() && atual.second != anterior.second

/**
 * Fala o erro uma vez por tentativa. O anúncio manual substitui o `liveRegion`:
 * usar os dois falaria o primeiro erro em dobro.
 */
@Suppress("DEPRECATION")
@Composable
fun AnunciarErroDeEntrada(texto: String?, tentativa: Int) {
    val view = LocalView.current
    AnunciarErroDeEntrada(texto, tentativa) { view.announceForAccessibility(it) }
}

@Composable
internal fun AnunciarErroDeEntrada(
    texto: String?,
    tentativa: Int,
    anunciar: (String) -> Unit,
) {
    var anterior by remember { mutableStateOf<Pair<String?, Int>>(null to 0) }
    val atual = texto to tentativa
    LaunchedEffect(atual) {
        if (deveAnunciar(anterior, atual)) anunciar(atual.first.orEmpty())
        anterior = atual
    }
}
