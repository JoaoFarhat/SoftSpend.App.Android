package br.com.softspend.app.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.coresTema

// `Componentes/Botoes.swift` do iOS.

/**
 * Botão principal: pílula em `Tema.marcaBotao`, um por tela (o `EstiloPilula`
 * do iOS: 52 pt de altura mínima, largura toda, texto semibold).
 */
@Composable
fun BotaoPrincipal(titulo: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = coresTema.marcaBotao,
            contentColor = coresTema.sobreCor,
            disabledContainerColor = coresTema.marcaBotao,
            disabledContentColor = coresTema.sobreCor,
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.5f),
    ) {
        Text(
            text = titulo,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Botão secundário: pílula vazada com o texto em `marcaTexto` (o segundo
 * botão de um rodapé, como o "Editar viagem" do Início). [icone] vai antes do
 * texto (decorativo: quem fala é o texto).
 */
@Composable
fun BotaoSecundario(
    titulo: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icone: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        border = BorderStroke(1.5.dp, coresTema.marcaTexto),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = coresTema.marcaTexto),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.5f),
    ) {
        if (icone != null) {
            Icon(icone, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(20.dp))
        }
        Text(
            text = titulo,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * O botão redondo só com o símbolo (`BotaoSecundario(simbolo:rotulo:)` do
 * iOS): círculo em `superficie`, ícone em `texto`; o TalkBack lê [rotulo].
 * Lado de 52 dp, acompanhando a letra.
 */
@Composable
fun BotaoCircular(icone: ImageVector, rotulo: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val lado = (52 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(lado)
            .clip(CircleShape)
            .background(coresTema.superficie)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = rotulo },
    ) {
        Icon(icone, contentDescription = null, tint = coresTema.texto)
    }
}

/**
 * `BotaoPrincipal` que mostra um indicador no lugar do título enquanto
 * carrega (`BotaoPrincipalCarregando` do `RegisterView.swift` do iOS).
 */
@Composable
fun BotaoPrincipalCarregando(
    titulo: String,
    carregando: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val rotulo = if (carregando) "$titulo, carregando" else titulo
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        BotaoPrincipal(
            titulo = if (carregando) " " else titulo,
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = rotulo },
        )
        if (carregando) {
            CircularProgressIndicator(
                color = coresTema.sobreCor,
                strokeWidth = 2.dp,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
