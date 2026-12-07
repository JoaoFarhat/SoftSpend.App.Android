package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
            maxLines = 1,
        )
    }
}

/**
 * Botão secundário: pílula vazada com o texto em `marcaTexto` (o segundo
 * botão de um rodapé, como o "Editar viagem" do Início).
 */
@Composable
fun BotaoSecundario(titulo: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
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
        Text(
            text = titulo,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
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
