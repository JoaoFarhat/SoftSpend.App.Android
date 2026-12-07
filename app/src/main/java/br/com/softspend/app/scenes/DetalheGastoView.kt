package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.ValorMonetario
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.EstadoEnvio
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.horaCurta
import br.com.softspend.app.viewmodels.DetalheGastoViewModel

/** Mensagem do diálogo "Apagar este gasto?": "{título}, {BRL}. O gasto sai da viagem." */
internal fun mensagemApagarGasto(item: GastoComViagem): String =
    "${item.gasto.titulo}, ${formatarBRL(item.gasto.valor)}. O gasto sai da viagem."

/** Valor da linha "Data": "23/07, 13:42" (a data do dia + a hora do `criadoEm`). */
internal fun textoDataDoGasto(item: GastoComViagem): String =
    "${dataCurta(item.dia.data)}, ${horaCurta(item.gasto.criadoEm)}"

/**
 * `DetalheGastoView.swift` do iOS (docs/telas-android.md §7.6), sem a foto e
 * sem o "Adicionar comprovante" (fase 5). "Editar" abre `lancar/{cicloId}/{gastoId}`.
 */
@Composable
fun DetalheGastoView(
    vm: DetalheGastoViewModel,
    aoVoltar: () -> Unit,
    irPara: (String) -> Unit = {},
) {
    val estado by vm.estado.collectAsState()

    // Apagou: o estado já foi limpo no ViewModel; a tela só volta.
    LaunchedEffect(estado.concluido) { if (estado.concluido) aoVoltar() }

    val item = estado.gasto
    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "", aoVoltar = aoVoltar) {
            if (item != null) {
                TextButton(
                    onClick = { irPara("lancar/${item.viagem.id}/${item.gasto.id}") },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Editar", fontSize = 17.sp, color = coresTema.marcaTexto)
                }
            }
        }
        when {
            estado.carregando -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = coresTema.marca)
            }
            item == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Gasto não encontrado", fontSize = 17.sp, color = coresTema.textoFraco)
            }
            else -> Conteudo(item, apagando = estado.apagando, aoApagar = { vm.pedirApagar() })
        }
    }

    if (estado.confirmandoApagar && item != null) {
        AlertDialog(
            onDismissRequest = { vm.cancelarApagar() },
            title = { Text("Apagar este gasto?") },
            text = { Text(mensagemApagarGasto(item)) },
            confirmButton = {
                TextButton(onClick = { vm.confirmarApagar() }) {
                    Text("Apagar gasto", color = coresTema.estouro)
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.cancelarApagar() }) {
                    Text("Cancelar", color = coresTema.marcaTexto)
                }
            },
        )
    }

    // Falha ao apagar: "Não deu certo" (o alerta próprio da tela no iOS).
    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

@Composable
private fun Conteudo(item: GastoComViagem, apagando: Boolean, aoApagar: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Espaco.g)
            .larguraLegivel(),
    ) {
        // Fase 4: sem bloco de foto; começa pelo nome.
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = Espaco.g + 2.dp).padding(top = Espaco.p),
        ) {
            Text(
                item.gasto.titulo,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                modifier = Modifier.semantics { heading() },
            )
            ValorMonetario(item.gasto.valor, destaque = true, cor = coresTema.texto)
        }

        val forma = RoundedCornerShape(Raio.lista)
        Column(
            modifier = Modifier
                .padding(top = Espaco.g)
                .padding(horizontal = Espaco.g + 2.dp)
                .clip(forma)
                .background(coresTema.superficie),
        ) {
            Linha("Data") { Text(textoDataDoGasto(item), fontSize = 17.sp, color = coresTema.texto) }
            Divisoria()
            Linha("Categoria") { Text(item.gasto.categoria.nomeLocalizado, fontSize = 17.sp, color = coresTema.texto) }
            Divisoria()
            Linha("Comprovante") {
                if (item.gasto.comprovanteAnexado) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = coresTema.ok, modifier = Modifier.size(18.dp))
                        Text("anexado", fontSize = 17.sp, color = coresTema.ok, modifier = Modifier.padding(start = 4.dp))
                    }
                } else {
                    // Fase 4: só leitura; a fase 5 põe aqui o botão "Adicionar comprovante".
                    Text("sem foto", fontSize = 17.sp, color = coresTema.textoFraco)
                }
            }
            Divisoria()
            Linha("Envio") { Envio(item.gasto.estadoEnvio) }
        }

        TextButton(
            onClick = aoApagar,
            enabled = !apagando,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(top = Espaco.g),
        ) {
            Text("Apagar gasto", fontSize = 17.sp, color = coresTema.estouro)
        }
    }
}

/** Uma linha "rótulo valor" da lista: um único elemento de acessibilidade. */
@Composable
private fun Linha(rotulo: String, valor: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Espaco.g, vertical = Espaco.p),
    ) {
        Text(rotulo, fontSize = 17.sp, color = coresTema.textoFraco)
        Spacer(Modifier.weight(1f).width(Espaco.p))
        valor()
    }
}

@Composable
private fun Divisoria() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = Espaco.g)
            .height(0.5.dp)
            .background(coresTema.borda),
    )
}

/** Estado de envio (§6.2): rótulo com o ícone e, na falha, o texto do erro embaixo. */
@Composable
private fun Envio(estado: EstadoEnvio) {
    val cor: Color = when (estado) {
        EstadoEnvio.Enviado -> coresTema.texto
        EstadoEnvio.Aguardando, EstadoEnvio.AguardandoAssinatura -> coresTema.textoFraco
        is EstadoEnvio.Falhou, EstadoEnvio.ApagadoEmOutroAparelho -> coresTema.estouro
    }
    val icone = when (estado.simbolo) {
        EstadoEnvio.SimboloEnvio.NUVEM_CORTADA -> Icons.Filled.CloudOff
        EstadoEnvio.SimboloEnvio.CADEADO -> Icons.Filled.Lock
        EstadoEnvio.SimboloEnvio.ALERTA -> Icons.Filled.Warning
        null -> null
    }
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = Espaco.p)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icone != null) {
                Icon(icone, contentDescription = null, tint = cor, modifier = Modifier.size(18.dp))
            }
            Text(estado.rotulo, fontSize = 17.sp, color = cor, modifier = Modifier.padding(start = 4.dp))
        }
        estado.detalhe?.let {
            Text(it, fontSize = 12.sp, color = coresTema.textoFraco, textAlign = TextAlign.End)
        }
    }
}
