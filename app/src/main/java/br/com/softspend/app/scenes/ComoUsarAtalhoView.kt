package br.com.softspend.app.scenes

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.app.sugerirBlocoNasConfiguracoesRapidas
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/**
 * "Atalho Registrar gasto" (fase 6b, docs/open-finance-e-atalhos-android.md
 * §4.2): a ajuda curta que no iOS é o `ComoLigarApplePayView`. No Android não
 * há automação de pagamento: a pessoa abre o formulário pelo atalho do ícone
 * ou pelo bloco das Configurações rápidas. O botão de sugerir o bloco só
 * aparece no Android 13 em diante (antes disso o app não consegue pedir).
 */
@Composable
fun ComoUsarAtalhoView(aoVoltar: () -> Unit, versaoSdk: Int = Build.VERSION.SDK_INT) {
    val contexto = LocalContext.current
    var blocoAdicionado by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Atalho Registrar gasto", aoVoltar = aoVoltar)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g + 2.dp)
                .padding(bottom = Espaco.g + 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.larguraLegivel()) {
                Text(
                    text = "Registre uma compra em segundos, sem abrir o app: digite o valor e, se quiser, o estabelecimento.",
                    fontSize = 17.sp,
                    color = coresTema.textoFraco,
                    modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.p),
                )

                Secao("Como usar")
                Grupo {
                    Passo(1, "**Segure o ícone do SoftSpend** na tela inicial e toque em **Registrar gasto**. Dá para arrastar o atalho para a tela inicial.")
                    Divisoria()
                    Passo(2, "Ou use o bloco **Registrar gasto** das **Configurações rápidas**: puxe o painel do topo da tela, toque no **lápis** e arraste o bloco para cima.")
                    Divisoria()
                    Passo(3, "Digite o **valor** e, se quiser, o **estabelecimento**. Toque em **Registrar**.")
                }
                if (versaoSdk >= Build.VERSION_CODES.TIRAMISU) {
                    if (blocoAdicionado) {
                        Text(
                            text = "O bloco está nas Configurações rápidas.",
                            fontSize = 15.sp,
                            color = coresTema.textoFraco,
                            modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.m),
                        )
                    } else {
                        BotaoSecundario(
                            titulo = "Adicionar às Configurações rápidas",
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    runCatching {
                                        sugerirBlocoNasConfiguracoesRapidas(contexto) { ficou -> if (ficou) blocoAdicionado = true }
                                    }
                                }
                            },
                            modifier = Modifier.padding(top = Espaco.m),
                        )
                    }
                }

                Secao("O que esperar")
                Grupo {
                    Item("Com uma viagem em andamento, o gasto entra **no dia de hoje** dela.")
                    Divisoria()
                    Item("Sem viagem hoje, a compra fica guardada e aparece no **Início** em \"compras esperando uma viagem\", para você lançar depois.")
                    Divisoria()
                    Item("Funciona **sem internet**: o gasto sobe quando a conexão voltar, como qualquer gasto.")
                    Divisoria()
                    Item("O app escolhe a categoria pelo nome do local; confira e troque se precisar.")
                    Divisoria()
                    Item("A mesma compra registrada duas vezes em menos de 1 minuto conta **uma vez só**.")
                    Divisoria()
                    Item("Com o celular travado, o bloco pede o desbloqueio antes de abrir.")
                }
            }
        }
    }
}

/** Texto com trechos em **negrito** (o `LocalizedStringKey` com Markdown do iOS). */
private fun comNegrito(texto: String): AnnotatedString = buildAnnotatedString {
    texto.split("**").forEachIndexed { i, trecho ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(trecho) } else append(trecho)
    }
}

@Composable
private fun Secao(titulo: String) {
    Text(
        text = titulo,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = coresTema.texto,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.p)
            .padding(top = 28.dp, bottom = Espaco.m)
            .semantics { heading() },
    )
}

@Composable
private fun Grupo(conteudo: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Raio.lista))
            .background(coresTema.superficie),
    ) {
        conteudo()
    }
}

@Composable
private fun Divisoria() {
    Box(
        modifier = Modifier
            .padding(start = Espaco.g)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(coresTema.borda),
    )
}

@Composable
private fun Passo(numero: Int, texto: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.g, vertical = Espaco.m)
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .background(coresTema.marcaFundo, CircleShape)
                .clearAndSetSemantics {},
        ) {
            Text("$numero", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = coresTema.marcaTexto)
        }
        Text(comNegrito(texto), fontSize = 17.sp, color = coresTema.texto)
    }
}

@Composable
private fun Item(texto: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Espaco.g, vertical = Espaco.m)
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            modifier = Modifier
                .padding(top = 9.dp)
                .size(5.dp)
                .background(coresTema.textoFraco, CircleShape)
                .clearAndSetSemantics {},
        )
        Text(comNegrito(texto), fontSize = 17.sp, color = coresTema.texto)
    }
}
