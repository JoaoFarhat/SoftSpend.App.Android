package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoAcesso
import br.com.softspend.app.componentes.LinksLegais
import br.com.softspend.app.componentes.RequisitosSenha
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.RegraSenha
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import java.security.MessageDigest
import java.text.Normalizer
import kotlinx.coroutines.launch

/**
 * `username` do cadastro, derivado do e-mail (o campo "Nome de usuário" saiu
 * da tela, mas o servidor ainda exige `username`, de 3 a 50 caracteres e
 * único) — `usernameDoEmail` do `RegisterView.swift` do iOS.
 *
 * Parte antes do "@" (sem acento, em minúsculas, só letras, números, "." e
 * "_", cortada para caber) + "_" + os 6 primeiros hex do SHA-256 do e-mail
 * inteiro (sem espaços em volta, minúsculo). O sufixo separa e-mails com a
 * mesma parte local em domínios diferentes ("joao@empresa.com" ×
 * "joao@gmail.com") e é sempre o mesmo para o mesmo e-mail.
 */
fun usernameDoEmail(email: String): String {
    val normal = email.trim().lowercase()
    val local = normal.split("@", limit = 2).firstOrNull().orEmpty()

    val filtrado = Normalizer.normalize(local, Normalizer.Form.NFD)
        .replace("\\p{M}+".toRegex(), "")
        .lowercase()
        .filter { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' }

    val hash = MessageDigest.getInstance("SHA-256").digest(normal.toByteArray(Charsets.UTF_8))
    val sufixo = hash.joinToString("") { "%02x".format(it) }.take(6)

    // 50 = base + "_" + 6 hex. Sem base, "usuario" (o total fica sempre entre 3 e 50).
    val base = filtrado.ifEmpty { "usuario" }.take(50 - 1 - sufixo.length)
    return "${base}_$sufixo"
}

/**
 * Tela 2: criar conta (`RegisterView.swift` do iOS). Nome, e-mail, senha e
 * confirmação; o `username` sai do e-mail. [aoVoltar] fecha a tela (o
 * "< Entrar" e o voltar do aparelho); [aoEntrarComEmail] volta ao login com
 * o e-mail preenchido e [aoEsqueciSenha] abre a redefinição (quando o e-mail
 * já tem conta).
 */
@Composable
fun RegisterView(
    authService: AuthService,
    aoVoltar: () -> Unit,
    aoEntrarComEmail: ((String) -> Unit)? = null,
    aoEsqueciSenha: ((String) -> Unit)? = null,
    nomeInicial: String = "",
    emailInicial: String = "",
    senhaInicial: String = "",
) {
    val estado by authService.estado.collectAsState()
    val escopo = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose { authService.limparErro() }
    }

    var nome by rememberSaveable { mutableStateOf(nomeInicial) }
    var email by rememberSaveable { mutableStateOf(emailInicial) }
    // Senhas são segredo: `rememberSaveable` as serializaria para o sistema.
    var senha by remember { mutableStateOf(senhaInicial) }
    var confirmarSenha by remember { mutableStateOf(senhaInicial) }

    val regra = RegraSenha(senha)
    val emailAparado = email.trim()
    val senhaValida = regra.valida
    val isFormValid = nome.isNotEmpty() && email.isNotEmpty() && senhaValida && senha == confirmarSenha
    val bloqueado = estado.carregando || !isFormValid

    Column(modifier = Modifier.fillMaxSize().background(coresTema.fundo)) {
        // O "< Entrar" do topo (toolbar de navigation bar do iOS).
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = aoVoltar, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = coresTema.marcaTexto,
                )
                Text(
                    text = "Entrar",
                    fontSize = 17.sp,
                    color = coresTema.marcaTexto,
                    modifier = Modifier.semantics { contentDescription = "Voltar para entrar" },
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g + 4.dp, vertical = Espaco.p),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.g),
                modifier = Modifier.larguraLegivel(),
            ) {
                Text(
                    text = "Criar conta",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = coresTema.texto,
                    modifier = Modifier
                        .padding(bottom = Espaco.p)
                        .semantics { heading() },
                )

                CampoAcesso(
                    rotulo = "Nome completo",
                    valor = nome,
                    onValorChange = { nome = it },
                    tipoDeConteudo = ContentType.PersonFullName,
                    acaoDoTeclado = ImeAction.Next,
                )

                CampoAcesso(
                    rotulo = "E-mail",
                    valor = email,
                    onValorChange = {
                        email = it
                        // O aviso "já tem conta" era do e-mail anterior.
                        if (authService.emailJaCadastrado) authService.limparErro()
                    },
                    teclado = KeyboardType.Email,
                    tipoDeConteudo = ContentType.EmailAddress + ContentType.NewUsername,
                    acaoDoTeclado = ImeAction.Next,
                )

                CampoAcesso(
                    rotulo = "Senha",
                    valor = senha,
                    onValorChange = { senha = it },
                    seguro = true,
                    teclado = KeyboardType.Password,
                    tipoDeConteudo = ContentType.NewPassword,
                    acaoDoTeclado = ImeAction.Next,
                )

                // Os requisitos aparecem enquanto a senha não atende a todos.
                if (senha.isNotEmpty() && !senhaValida) {
                    RequisitosSenha(regra = regra)
                }

                CampoAcesso(
                    rotulo = "Confirmar senha",
                    valor = confirmarSenha,
                    onValorChange = { confirmarSenha = it },
                    seguro = true,
                    teclado = KeyboardType.Password,
                    tipoDeConteudo = ContentType.NewPassword,
                    acaoDoTeclado = ImeAction.Done,
                )

                if (confirmarSenha.isNotEmpty() && senha != confirmarSenha) {
                    Text("Senhas não conferem", fontSize = 13.sp, color = coresTema.estouro)
                }

                // Alinhada à borda dos campos, como no esboço.
                Text("Você entra com o e-mail e a senha.", fontSize = 13.sp, color = coresTema.textoFraco)

                AnunciarErroDeEntrada(
                    texto = estado.mensagemDeErro,
                    tentativa = estado.tentativasComErro,
                )

                estado.mensagemDeErro?.let { erro ->
                    Text(text = erro, fontSize = 13.sp, color = coresTema.estouro)
                }

                if (estado.emailJaCadastrado) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Espaco.g)) {
                        TextButton(
                            onClick = {
                                if (aoEntrarComEmail != null) aoEntrarComEmail(emailAparado) else aoVoltar()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Entrar com este e-mail", fontWeight = FontWeight.SemiBold)
                        }
                        if (aoEsqueciSenha != null) {
                            TextButton(
                                onClick = { aoEsqueciSenha(emailAparado) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Esqueci minha senha", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Espaco.g + 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BotaoPrincipalCarregando(
                titulo = "Criar conta",
                carregando = estado.carregando,
                enabled = !bloqueado,
                onClick = {
                    escopo.launch {
                        authService.register(nome = nome, username = usernameDoEmail(email), email = email, senha = senha)
                    }
                },
                modifier = Modifier
                    .larguraLegivel()
                    .padding(top = Espaco.p),
            )

            // Aceite exigido pela loja (docs/publicacao.md §2): os links abrem no navegador.
            Text(
                text = textoAceite,
                fontSize = 13.sp,
                color = coresTema.textoFraco,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .larguraLegivel()
                    .padding(horizontal = Espaco.g + 4.dp, vertical = Espaco.p),
            )
        }
    }
}

/** "Ao criar a conta, você concorda com os Termos de Uso e a Política de
 *  Privacidade." com os dois títulos como links (`LinksLegais`). */
private val textoAceite
    @Composable get() = buildAnnotatedString {
        append("Ao criar a conta, você concorda com os ")
        withLink(LinkAnnotation.Url(LinksLegais.termos)) {
            withStyle(SpanStyle(color = coresTema.marcaTexto)) { append("Termos de Uso") }
        }
        append(" e a ")
        withLink(LinkAnnotation.Url(LinksLegais.privacidade)) {
            withStyle(SpanStyle(color = coresTema.marcaTexto)) { append("Política de Privacidade") }
        }
        append(".")
    }
