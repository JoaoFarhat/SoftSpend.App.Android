package br.com.softspend.app.scenes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import br.com.softspend.app.BuildConfig
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresSoftSpend
import br.com.softspend.app.tema.coresTema

/** `InicioView.swift` do iOS: tela inicial. Provisória: nome do app, versão
 *  e a engrenagem que abre o perfil (o avatar do iOS) — as telas reais
 *  entram nas próximas fases. */
@Composable
fun InicioView(aoPerfil: () -> Unit = {}) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = coresSoftSpend.surfaceBackground,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // O avatar do iOS abre o menu com "Perfil e ajustes"; aqui a
            // engrenagem vai direto para a tela provisória.
            IconButton(
                onClick = aoPerfil,
                modifier = Modifier.align(Alignment.TopEnd).padding(Espaco.p),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Perfil e ajustes",
                    tint = coresTema.textoFraco,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(Espaco.g),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "SoftSpend",
                    color = coresSoftSpend.textPrimary,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Versão ${BuildConfig.VERSION_NAME}",
                    color = coresSoftSpend.textSecondary,
                    fontSize = 15.sp,
                )
            }
        }
    }
}
