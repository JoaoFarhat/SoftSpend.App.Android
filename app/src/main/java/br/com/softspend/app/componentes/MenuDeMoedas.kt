package br.com.softspend.app.componentes

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import br.com.softspend.app.scenes.QuandoDestrancado
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.MoedaNaTela

/**
 * O menu das moedas (o `Menu` com `ForEach(GastoEmMoeda.moedas)` do iOS):
 * "Euro (€)" por linha, com check na [moedaAtual]. O Real fica sempre no
 * topo: "lançar em reais" nunca some. Escolher fecha o menu.
 */
@Composable
fun MenuDeMoedas(
    aberto: Boolean,
    moedaAtual: String,
    aoEscolher: (String) -> Unit,
    aoFechar: () -> Unit,
) {
    QuandoDestrancado {
        DropdownMenu(expanded = aberto, onDismissRequest = aoFechar) {
            for (moeda in GastoEmMoeda.moedas) {
                val escolhida = moeda.codigo == moedaAtual
                DropdownMenuItem(
                    text = { Text(MoedaNaTela.rotulo(moeda)) },
                    trailingIcon = if (escolhida) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        aoFechar()
                        aoEscolher(moeda.codigo)
                    },
                    modifier = Modifier.semantics { selected = escolhida },
                )
            }
        }
    }
}
