package br.com.softspend.app.widget

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// O tamanho da linha de valor do widget "hoje". Função pura (sem Glance) para
// ser testada no JVM (`TamanhoDoValorTest`): a largura é estimada em dp como
// 0,6 × o tamanho da letra por caractere, já com a escala de fonte do aparelho.

/** O maior tamanho em que [texto] cabe em [larguraDp], entre 22, 18 e o mínimo de 15 sp. */
fun tamanhoDoValor(texto: String, larguraDp: Dp, escalaDaFonte: Float): TextUnit = when {
    cabe(texto, larguraDp, escalaDaFonte, TAMANHO_MAIOR) -> TAMANHO_MAIOR
    cabe(texto, larguraDp, escalaDaFonte, TAMANHO_MEDIO) -> TAMANHO_MEDIO
    else -> TAMANHO_MINIMO
}

fun previsaoCabe(texto: String, larguraDp: Dp, escalaDaFonte: Float): Boolean =
    cabe(texto, larguraDp, escalaDaFonte, TAMANHO_PREVISAO)

private fun cabe(texto: String, larguraDp: Dp, escalaDaFonte: Float, tamanho: TextUnit): Boolean =
    larguraEstimada(texto, escalaDaFonte, tamanho) <= larguraDp.value

private fun larguraEstimada(texto: String, escalaDaFonte: Float, tamanho: TextUnit): Float =
    texto.length * LARGURA_POR_CARACTERE * tamanho.value * escalaDaFonte

private val TAMANHO_MAIOR = 22.sp
private val TAMANHO_MEDIO = 18.sp
private val TAMANHO_MINIMO = 15.sp
internal val TAMANHO_PREVISAO = 11.sp
private const val LARGURA_POR_CARACTERE = 0.6f
