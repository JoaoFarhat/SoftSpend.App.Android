package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.EstadoEnvio
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/** Selo de uma linha: categoria (neutro), pendência (alerta) ou confirmado (ok). `Selo` do iOS. */
enum class EstiloSelo { NEUTRO, ALERTA, OK }

@Composable
fun Selo(texto: String, estilo: EstiloSelo, modifier: Modifier = Modifier) {
    val corTexto = when (estilo) {
        EstiloSelo.NEUTRO -> coresTema.textoFraco
        EstiloSelo.ALERTA -> coresTema.alertaTexto
        EstiloSelo.OK -> coresTema.ok
    }
    val corFundo = when (estilo) {
        EstiloSelo.NEUTRO -> coresTema.superficie2
        EstiloSelo.ALERTA -> coresTema.alertaFundo
        EstiloSelo.OK -> coresTema.okFundo
    }
    Text(
        text = texto,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = corTexto,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(Raio.selo))
            .background(corFundo)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** A cor `cat-*` da categoria (`Categoria.cor` do iOS, colorsets do `Tema`). */
val Categoria.cor: Color
    @Composable get() = when (this) {
        Categoria.ALIMENTACAO -> coresTema.catAlimentacao
        Categoria.TRANSPORTE -> coresTema.catTransporte
        Categoria.LAZER -> coresTema.catLazer
        Categoria.COMPRAS -> coresTema.catCompras
        Categoria.OUTROS -> coresTema.catOutros
    }

/** O símbolo da categoria (o `systemImageName` do iOS). */
val Categoria.icone: ImageVector
    get() = when (this) {
        Categoria.ALIMENTACAO -> Icons.Filled.Restaurant
        Categoria.TRANSPORTE -> Icons.Filled.DirectionsCar
        Categoria.LAZER -> Icons.Filled.SportsEsports
        Categoria.COMPRAS -> Icons.Filled.ShoppingBag
        Categoria.OUTROS -> Icons.Filled.MoreHoriz
    }

/** Quadrado arredondado na cor da categoria com o símbolo em branco (`IconeCategoria` do iOS). */
@Composable
fun IconeCategoria(categoria: Categoria, modifier: Modifier = Modifier, tamanho: Int = 30) {
    val lado = (tamanho * LocalDensity.current.fontScale).dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(lado)
            .clip(RoundedCornerShape(lado * 0.27f))
            .background(categoria.cor),
    ) {
        Icon(
            imageVector = categoria.icone,
            contentDescription = null,
            tint = coresTema.sobreCor,
            modifier = Modifier.size(lado * 0.46f),
        )
    }
}

/**
 * Ícone pequeno que marca o gasto ainda não enviado (`IconeEstadoEnvio` do
 * iOS): nuvem cortada aguardando, cadeado sem assinatura, triângulo nas
 * falhas. Nada quando enviado.
 */
@Composable
fun IconeEstadoEnvio(estado: EstadoEnvio, modifier: Modifier = Modifier) {
    val simbolo = estado.simbolo ?: return
    val (icone, cor) = when (simbolo) {
        EstadoEnvio.SimboloEnvio.NUVEM_CORTADA -> Icons.Filled.CloudOff to coresTema.textoFraco
        EstadoEnvio.SimboloEnvio.CADEADO -> Icons.Filled.Lock to coresTema.textoFraco
        EstadoEnvio.SimboloEnvio.ALERTA -> Icons.Filled.Warning to coresTema.alertaTexto
    }
    Icon(
        imageVector = icone,
        contentDescription = estado.rotuloAcessivel,
        tint = cor,
        modifier = modifier.semantics {},
    )
}
