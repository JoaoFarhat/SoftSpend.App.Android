package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.LinksLegais
import br.com.softspend.app.componentes.iniciaisDoNome
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.services.NotificacoesDoAparelho
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.PerfilViewModel

/**
 * Perfil e ajustes (`PerfilView.swift` do iOS, docs/telas-android.md §7.8):
 * cabeçalho com as iniciais, "Conta", "Preferências" (só o Tema na fase 4),
 * "Sobre", "Sair da conta" e "Excluir conta", com os mesmos textos e a mesma
 * confirmação do iOS ("App Store" vira "Play Store" e "Safari" vira
 * "navegador", na regra do "iPhone"→"celular").
 *
 * Sair é o `logout()` do `AuthService`: limpa a sessão local na hora e não
 * depende de rede; fica desligado enquanto a exclusão está em andamento.
 * Excluir roda no escopo do `AuthService` (sobrevive a girar a tela e a
 * voltar); falhou, o alerta "Erro ao excluir conta" e a sessão continua.
 */
@Composable
fun PerfilView(vm: PerfilViewModel, aoVoltar: () -> Unit, aoAbrirAtalho: () -> Unit = {}) {
    val estado by vm.estado.collectAsState()
    val abrirLink = LocalUriHandler.current

    // Voltou das configurações do Android (ou de outro app): relê se as notificações estão ligadas.
    LifecycleResumeEffect(vm) {
        vm.reconferirNotificacoes()
        onPauseOrDispose {}
    }

    Column(modifier = Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Perfil e ajustes", aoVoltar = aoVoltar)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g + 2.dp)
                .padding(bottom = Espaco.g + 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.larguraLegivel()) {
                Cabecalho(nome = estado.nome, email = estado.email)

                Secao("Conta")
                Grupo {
                    LinhaValor("Nome", estado.nome.ifEmpty { "—" })
                    Divisoria()
                    LinhaValor("E-mail", estado.email.ifEmpty { "—" })
                    Divisoria()
                    LinhaValor("Senha", "••••••••", valorAcessivel = "oculta")
                }

                Secao("Preferências")
                Grupo {
                    // "Avisos de diária" vem antes da leitura automática, como no iOS.
                    if (estado.temAvisos) {
                        LinhaInterruptor("Avisos de diária", ligado = estado.avisosAtivos, aoMudar = vm::mudarAvisos)
                        Divisoria()
                    }
                    if (estado.temLembrete) {
                        LinhaInterruptor(
                            titulo = TextosPerfil.LEMBRETE_FIM_DO_DIA,
                            ligado = estado.lembreteAtivo,
                            aoMudar = vm::mudarLembrete,
                            apoio = TextosPerfil.LEMBRETE_FIM_DO_DIA_APOIO,
                        )
                        Divisoria()
                    }
                    // A ajuda do atalho (fase 6b), no lugar do "Apple Pay (atalho)" do iOS.
                    LinhaNavegacao("Atalho Registrar gasto", aoTocar = aoAbrirAtalho)
                    Divisoria()
                    LinhaInterruptor(
                        titulo = "Leitura automática (comprovante e fatura)",
                        ligado = estado.leituraAutomatica,
                        aoMudar = vm::mudarLeituraAutomatica,
                    )
                    Divisoria()
                    LinhaTema(estado.tema, aoEscolher = vm::escolherTema)
                }
                if (estado.temAvisos) {
                    NotaDosAvisos(desligadas = estado.notificacoesDesligadas)
                }
                Text(
                    text = "Ligada, a foto ou o arquivo (comprovante ou fatura do cartão) é enviado para um serviço " +
                        "de leitura (Claude (Anthropic)).",
                    fontSize = 13.sp,
                    color = coresTema.textoFraco,
                    modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.p),
                )

                // O bloqueio do app (decisão de 08/12, só no Android por enquanto).
                if (estado.temBloqueio) {
                    Spacer(Modifier.height(Espaco.g))
                    Grupo {
                        LinhaInterruptor(
                            titulo = TextosPerfil.BLOQUEAR_APP,
                            ligado = estado.bloqueioAtivo,
                            aoMudar = vm::mudarBloqueio,
                            habilitado = estado.bloqueioAtivo || !estado.semTravaNoCelular,
                        )
                    }
                    Text(
                        text = when {
                            estado.semTravaNoCelular && estado.bloqueioAtivo -> TextosPerfil.BLOQUEAR_APP_SEM_TRAVA_LIGADO
                            estado.semTravaNoCelular -> TextosPerfil.BLOQUEAR_APP_SEM_TRAVA
                            else -> TextosPerfil.BLOQUEAR_APP_APOIO
                        },
                        fontSize = 13.sp,
                        color = coresTema.textoFraco,
                        modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.p),
                    )
                }

                Secao("Sobre")
                Grupo {
                    LinhaLink("Termos de Uso") { abrirLink.openUri(LinksLegais.termos) }
                    Divisoria()
                    LinhaLink("Política de Privacidade") { abrirLink.openUri(LinksLegais.privacidade) }
                    Divisoria()
                    LinhaLink("Suporte") { abrirLink.openUri(LinksLegais.suporte) }
                }
                Text(
                    text = "Termos, privacidade e ajuda abrem no navegador.",
                    fontSize = 13.sp,
                    color = coresTema.textoFraco,
                    modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.p),
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(Espaco.g),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp),
                ) {
                    TextButton(
                        onClick = vm::sair,
                        enabled = !estado.carregando,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            "Sair da conta",
                            fontSize = 17.sp,
                            color = coresTema.estouro.copy(alpha = if (estado.carregando) 0.45f else 1f),
                        )
                    }
                    TextButton(
                        onClick = vm::pedirExclusao,
                        enabled = !estado.carregando,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Espaco.p),
                        ) {
                            if (estado.carregando) {
                                CircularProgressIndicator(
                                    color = coresTema.textoFraco,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Text("Excluir conta", fontSize = 13.sp, color = coresTema.textoFraco)
                        }
                    }
                }
            }
        }
    }

    // O `confirmationDialog` do iOS: mesmo título, mesma mensagem (com
    // "Play Store" no lugar de "App Store"), mesma ação destrutiva.
    if (estado.confirmandoExclusao) {
        QuandoDestrancado {
            AlertDialog(
                onDismissRequest = vm::cancelarExclusao,
                title = { Text("Excluir conta permanentemente?") },
                text = {
                    Text(
                        "Todos os seus dados, ciclos e gastos serão apagados. Esta ação não pode ser desfeita.\n\n" +
                            "Excluir a conta não cancela uma assinatura da Play Store.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = vm::confirmarExclusao) {
                        Text("Excluir minha conta", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = vm::cancelarExclusao) {
                        Text("Cancelar", color = coresTema.marcaTexto)
                    }
                },
            )
        }
    }

    // O `errorManager?.show` do iOS: a exclusão falhou, a sessão continua.
    DialogoDeErro(erro = estado.erro, aoFechar = vm::erroLido)
}

