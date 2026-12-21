package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.services.RegraSenha
import br.com.softspend.app.tema.coresTema

/**
 * Lista de requisitos da senha, marcando os já atendidos — cadastro e senha
 * nova (`RequisitosSenha` do `RegisterView.swift` do iOS). Cada linha diz
 * "atendido" ou "não atendido" para a leitura de tela (`accessibilityValue`).
 */
@Composable
fun RequisitosSenha(regra: RegraSenha, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Requisito("Mínimo 8 caracteres", atende = regra.temMinimo)
        Requisito("Uma letra maiúscula", atende = regra.temMaiuscula)
        Requisito("Uma letra minúscula", atende = regra.temMinuscula)
        Requisito("Um número", atende = regra.temNumero)
        Requisito("Um caractere especial (!@#$...)", atende = regra.temEspecial)
        Requisito("No máximo 128 caracteres", atende = regra.cabeNoMaximo)
    }
}

@Composable
private fun Requisito(texto: String, atende: Boolean) {
    CompositionLocalProvider(LocalContentColor provides if (atende) coresTema.ok else coresTema.textoFraco) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) {
                stateDescription = if (atende) "atendido" else "não atendido"
            },
        ) {
            Icon(
                imageVector = if (atende) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = texto, fontSize = 12.sp)
        }
    }
}
