package br.com.softspend.app.scenes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/**
 * Raiz da aba Gastos. Provisória: a tela de verdade ("Todos os gastos da
 * viagem do início") é a fase 4c; aqui fica só o título e o vazio da §6.4.
 */
@Composable
fun GastosView() {
    Column(modifier = Modifier.fillMaxSize().padding(Espaco.g)) {
        Text(
            "Gastos",
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            modifier = Modifier.padding(top = Espaco.m).semantics { heading() },
        )
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Nenhum gasto aqui", fontSize = 15.sp, color = coresTema.textoFraco)
        }
    }
}
