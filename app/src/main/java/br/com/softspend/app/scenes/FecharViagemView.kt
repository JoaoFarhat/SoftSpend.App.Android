package br.com.softspend.app.scenes

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FalhaDeLeitura
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.textoGastosComComprovante
import br.com.softspend.app.models.textoPendenciasExportacao
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.Tipografia
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.viewmodels.ArquivoRelatorio
import br.com.softspend.app.viewmodels.EstadoFecharViagem
import br.com.softspend.app.viewmodels.FecharViagemViewModel

/**
 * `FecharViagemView.swift` do iOS (docs/telas-android.md §7.4): resumo da
 * viagem, o que falta antes de gerar e a geração do relatório (PDF ou CSV,
 * montado pelo servidor) com a folha de compartilhar. Gerar com pendências é
 * permitido.
 */
@Composable
fun FecharViagemView(
    vm: FecharViagemViewModel,
    aoVoltar: () -> Unit,
    irPara: (String) -> Unit = {},
    /** Abre a folha de compartilhar (os testes trocam para não abrir o sistema). */
    compartilhar: (Context, ArquivoRelatorio) -> Unit = ::compartilharRelatorio,
) {
    val estado by vm.estado.collectAsState()
    val contexto = LocalContext.current

    // Saiu da tela (voltou ou abriu "Resolver"): cancela a geração (o `onDisappear` do iOS).
    DisposableEffect(vm) { onDispose { vm.sairDaTela() } }

    LaunchedEffect(estado.arquivoPronto) {
        val arquivo = estado.arquivoPronto ?: return@LaunchedEffect
        compartilhar(contexto, arquivo)
        vm.compartilhamentoAberto()
    }

    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Fechar viagem", aoVoltar = aoVoltar)
        if (estado.leituraFalhou) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                FalhaDeLeitura(aoTentarDeNovo = { vm.tentarLerDeNovo() })
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Espaco.g + 2.dp)
                    .padding(bottom = Espaco.g)
                    .larguraLegivel(),
            ) {
                CartaoResumo(estado)
                Titulo("Antes de gerar")
                Checklist(
                    estado = estado,
                    aoResolver = {
                        estado.viagem?.let { irPara("todos_gastos?filtro=sem_comprovante&cicloId=${it.id}") }
                    },
                )
                Titulo("Formato")
                EscolhaFormato(estado.formato, aoEscolher = vm::escolherFormato)
            }
            Rodape(estado, aoGerar = { vm.exportar() })
        }
    }

    estado.pendencias?.let { n ->
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = { vm.cancelarPendencias() },
                title = { Text(textoPendenciasExportacao(n)) },
                confirmButton = {
                    TextButton(onClick = { vm.exportar(aceitarPendencias = true) }) {
                        Text("Gerar assim mesmo", color = coresTema.marcaTexto)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.cancelarPendencias() }) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}

/**
 * A folha de compartilhar do sistema (`ACTION_SEND` por `FileProvider`, §7.4
 * passo 5): o outro app só lê aquele arquivo, só enquanto a folha durar
 * (`FLAG_GRANT_READ_URI_PERMISSION`); nenhuma permissão nova no manifesto.
 */
fun compartilharRelatorio(contexto: Context, relatorio: ArquivoRelatorio) {
    val uri = FileProvider.getUriForFile(contexto, autoridadeDosArquivos(contexto), relatorio.arquivo)
    val envio = Intent(Intent.ACTION_SEND).apply {
        type = relatorio.formato.mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(relatorio.arquivo.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val folha = Intent.createChooser(envio, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (contexto !is android.app.Activity) folha.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        contexto.startActivity(folha)
    } catch (e: ActivityNotFoundException) {
        // Sem nenhum app que receba arquivos: nada a abrir.
    }
}

/** `authorities` do `FileProvider` no manifesto: `${applicationId}.arquivos`. */
fun autoridadeDosArquivos(contexto: Context): String = "${contexto.packageName}.arquivos"

// MARK: Resumo

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CartaoResumo(estado: EstadoFecharViagem) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = Modifier
            .padding(top = Espaco.p)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista + 4.dp))
            .background(coresTema.superficie)
            .padding(Espaco.g + 2.dp),
    ) {
        Text(estado.cidadeEPeriodo, fontSize = 15.sp, color = coresTema.textoFraco)
        FlowRow(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(Espaco.p),
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {
                    contentDescription = "Gasto ${formatarBRL(estado.gastoTotal)} de ${formatarBRLCurto(estado.total)}"
                },
        ) {
            Valor("Gasto", formatarBRL(estado.gastoTotal), Alignment.Start, Modifier)
            Valor("de", formatarBRLCurto(estado.total), Alignment.End, Modifier)
        }
        Text(estado.frase, fontSize = 15.sp, color = coresTema.textoFraco)
    }
}

