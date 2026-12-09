package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema

/**
 * A cortina do bloqueio do app (o `LockScreenView` do Safeel Android), na raiz
 * do `setContent`, por cima da navegação inteira.
 *
 * - O [conteudo] **nunca sai da composição**: trancar e destrancar não perde
 *   o que estava aberto nem o que foi digitado (o rascunho do "Lançar", um
 *   diálogo aberto). Enquanto trancado, ele fica sem semântica: o TalkBack e
 *   a árvore de acessibilidade não leem nenhum gasto por baixo.
 * - Duas camadas opacas: uma na própria janela (cobre já no primeiro quadro)
 *   e um `Dialog` de tela cheia composto por último, que fica acima das
 *   janelas que o app já tinha aberto (`AlertDialog`, menus).
 * - "Voltar" manda o app para o fundo ([aoVoltar]); não destranca.
 */
@Composable
fun BloqueioView(
    trancado: Boolean,
    aoDesbloquear: () -> Unit,
    aoVoltar: () -> Unit,
    conteudo: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (trancado) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            conteudo()
        }
        if (trancado) {
            // A camada da própria janela: opaca e sem deixar toque passar para baixo.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(coresTema.fundo)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            while (true) {
                                val evento = awaitPointerEvent(PointerEventPass.Initial)
                                evento.changes.forEach { it.consume() }
                                if (evento.changes.none { it.pressed }) break
                            }
                        }
                    }
                    .clearAndSetSemantics {},
            )
            Dialog(
                onDismissRequest = aoVoltar,
                properties = DialogProperties(
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                Cortina(aoDesbloquear)
            }
        }
    }
}

/** Os textos da cortina. */
object TextosBloqueio {
    const val TITULO = "SoftSpend bloqueado"
    const val MENSAGEM = "Desbloqueie para ver seus gastos."
    const val BOTAO = "Desbloquear"
}

@Composable
private fun Cortina(aoDesbloquear: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(coresTema.fundo)
            .padding(horizontal = Espaco.g + 2.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Espaco.m),
            modifier = Modifier.larguraLegivel(),
        ) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = null,
                tint = coresTema.marca,
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = TextosBloqueio.TITULO,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.texto,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = TextosBloqueio.MENSAGEM,
                fontSize = 17.sp,
                color = coresTema.textoFraco,
                textAlign = TextAlign.Center,
            )
            BotaoPrincipal(
                titulo = TextosBloqueio.BOTAO,
                onClick = aoDesbloquear,
                modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
            )
        }
    }
}
