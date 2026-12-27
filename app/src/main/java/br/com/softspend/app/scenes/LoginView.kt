package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoAcesso
import br.com.softspend.app.componentes.SimboloBilhete
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import kotlinx.coroutines.launch

/**
 * Tela 1: entrar (`LoginView.swift` do iOS). Logo, frase, e-mail, senha,
 * "Entrar" e o caminho para criar conta.
 *
 * [aoCriarConta] abre o cadastro; [aoEsqueciSenha] abre o "Esqueci minha
 * senha" com o e-mail já digitado; [emailExterno] é o e-mail que o cadastro
 * devolve em "Entrar com este e-mail" (preenche o campo e limpa a senha,
 * consumido por [onEmailExternoConsumido]).
 */
@Composable
fun LoginView(
    authService: AuthService,
    aoCriarConta: () -> Unit,
    aoEsqueciSenha: (String) -> Unit,
    emailExterno: String? = null,
    onEmailExternoConsumido: () -> Unit = {},
    emailInicial: String = "",
    senhaInicial: String = "",
) {
    val estado by authService.estado.collectAsState()
    val escopo = rememberCoroutineScope()
    val foco = LocalFocusManager.current

    var email by rememberSaveable { mutableStateOf(emailInicial) }
    // Senha é segredo: `rememberSaveable` a serializaria para o sistema.
    var senha by remember { mutableStateOf(senhaInicial) }

    // O e-mail que o cadastro devolveu ("Entrar com este e-mail" /
    // "Esqueci minha senha" com conta): preenche e limpa a senha, uma vez.
    LaunchedEffect(emailExterno) {
        if (emailExterno != null) {
            email = emailExterno
            senha = ""
            onEmailExternoConsumido()
        }
    }

    val bloqueado = estado.carregando || email.isEmpty() || senha.isEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(coresTema.fundo)
            .verticalScroll(rememberScrollState())
            .pointerInput(Unit) { detectTapGestures { foco.clearFocus() } }
            .padding(horizontal = Espaco.g + 8.dp)
            .padding(bottom = Espaco.g),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(modifier = Modifier.larguraLegivel()) {
            Spacer(modifier = Modifier.height(120.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Espaco.m),
                modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            ) {
                SimboloBilhete(largura = 40.dp)
                Text(
                    text = "SoftSpend",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = coresTema.texto,
                )
            }

            Text(
                text = "Os gastos da viagem a trabalho, no controle.",
                fontSize = 20.sp,
                color = coresTema.textoFraco,
                modifier = Modifier.padding(top = Espaco.m),
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.g),
                modifier = Modifier.padding(top = 48.dp),
            ) {
                CampoAcesso(
                    rotulo = "E-mail",
                    valor = email,
                    onValorChange = { email = it },
                    teclado = KeyboardType.Email,
                    tipoDeConteudo = ContentType.EmailAddress + ContentType.Username,
                    acaoDoTeclado = ImeAction.Next,
                )
                CampoAcesso(
                    rotulo = "Senha",
                    valor = senha,
                    onValorChange = { senha = it },
                    seguro = true,
                    teclado = KeyboardType.Password,
                    tipoDeConteudo = ContentType.Password,
                    acaoDoTeclado = ImeAction.Done,
                )
            }

            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = {
                        authService.limparErro()
                        senha = ""
                        aoEsqueciSenha(email.trim())
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Esqueceu a senha?",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = coresTema.marcaTexto,
                    )
                }
            }

            AnunciarErroDeEntrada(
                texto = estado.mensagemDeErro,
                tentativa = estado.tentativasComErro,
            )

            estado.mensagemDeErro?.let { erro ->
                Text(
                    text = erro,
                    fontSize = 13.sp,
                    color = coresTema.estouro,
                    modifier = Modifier.padding(top = Espaco.m, start = Espaco.g + 4.dp, end = Espaco.g + 4.dp),
                )
            }

            BotaoPrincipalCarregando(
                titulo = "Entrar",
                carregando = estado.carregando,
                enabled = !bloqueado,
                onClick = {
                    foco.clearFocus()
                    escopo.launch { authService.login(email = email, senha = senha) }
                },
                modifier = Modifier.padding(top = Espaco.g + 4.dp),
            )

            TextButton(
                onClick = {
                    // O `mensagemDeErro` é um só para as duas telas: o erro do login não vai junto.
                    authService.limparErro()
                    aoCriarConta()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Espaco.g + 8.dp)
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = coresTema.textoFraco)) { append("Não tem conta? ") }
                        withStyle(SpanStyle(color = coresTema.marcaTexto, fontWeight = FontWeight.SemiBold)) {
                            append("Criar conta")
                        }
                    },
                    fontSize = 17.sp,
                )
            }
        }
    }
}
