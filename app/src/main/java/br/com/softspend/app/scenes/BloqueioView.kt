package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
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

/** Verdadeiro no conteúdo coberto pela cortina; falso fora dela ou sem bloqueio na entrada. */
val LocalBloqueado = compositionLocalOf { false }

/**
 * Compõe uma janela própria do app (`AlertDialog`, `DropdownMenu`, folha) só
 * enquanto destrancado. A tela continua composta e guarda o estado; trancado,
 * a janela não existe — nem acima da cortina nem na árvore do TalkBack.
 */
@Composable
fun QuandoDestrancado(conteudo: @Composable () -> Unit) {
    if (!LocalBloqueado.current) conteudo()
}

/**
 * A cortina do bloqueio do app (o `LockScreenView` do Safeel Android), na raiz
 * do `setContent`, por cima da navegação inteira.
 *
 * - O [conteudo] **nunca sai da composição**: trancar e destrancar não perde
 *   o que estava aberto nem o que foi digitado (o rascunho do "Lançar", um
 *   diálogo aberto). Enquanto trancado, ele fica sem semântica: o TalkBack e
 *   a árvore de acessibilidade não leem nenhum gasto por baixo.
 * - Duas camadas opacas: uma na própria janela (cobre já no primeiro quadro)
 *   e um `Dialog` de tela cheia composto por último. As outras janelas do app
 *   ficam fora da composição enquanto está trancado ([QuandoDestrancado]).
 * - "Voltar" manda o app para o fundo ([aoVoltar]); não destranca.
 * - "Sair da conta" ([aoSair], o `logout()`, que desliga o bloqueio) leva ao
 *   "Entrar": quem perdeu o acesso ao desbloqueio não fica preso fora do app.
 */
@Composable
fun BloqueioView(
    trancado: Boolean,
    aoDesbloquear: () -> Unit,
    aoVoltar: () -> Unit,
    aoSair: () -> Unit,
    conteudo: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (trancado) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            CompositionLocalProvider(LocalBloqueado provides trancado) {
                conteudo()
            }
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
                Cortina(aoDesbloquear, aoSair)
            }
        }
    }
}

/** Os textos da cortina (regras 4 e 5). */
object TextosBloqueio {
    const val TITULO = "SoftSpend bloqueado"
    const val BOTAO = "Desbloquear"
    const val SAIR = "Sair da conta"
}

@Composable
private fun Cortina(aoDesbloquear: () -> Unit, aoSair: () -> Unit) {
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
            BotaoPrincipal(
                titulo = TextosBloqueio.BOTAO,
                onClick = aoDesbloquear,
                modifier = Modifier.fillMaxWidth().padding(top = Espaco.m),
            )
            TextButton(onClick = aoSair, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(TextosBloqueio.SAIR, fontSize = 17.sp, color = coresTema.estouro)
            }
        }
    }
}
