package br.com.softspend.app.scenes

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.CreationExtras
import br.com.softspend.app.app.ConteudoComBloqueio
import br.com.softspend.app.app.MainActivity
import br.com.softspend.app.app.PedidoDeBiometria
import br.com.softspend.app.app.PrivacidadeRecentes
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.componentes.BotaoPrincipal
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.BotaoSecundario
import br.com.softspend.app.componentes.CampoFormulario
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.services.UsuarioSalvo
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.PreferenciaTema
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.EstadoRegistrarGasto
import br.com.softspend.app.viewmodels.RegistrarGastoViewModel
import br.com.softspend.app.viewmodels.RespostaRegistro
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * O formulário rápido do atalho "Registrar gasto" (fase 6b,
 * docs/open-finance-e-atalhos-android.md §4): abre pelo atalho do ícone e pelo
 * bloco das Configurações rápidas, **sobre o que estava aberto** (tema
 * translúcido), com valor e estabelecimento.
 *
 * Segurança (§4.6): `exported="false"` no manifesto e **nenhum** dado do
 * `Intent` é lido — nem extra, nem `data`, nem o de um `onNewIntent`. Só o que a
 * pessoa digita vira gasto, e só depois do toque em "Registrar".
 * `taskAffinity=""` e `excludeFromRecents`: o valor não fica na lista de recentes.
 */
class RegistrarGastoActivity : FragmentActivity() {

    private val app: SoftSpendApp get() = application as SoftSpendApp
    private val pedidoDeBiometria = PedidoDeBiometria(this)
    private val vm: RegistrarGastoViewModel by viewModels { fabrica(app) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            app.bloqueio.ativo.collect { ativo -> PrivacidadeRecentes.aplicar(this@RegistrarGastoActivity, esconder = ativo) }
        }
        setContent {
            val preferencia by app.container.guardaTema.tema.collectAsState()
            SoftSpendTema(
                escuro = when (preferencia) {
                    PreferenciaTema.claro -> false
                    PreferenciaTema.escuro -> true
                    PreferenciaTema.automatico -> isSystemInDarkTheme()
                },
            ) {
                ConteudoComBloqueio(
                    bloqueio = app.bloqueio,
                    pedir = pedidoDeBiometria.pedir,
                    aoVoltar = { moveTaskToBack(true) },
                    aoSair = { app.authService.logout() },
                ) {
                    RegistrarGastoView(vm = vm, aoFechar = ::finish, aoAbrirApp = ::abrirApp)
                }
            }
        }
    }

    override fun onDestroy() {
        pedidoDeBiometria.cancelar()
        super.onDestroy()
    }

    /** "Abrir o SoftSpend": o app inteiro, para entrar na conta. */
    private fun abrirApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        /** O ViewModel com o registro do `ContainerDoApp` e o `user_data` salvo (nunca o token). */
        internal fun fabrica(app: SoftSpendApp): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val usuario = UsuarioSalvo(app)
                return RegistrarGastoViewModel(
                    temUsuario = { !usuario.ler()?.id.isNullOrEmpty() },
                    registrar = { valor, estabelecimento ->
                        app.container.registrarRapido(valor, estabelecimento, usuario)
                    },
                    salvo = extras.createSavedStateHandle(),
                ) as T
            }
        }
    }
}

/**
 * A tela: um cartão no pé da tela sobre um véu escuro. Tocar no véu fecha
 * (menos durante a gravação). A resposta toma o lugar do formulário; a de
 * sucesso fecha sozinha em ~3 s.
 */
@Composable
fun RegistrarGastoView(vm: RegistrarGastoViewModel, aoFechar: () -> Unit, aoAbrirApp: () -> Unit) {
    val estado by vm.estado.collectAsState()

    val resposta = estado.resposta
    LaunchedEffect(resposta) {
        if (resposta is RespostaRegistro.Registrado) {
            delay(RegistrarGastoViewModel.FECHA_SOZINHA_MS)
            aoFechar()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Fechar",
                ) { if (!estado.gravando) aoFechar() }
                .semantics { hideFromAccessibility() },
        )
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            Box(
                modifier = Modifier
                    .larguraLegivel()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(coresTema.fundo)
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                // O cartão engole o toque: só o véu fecha.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .semantics { hideFromAccessibility() },
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(Espaco.m),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Espaco.g + 2.dp, vertical = Espaco.g),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Registrar gasto",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = coresTema.texto,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (resposta == null) {
                            TextButton(onClick = aoFechar, enabled = !estado.gravando, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Fechar", fontSize = 17.sp, color = coresTema.marcaTexto)
                            }
                        }
                    }

                    if (resposta == null) {
                        Formulario(
                            estado = estado,
                            aoMudarValor = vm::mudarValor,
                            aoMudarEstabelecimento = vm::mudarEstabelecimento,
                            aoRegistrar = vm::registrar,
                        )
                    } else {
                        Resposta(resposta = resposta, aoFechar = aoFechar, aoAbrirApp = aoAbrirApp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Formulario(
    estado: EstadoRegistrarGasto,
    aoMudarValor: (String) -> Unit,
    aoMudarEstabelecimento: (String) -> Unit,
    aoRegistrar: () -> Unit,
) {
    val foco = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { foco.requestFocus() } }
    val estiloValor = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = coresTema.texto)

    CampoFormulario(rotulo = "Valor", destacado = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("R$", style = estiloValor, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
            BasicTextField(
                value = estado.valor,
                onValueChange = aoMudarValor,
                singleLine = true,
                enabled = !estado.gravando,
                textStyle = estiloValor,
                cursorBrush = SolidColor(coresTema.marcaTexto),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                decorationBox = { campo ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (estado.valor.isEmpty()) {
                            Text("0,00", style = estiloValor.copy(color = coresTema.textoFraco), maxLines = 1)
                        }
                        campo()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .focusRequester(foco)
                    .semantics { contentDescription = "Valor em reais" },
            )
        }
    }
    estado.erroValor?.let { erro ->
        Text(
            text = erro,
            fontSize = 15.sp,
            color = coresTema.estouro,
            modifier = Modifier
                .padding(horizontal = Espaco.p)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    CampoFormulario(rotulo = "Estabelecimento (opcional)") {
        BasicTextField(
            value = estado.estabelecimento,
            onValueChange = aoMudarEstabelecimento,
            singleLine = true,
            enabled = !estado.gravando,
            textStyle = TextStyle(fontSize = 17.sp, color = coresTema.texto),
            cursorBrush = SolidColor(coresTema.marcaTexto),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { aoRegistrar() }),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Estabelecimento" },
        )
    }

    BotaoPrincipalCarregando(
        titulo = "Registrar",
        carregando = estado.gravando,
        onClick = aoRegistrar,
        enabled = !estado.gravando,
        modifier = Modifier.fillMaxWidth().padding(top = Espaco.p),
    )
}

@Composable
private fun Resposta(resposta: RespostaRegistro, aoFechar: () -> Unit, aoAbrirApp: () -> Unit) {
    Text(
        text = resposta.texto,
        fontSize = 17.sp,
        color = coresTema.texto,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (resposta is RespostaRegistro.SemConta) {
        BotaoPrincipal(titulo = "Abrir o SoftSpend", onClick = aoAbrirApp, modifier = Modifier.padding(top = Espaco.p))
        BotaoSecundario(titulo = "Fechar", onClick = aoFechar)
    } else {
        BotaoPrincipal(titulo = "Fechar", onClick = aoFechar, modifier = Modifier.padding(top = Espaco.p))
    }
}
