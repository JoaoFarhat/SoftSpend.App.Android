package br.com.softspend.app.scenes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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

/** `InicioView.swift` do iOS: tela inicial. No esqueleto só o nome do app e a
 *  versão — as telas reais entram nas próximas fases. */
@Composable
fun InicioView() {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = coresSoftSpend.surfaceBackground,
    ) {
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
