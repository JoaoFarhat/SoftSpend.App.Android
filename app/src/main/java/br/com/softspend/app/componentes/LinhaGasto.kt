package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.horaCurta
import java.time.ZoneId

/** A frase única do TalkBack da linha (o `rotuloAcessivel` do iOS). */
fun rotuloAcessivelLinhaGasto(gasto: Gasto, fuso: ZoneId): String {
    val hora = horaCurta(gasto.criadoEm, fuso)
    val apoio = if (!gasto.comprovanteAnexado) {
        "${gasto.categoria.nomeLocalizado}, $hora, falta a foto"
    } else {
        "${gasto.categoria.nomeLocalizado}, $hora"
    }
    val envio = gasto.estadoEnvio.rotuloAcessivel?.let { ", $it" } ?: ""
    val conversao = gasto.textoConversao?.let { ", $it" } ?: ""
    return "${gasto.titulo}, $apoio, ${formatarBRL(gasto.valor)}$conversao$envio"
}

/**
 * Uma linha da lista de gastos: ícone, título, selo de apoio e valor
 * (`LinhaGasto` do iOS). Um nó de acessibilidade só, com a frase inteira.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinhaGasto(gasto: Gasto, modifier: Modifier = Modifier) {
    val tamanhoIcone = 36
    val faltaFoto = !gasto.comprovanteAnexado
    // A hora do gasto no fuso do celular agora (docs/fuso-horario.md §3).
    val fuso = fusoDoCelular()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .heightIn(min = 48.dp)
            .padding(horizontal = Espaco.g, vertical = 10.dp)
            .semantics(mergeDescendants = true) { contentDescription = rotuloAcessivelLinhaGasto(gasto, fuso) },
    ) {
        IconeCategoria(gasto.categoria, tamanho = tamanhoIcone)
        Column(Modifier.padding(start = Espaco.m).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    gasto.titulo,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = coresTema.texto,
                    modifier = Modifier.weight(1f, fill = false),
                )
                IconeEstadoEnvio(gasto.estadoEnvio, Modifier.padding(start = 6.dp))
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.padding(top = 3.dp),
            ) {
                Selo(
                    texto = if (faltaFoto) "Falta a foto" else gasto.categoria.nomeLocalizado,
                    estilo = if (faltaFoto) EstiloSelo.ALERTA else EstiloSelo.NEUTRO,
                )
                Text(
                    horaCurta(gasto.criadoEm, fuso),
                    fontSize = 12.sp,
                    color = coresTema.textoFraco,
                )
            }
        }
        val conversao = gasto.textoConversao
        if (conversao != null) {
            // Gasto em outra moeda: "R$ 77,63" e, menor, "€ 12,50 a 6,21".
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = Espaco.m)) {
                ValorMonetario(gasto.valor, cor = coresTema.texto)
                Text(conversao, fontSize = 12.sp, color = coresTema.textoFraco, maxLines = 1)
            }
        } else {
            ValorMonetario(gasto.valor, simbolo = false, modifier = Modifier.padding(start = Espaco.m))
        }
    }
}
