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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema
import kotlinx.coroutines.launch

/**
 * Perfil provisório (`PerfilView.swift` do iOS, só a parte de conta — a de
 * verdade, com assinatura e preferências, vem na fase 4): cabeçalho com
 * iniciais, "Conta" (nome, e-mail, senha oculta), "Sair da conta" e
 * "Excluir conta", com os mesmos textos e a mesma confirmação do iOS
 * ("App Store" vira "Play Store", na regra do "iPhone"→"celular").
 *
 * Sair é o `logout()` do [AuthService]: limpa a sessão local na hora e a
 * revogação sai em segundo plano — não depende de rede. Excluir é o
 * `deleteAccount()`: `DELETE /auth/conta` e, só se der certo, a limpeza
 * local; falhou, o erro aparece no alerta "Erro ao excluir conta" (o
 * `errorManager` do iOS) e a sessão continua.
 */
@Composable
fun PerfilView(authService: AuthService, aoVoltar: () -> Unit) {
    val estado by authService.estado.collectAsState()
    val escopo = rememberCoroutineScope()
    var confirmarExclusao by rememberSaveable { mutableStateOf(false) }

    val nome = estado.usuarioAtual?.nome.orEmpty()
    val email = estado.usuarioAtual?.email.orEmpty()

    Column(modifier = Modifier.fillMaxSize().background(coresTema.fundo)) {
        // A volta para a tela inicial, no desenho da barra da RedefinirSenhaView.
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = aoVoltar) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = coresTema.marcaTexto,
                )
                Text(
                    text = "Início",
                    fontSize = 17.sp,
                    color = coresTema.marcaTexto,
                    modifier = Modifier.semantics { contentDescription = "Voltar para o início" },
                )
            }
            // O `navigationTitle` do iOS.
            Text(
                text = "Perfil e ajustes",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = coresTema.texto,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = Espaco.g)
                    .semantics { heading() },
                textAlign = TextAlign.End,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g + 2.dp)
                .padding(bottom = Espaco.g + 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.larguraLegivel()) {
                Cabecalho(nome = nome, email = email)

                Secao("Conta")
                Grupo {
                    LinhaValor("Nome", nome.ifEmpty { "—" })
                    Divisoria()
                    LinhaValor("E-mail", email.ifEmpty { "—" })
                    Divisoria()
                    LinhaValor("Senha", "••••••••")
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(Espaco.g),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp),
                ) {
                    TextButton(onClick = { authService.logout() }) {
                        Text("Sair da conta", fontSize = 17.sp, color = coresTema.estouro)
                    }
                    TextButton(
                        onClick = { confirmarExclusao = true },
                        enabled = !estado.carregando,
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
    if (confirmarExclusao) {
        AlertDialog(
            onDismissRequest = { confirmarExclusao = false },
            title = { Text("Excluir conta permanentemente?") },
            text = {
                Text(
                    "Todos os seus dados, ciclos e gastos serão apagados. Esta ação não pode ser desfeita.\n\n" +
                        "Excluir a conta não cancela uma assinatura da Play Store.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmarExclusao = false
                        escopo.launch { authService.deleteAccount() }
                    },
                ) {
                    Text("Excluir minha conta", color = coresTema.estouro)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmarExclusao = false }) {
                    Text("Cancelar")
                }
            },
        )
    }

    // O `errorManager?.show` do iOS: a exclusão falhou, a sessão continua.
    estado.mensagemDeErro?.let { erro ->
        AlertDialog(
            onDismissRequest = { authService.limparErro() },
            title = { Text("Erro ao excluir conta") },
            text = { Text(erro) },
            confirmButton = {
                TextButton(onClick = { authService.limparErro() }) {
                    Text("OK")
                }
            },
        )
    }
}

// MARK: Partes (mesmo desenho do PerfilView.swift)

/// Duas primeiras letras do nome, como o `UsuarioMenu.iniciais` do iOS.
private fun iniciaisDe(nome: String): String =
    nome.trim().take(2).uppercase().ifEmpty { "?" }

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
                .background(coresTema.marcaFundo, CircleShape),
        ) {
            Text(
                text = iniciaisDe(nome),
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
            Text(text = email, fontSize = 15.sp, color = coresTema.textoFraco)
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
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(coresTema.superficie, RoundedCornerShape(Raio.lista)),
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
private fun LinhaValor(titulo: String, valor: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Espaco.m),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(horizontal = Espaco.g)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(text = titulo, fontSize = 17.sp, color = coresTema.texto)
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = valor,
            fontSize = 17.sp,
            color = coresTema.textoFraco,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