/** Textos da linha "Bloquear o app". */
object TextosPerfil {
    /** O lembrete de fim do dia, com o texto de apoio igual ao do iPhone. */
    const val LEMBRETE_FIM_DO_DIA = "Lembrete de fim do dia"
    const val LEMBRETE_FIM_DO_DIA_APOIO = "Avisa às 20h se o dia da viagem ficou sem gasto"
    const val BLOQUEAR_APP = "Bloquear o app"
    const val BLOQUEAR_APP_APOIO = "Pede a digital, o rosto ou a senha do celular ao abrir o SoftSpend."
    /** Regra 2: o celular sem bloqueio de tela e a chave desligada (a chave fica apagada). */
    const val BLOQUEAR_APP_SEM_TRAVA = "Ligue o bloqueio de tela do celular para usar esta opção."

    /** Regra 2: a chave ligada continua ligada, mas o app abre sem pedir enquanto o celular não tem trava. */
    const val BLOQUEAR_APP_SEM_TRAVA_LIGADO =
        "O celular está sem bloqueio de tela: o SoftSpend abre sem pedir até você ligar de novo."
}

// MARK: Partes (mesmo desenho do PerfilView.swift)

@Composable
private fun Cabecalho(nome: String, email: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Espaco.p),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Espaco.p)
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(bottom = 4.dp)
                .size(80.dp)
                .background(coresTema.marcaFundo, CircleShape)
                .clearAndSetSemantics {},
        ) {
            Text(
                text = iniciaisDoNome(nome),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = coresTema.marcaTexto,
            )
        }
        Text(
            text = nome.ifEmpty { "Usuário" },
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = coresTema.texto,
            textAlign = TextAlign.Center,
        )
        if (email.isNotEmpty()) {
            Text(text = email, fontSize = 15.sp, color = coresTema.textoFraco, textAlign = TextAlign.Center)
        }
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

