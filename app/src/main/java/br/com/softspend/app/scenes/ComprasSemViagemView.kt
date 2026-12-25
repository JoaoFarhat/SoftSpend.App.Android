package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.IconeCategoria
import br.com.softspend.app.componentes.ValorMonetario
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.models.comoLocalDate
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ViagemDoDia
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.horaCurta
import java.time.ZoneId
import java.util.UUID

/**
 * `ComprasSemViagemView.swift` do iOS (§10.3 de docs/comprovante-android.md):
 * a folha da fila "sem viagem", aberta pelo aviso do Início. Cada compra
 * mostra estabelecimento, valor, cartão e data, e vira um gasto no dia em que
 * aconteceu ("Lançar em …") ou sai da fila ("Descartar"). Sem viagem possível
 * para aquela data, só "Descartar" e o texto "Crie a viagem desta data para
 * lançar". A folha fecha sozinha quando a última sai (o Início esconde com a
 * fila vazia).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComprasSemViagemView(
    /** Itens da fila do usuário (mais recentes primeiro), recarregados pelo Início. */
    compras: List<CompraAguardandoViagem>,
    /** Destino resolvido de cada compra (`viagemEDia` lido do banco). */
    destinos: Map<UUID, ViagemDoDia.Destino>,
    aoFechar: () -> Unit,
    aoLancar: (CompraAguardandoViagem) -> Unit,
    aoDescartar: (CompraAguardandoViagem) -> Unit,
    /** O fuso em que a data e a hora de cada compra aparecem (o do celular agora); sem padrão. */
    fuso: ZoneId,
) {
    /** Compra esperando o "sim" do diálogo de descarte — a compra some da
     *  fila para sempre, então um toque não basta. */
    var paraDescartar by remember { mutableStateOf<CompraAguardandoViagem?>(null) }

    // Aberta por inteiro, como o `.sheet` do iOS (detent .large): na folha
    // pela metade a última compra some e o scroll interno é difícil de achar.
    val estadoFolha = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val estadoRolagem = rememberScrollState()
    QuandoDestrancado {
        ModalBottomSheet(
            onDismissRequest = aoFechar,
            sheetState = estadoFolha,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(estadoRolagem)
                    .padding(horizontal = Espaco.g, vertical = Espaco.g),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(bottom = Espaco.g),
                ) {
                    Text(
                        "Compras sem viagem",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = coresTema.texto,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    Text(
                        "Fechar",
                        fontSize = 15.sp,
                        color = coresTema.marcaTexto,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = aoFechar)
                            .padding(vertical = 12.dp),
                    )
                }
                for (compra in compras) {
                    CartaoCompra(
                        compra = compra,
                        destino = destinos[compra.id],
                        fuso = fuso,
                        aoLancar = { aoLancar(compra) },
                        aoDescartar = { paraDescartar = compra },
                        modifier = Modifier.padding(bottom = Espaco.m),
                    )
                }
            }
        }
    }

    paraDescartar?.let { compra ->
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { paraDescartar = null },
                title = { Text("Descartar esta compra?") },
                text = {
                    Text("${compra.estabelecimento}, ${formatarBRL(compra.valor)}. A compra sai da fila e não tem desfazer.")
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            paraDescartar = null
                            aoDescartar(compra)
                        },
                    ) {
                        Text("Descartar", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { paraDescartar = null }) { Text("Cancelar") }
                },
            )
        }
    }
}

/** "Nubank · 13/11, 14:32" ou só "13/11, 14:32" quando a origem não manda o cartão. */
private fun subtitulo(compra: CompraAguardandoViagem, fuso: ZoneId): String {
    val data = compra.recebidaEm.comoLocalDate(fuso)
    val quando = "${dataCurta(data)}, ${horaCurta(compra.recebidaEm, fuso)}"
    return compra.cartao?.takeIf { it.isNotEmpty() }?.let { "$it · $quando" } ?: quando
}

internal fun rotuloDescartar(compra: CompraAguardandoViagem): String =
    "Descartar ${compra.estabelecimento}, ${formatarBRL(compra.valor)}"

internal fun rotuloLancar(compra: CompraAguardandoViagem, destino: ViagemDoDia.Destino): String =
    "Lançar ${compra.estabelecimento}, ${formatarBRL(compra.valor)} em ${destino.viagem.titulo}, ${dataCurta(destino.dia.data)}"

internal fun empilharAcoesDaCompra(fontScale: Float): Boolean = fontScale >= 1.5f

/** O cartão de cada compra: ícone, estabelecimento, data e valor; as ações embaixo. */
@Composable
private fun CartaoCompra(
    compra: CompraAguardandoViagem,
    destino: ViagemDoDia.Destino?,
    fuso: ZoneId,
    aoLancar: () -> Unit,
    aoDescartar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie)
            .padding(horizontal = Espaco.g, vertical = Espaco.m),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {},
        ) {
            IconeCategoria(compra.categoria, tamanho = 36)
            Column(Modifier.padding(start = Espaco.m).weight(1f)) {
                Text(
                    compra.estabelecimento,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = coresTema.texto,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitulo(compra, fuso),
                    fontSize = 12.sp,
                    color = coresTema.textoFraco,
                    maxLines = 2,
                )
            }
            ValorMonetario(compra.valor, simbolo = false, cor = coresTema.texto)
        }
        if (empilharAcoesDaCompra(LocalDensity.current.fontScale)) {
            Column(
                horizontalAlignment = Alignment.Start,
                modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
            ) {
                DestinoDaCompra(
                    compra = compra,
                    destino = destino,
                    aoLancar = aoLancar,
                    modifier = Modifier.fillMaxWidth(),
                )
                BotaoDescartar(compra = compra, aoDescartar = aoDescartar)
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
            ) {
                DestinoDaCompra(
                    compra = compra,
                    destino = destino,
                    aoLancar = aoLancar,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.padding(start = Espaco.p))
                BotaoDescartar(compra = compra, aoDescartar = aoDescartar)
            }
        }
    }
}

@Composable
private fun DestinoDaCompra(
    compra: CompraAguardandoViagem,
    destino: ViagemDoDia.Destino?,
    aoLancar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (destino != null) {
        Text(
            "Lançar em ${destino.viagem.titulo} · ${dataCurta(destino.dia.data)}",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = coresTema.marcaTexto,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = aoLancar)
                .padding(vertical = 12.dp)
                .semantics { contentDescription = rotuloLancar(compra, destino) },
        )
    } else {
        Text(
            "Crie a viagem desta data para lançar",
            fontSize = 13.sp,
            color = coresTema.textoFraco,
            maxLines = 2,
            modifier = modifier,
        )
    }
}

@Composable
private fun BotaoDescartar(
    compra: CompraAguardandoViagem,
    aoDescartar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        "Descartar",
        fontSize = 13.sp,
        color = coresTema.estouro,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = aoDescartar)
            .padding(vertical = 12.dp)
            .semantics { contentDescription = rotuloDescartar(compra) },
    )
}
