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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoAcesso
import br.com.softspend.app.componentes.RequisitosSenha
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import kotlinx.coroutines.launch

/**
 * "Esqueci minha senha" (`RedefinirSenhaView.swift` do iOS), aberta pelo
 * login ou pelo cadastro. Toda a regra está no [RedefinirSenhaViewModel];
 * aqui só a montagem das etapas. [aoVoltar] fecha a tela.
 */
@Composable
fun RedefinirSenhaView(
    vm: RedefinirSenhaViewModel,
    aoVoltar: () -> Unit,
) {
    val escopo = rememberCoroutineScope()

    // Código e senhas saem da memória quando a tela some (`onDisappear` do iOS).
    DisposableEffect(Unit) { onDispose { vm.limparSegredos() } }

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
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g + 4.dp)
                .padding(top = Espaco.p, bottom = Espaco.g),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.g),
                modifier = Modifier.larguraLegivel(),
            ) {
                AnunciarErroDeEntrada(texto = vm.erro, tentativa = vm.tentativasComErro)

                when (vm.etapa) {
                    RedefinirSenhaViewModel.Etapa.EMAIL -> EtapaEmail(vm, escopo)
                    RedefinirSenhaViewModel.Etapa.CODIGO -> EtapaCodigo(vm, escopo)
                    RedefinirSenhaViewModel.Etapa.SENHA_ALTERADA -> EtapaSenhaAlterada(aoVoltar)
                }
            }
        }
    }
}

@Composable
private fun Titulo(texto: String) {
    Text(
        text = texto,
        fontSize = 34.sp,
        fontWeight = FontWeight.Bold,
        color = coresTema.texto,
        modifier = Modifier
            .padding(bottom = Espaco.p)
            .semantics { heading() },
    )
}

@Composable
private fun ErroAtual(vm: RedefinirSenhaViewModel) {
    vm.erro?.let { erro ->
        Text(text = erro, fontSize = 13.sp, color = coresTema.estouro)
    }
}

@Composable
private fun EtapaEmail(vm: RedefinirSenhaViewModel, escopo: kotlinx.coroutines.CoroutineScope) {
    Titulo("Esqueci minha senha")

    Text(
        text = "Informe o e-mail da sua conta. Se houver uma conta com ele, você recebe um código de 6 dígitos para criar uma senha nova.",
        fontSize = 17.sp,
        color = coresTema.textoFraco,
    )

    CampoAcesso(
        rotulo = "E-mail",
        valor = vm.email,
        onValorChange = { vm.email = it },
        teclado = KeyboardType.Email,
        tipoDeConteudo = ContentType.EmailAddress + ContentType.Username,
        acaoDoTeclado = ImeAction.Done,
    )

    ErroAtual(vm)

    BotaoPrincipalCarregando(
        titulo = "Enviar código",
        carregando = vm.carregando,
        enabled = vm.podeEnviarCodigo,
        onClick = { escopo.launch { vm.enviarCodigo() } },
        modifier = Modifier.padding(top = Espaco.p),
    )
}

@Composable
private fun EtapaCodigo(vm: RedefinirSenhaViewModel, escopo: kotlinx.coroutines.CoroutineScope) {
    Titulo("Digite o código")

    Text(
        text = buildAnnotatedString {
            append("Se houver uma conta com ")
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(vm.emailAparado) }
            append(", enviamos um código de 6 dígitos para ela. Ele vale por ${vm.minutosValidade} minutos.")
        },
        fontSize = 17.sp,
        color = coresTema.textoFraco,
    )

    CampoAcesso(
        rotulo = "Código",
        valor = vm.codigo,
        onValorChange = { vm.codigo = it },
        teclado = KeyboardType.NumberPassword,
        tipoDeConteudo = ContentType.SmsOtpCode,
        acaoDoTeclado = ImeAction.Next,
    )

    CampoAcesso(
        rotulo = "Nova senha",
        valor = vm.novaSenha,
        onValorChange = { vm.novaSenha = it },
        seguro = true,
        teclado = KeyboardType.Password,
        tipoDeConteudo = ContentType.NewPassword,
        acaoDoTeclado = ImeAction.Next,
    )

    if (vm.novaSenha.isNotEmpty() && !vm.regra.valida) {
        RequisitosSenha(regra = vm.regra)
    }

    CampoAcesso(
        rotulo = "Confirmar nova senha",
        valor = vm.confirmarSenha,
        onValorChange = { vm.confirmarSenha = it },
        seguro = true,
        teclado = KeyboardType.Password,
        tipoDeConteudo = ContentType.NewPassword,
        acaoDoTeclado = ImeAction.Done,
    )

    if (vm.confirmarSenha.isNotEmpty() && vm.novaSenha != vm.confirmarSenha) {
        Text(RedefinirSenhaViewModel.Texto.senhasDiferentes, fontSize = 13.sp, color = coresTema.estouro)
    }

    ErroAtual(vm)

    BotaoPrincipalCarregando(
        titulo = "Redefinir senha",
        carregando = vm.carregando,
        enabled = vm.podeRedefinir,
        onClick = { escopo.launch { vm.redefinir() } },
        modifier = Modifier.padding(top = Espaco.p),
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(Espaco.m),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Espaco.p),
    ) {
        if (!vm.bloqueado) {
            TextButton(
                onClick = { escopo.launch { vm.reenviarCodigo() } },
                enabled = vm.podeReenviar,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (vm.segundosParaReenviar > 0) {
                        "Reenviar código (${vm.segundosParaReenviar} s)"
                    } else if (vm.codigoRecusado) {
                        "Pedir novo código"
                    } else {
                        "Reenviar código"
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = if (vm.podeReenviar) coresTema.marcaTexto else coresTema.textoFraco,
                )
            }
        }

        TextButton(onClick = { vm.usarOutroEmail() }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Usar outro e-mail", color = coresTema.textoFraco)
        }
    }
}

@Composable
private fun EtapaSenhaAlterada(aoVoltar: () -> Unit) {
    Titulo("Senha alterada")

    Text(
        text = "Sua senha nova já vale. Entre com ela para continuar.",
        fontSize = 17.sp,
        color = coresTema.textoFraco,
    )

    BotaoPrincipal(
        titulo = "Voltar para entrar",
        onClick = aoVoltar,
        modifier = Modifier.padding(top = Espaco.p),
    )
}