/** "Rótulo valor" numa linha só, um elemento de acessibilidade; o valor corta no meio. */
@Composable
private fun LinhaValor(titulo: String, valor: String, valorAcessivel: String? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(horizontal = Espaco.g)
            .then(
                if (valorAcessivel != null) {
                    Modifier.clearAndSetSemantics { contentDescription = "$titulo, $valorAcessivel" }
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                },
            ),
    ) {
        Text(text = titulo, fontSize = 17.sp, color = coresTema.texto)
        Text(
            text = valor,
            fontSize = 17.sp,
            color = coresTema.textoFraco,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Uma linha com interruptor (o `linhaToggle` do iOS): a linha inteira é o
 * alvo de toque e um nó só para o TalkBack ("Leitura automática…, ligado").
 */
@Composable
private fun LinhaInterruptor(
    titulo: String,
    ligado: Boolean,
    aoMudar: (Boolean) -> Unit,
    habilitado: Boolean = true,
    /** Uma linha de apoio embaixo do título (lida junto pelo TalkBack). */
    apoio: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .toggleable(value = ligado, enabled = habilitado, role = Role.Switch, onValueChange = aoMudar)
            .padding(horizontal = Espaco.g, vertical = Espaco.p),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                titulo,
                fontSize = 17.sp,
                color = coresTema.texto.copy(alpha = if (habilitado) 1f else 0.45f),
            )
            if (apoio != null) {
                Text(apoio, fontSize = 13.sp, color = coresTema.textoFraco)
            }
        }
        Switch(
            checked = ligado,
            onCheckedChange = null,
            enabled = habilitado,
            colors = SwitchDefaults.colors(
                checkedThumbColor = coresTema.sobreCor,
                checkedTrackColor = coresTema.marcaBotao,
            ),
        )
    }
}

/**
 * A nota de "Avisos de diária" (docs/open-finance-e-atalhos-android.md §3.3) e,
 * com as notificações desligadas no Android, o botão "Abrir configurações".
 */
@Composable
private fun NotaDosAvisos(desligadas: Boolean) {
    val contexto = LocalContext.current
    Column(modifier = Modifier.padding(horizontal = Espaco.p).padding(top = Espaco.p)) {
        Text(
            text = "Os avisos saem quando você salva um gasto de hoje.",
            fontSize = 13.sp,
            color = coresTema.textoFraco,
        )
        if (desligadas) {
            Text(
                text = "As notificações estão desligadas nas configurações do Android.",
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = 4.dp),
            )
            TextButton(
                onClick = {
                    runCatching { contexto.startActivity(NotificacoesDoAparelho.intentConfiguracoes(contexto)) }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Abrir configurações", fontSize = 15.sp, color = coresTema.marcaTexto)
            }
        }
    }
}

/** "Tema" com o menu Automático / Claro / Escuro (o `Picker` em menu do iOS). */
@Composable
private fun LinhaTema(tema: PreferenciaTema, aoEscolher: (PreferenciaTema) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .clickable(role = Role.Button) { aberto = true }
                .clearAndSetSemantics {
                    contentDescription = "Tema, ${tema.nome}"
                    role = Role.Button
                }
                .padding(horizontal = Espaco.g),
        ) {
            Text("Tema", fontSize = 17.sp, color = coresTema.texto)
            Spacer(Modifier.weight(1f).width(Espaco.p))
            Text(tema.nome, fontSize = 17.sp, color = coresTema.textoFraco)
            Icon(
                Icons.Filled.UnfoldMore,
                contentDescription = null,
                tint = coresTema.textoFraco,
                modifier = Modifier.padding(start = 4.dp).size(18.dp),
            )
        }
        QuandoDestrancado {
            DropdownMenu(expanded = aberto, onDismissRequest = { aberto = false }) {
                for (opcao in PreferenciaTema.entries) {
                    DropdownMenuItem(
                        text = { Text(opcao.nome) },
                        onClick = {
                            aberto = false
                            aoEscolher(opcao)
                        },
                        trailingIcon = {
                            if (opcao == tema) Icon(Icons.Filled.Check, contentDescription = null, tint = coresTema.marcaTexto)
                        },
                        modifier = Modifier.semantics { if (opcao == tema) contentDescription = "${opcao.nome}, escolhido" },
                    )
                }
            }
        }
    }
}

/** Uma linha que abre outra tela do app (o `NavigationLink` do iOS): seta para a direita. */
@Composable
private fun LinhaNavegacao(titulo: String, aoTocar: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(role = Role.Button, onClick = aoTocar)
            .padding(horizontal = Espaco.g),
    ) {
        Text(titulo, fontSize = 17.sp, color = coresTema.texto, modifier = Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = coresTema.textoFraco,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Uma linha de "Sobre": abre o navegador. */
@Composable
private fun LinhaLink(titulo: String, aoTocar: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(role = Role.Button, onClick = aoTocar)
            .padding(horizontal = Espaco.g),
    ) {
        Text(titulo, fontSize = 17.sp, color = coresTema.texto, modifier = Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = coresTema.textoFraco,
            modifier = Modifier.size(18.dp),
        )
    }
}