@Composable
private fun Valor(rotulo: String, texto: String, alinhamento: Alignment.Horizontal, modifier: Modifier) {
    Column(horizontalAlignment = alinhamento, verticalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier) {
        Text(rotulo, fontSize = 15.sp, color = coresTema.textoFraco)
        // 22 do iOS (`@ScaledMetric`), encolhendo até 70% em vez de quebrar.
        val tamanho = 22.sp
        BasicText(
            text = texto,
            style = Tipografia.larga(tamanho, FontWeight.Bold).copy(color = coresTema.texto),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = tamanho * 0.7f, maxFontSize = tamanho),
        )
    }
}

@Composable
private fun Titulo(texto: String) {
    Text(
        texto,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        color = coresTema.texto,
        modifier = Modifier
            .padding(horizontal = Espaco.p)
            .padding(top = 28.dp, bottom = Espaco.m)
            .semantics { heading() },
    )
}

// MARK: Checklist

@Composable
private fun Checklist(estado: EstadoFecharViagem, aoResolver: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie),
    ) {
        if (estado.totalGastos == 0) {
            LinhaChecklist(Icons.Filled.Remove, coresTema.textoFraco, "Nenhum gasto lançado")
        } else {
            if (estado.comFoto > 0) {
                LinhaChecklist(Icons.Filled.Check, coresTema.ok, textoGastosComComprovante(estado.comFoto))
            }
            if (estado.comFoto > 0 && estado.semFoto > 0) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(coresTema.borda))
            }
            if (estado.semFoto > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinhaChecklist(
                        Icons.Filled.PriorityHigh,
                        coresTema.alertaTexto,
                        "${estado.semFoto} sem foto",
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = aoResolver,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .padding(end = Espaco.p)
                            .semantics { contentDescription = "Resolver gastos sem foto" },
                    ) {
                        Text("Resolver", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = coresTema.marcaTexto)
                    }
                }
            }
        }
    }
}

@Composable
private fun LinhaChecklist(icone: ImageVector, cor: Color, texto: String, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = modifier
            .heightIn(min = 50.dp)
            .padding(horizontal = Espaco.g, vertical = Espaco.p),
    ) {
        Icon(icone, contentDescription = null, tint = cor, modifier = Modifier.width(20.dp))
        Text(texto, fontSize = 17.sp, color = coresTema.texto)
    }
}

// MARK: Formato

@Composable
private fun EscolhaFormato(escolhido: FormatoExportacao, aoEscolher: (FormatoExportacao) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier.fillMaxWidth().selectableGroup(),
    ) {
        OpcaoFormato("PDF", "com as fotos", escolhido == FormatoExportacao.PDF, Modifier.weight(1f)) {
            aoEscolher(FormatoExportacao.PDF)
        }
        OpcaoFormato("CSV", "planilha", escolhido == FormatoExportacao.CSV, Modifier.weight(1f)) {
            aoEscolher(FormatoExportacao.CSV)
        }
    }
}

@Composable
private fun OpcaoFormato(titulo: String, detalhe: String, escolhido: Boolean, modifier: Modifier, aoTocar: () -> Unit) {
    val forma = RoundedCornerShape(Raio.lista + 4.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .clip(forma)
            .background(coresTema.superficie)
            .then(if (escolhido) Modifier.border(2.dp, coresTema.marca, forma) else Modifier)
            .selectable(selected = escolhido, onClick = aoTocar, role = Role.RadioButton)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(horizontal = Espaco.g, vertical = Espaco.m + 2.dp),
    ) {
        Text(titulo, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = coresTema.texto)
        Text(detalhe, fontSize = 15.sp, color = coresTema.textoFraco)
    }
}

// MARK: Rodapé

@Composable
private fun Rodape(estado: EstadoFecharViagem, aoGerar: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .background(coresTema.fundo)
            .padding(horizontal = Espaco.g + 2.dp, vertical = Espaco.p)
            .larguraLegivel(),
    ) {
        BotaoPrincipalCarregando(
            titulo = "Gerar e compartilhar",
            carregando = estado.exportando,
            onClick = aoGerar,
            enabled = estado.podeGerar,
            modifier = Modifier.fillMaxWidth(),
        )
        if (estado.semFoto > 0) {
            Text(
                "Dá para gerar mesmo com pendências; elas aparecem marcadas.",
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                textAlign = TextAlign.Center,
            )
        }
    }
}
