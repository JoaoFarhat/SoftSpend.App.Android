package br.com.softspend.app.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import br.com.softspend.app.componentes.BarraDeNavegacao
import br.com.softspend.app.componentes.BotaoPrincipalCarregando
import br.com.softspend.app.componentes.CampoFormulario
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.coresTema
import br.com.softspend.app.viewmodels.EntrarComCodigoViewModel
import br.com.softspend.app.viewmodels.TAMANHO_CODIGO_CONVITE
import java.util.UUID

/**
 * "Entrar com código" (viagem compartilhada), aberto em Viagens: o campo
 * aceita minúsculas e espaços e mostra o código já normalizado; entrou, abre
 * a viagem (com os dias e gastos já no aparelho).
 */
@Composable
fun EntrarComCodigoView(
    vm: EntrarComCodigoViewModel,
    aoVoltar: () -> Unit,
    aoEntrar: (UUID) -> Unit,
) {
    val estado by vm.estado.collectAsState()

    LaunchedEffect(estado.entrouEm) {
        estado.entrouEm?.let { id ->
            vm.viagemAberta()
            aoEntrar(id)
        }
    }

    Column(Modifier.fillMaxSize().background(coresTema.fundo)) {
        BarraDeNavegacao(titulo = "Entrar com código", aoVoltar = aoVoltar)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Espaco.g)
                .padding(bottom = Espaco.g),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Espaco.g),
                modifier = Modifier.larguraLegivel().padding(top = Espaco.g),
            ) {
                CampoFormulario(rotulo = "Código do convite", destacado = true) {
                    BasicTextField(
                        value = estado.codigo,
                        onValueChange = { vm.mudarCodigo(it) },
                        enabled = !estado.entrando,
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 3.sp,
                            color = coresTema.texto,
                        ),
                        cursorBrush = SolidColor(coresTema.marcaTexto),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { vm.entrar() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Código do convite, $TAMANHO_CODIGO_CONVITE caracteres" },
                        decorationBox = { campo ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (estado.codigo.isEmpty()) {
                                    Text(
                                        "$TAMANHO_CODIGO_CONVITE letras e números",
                                        fontSize = 17.sp,
                                        color = coresTema.textoFraco,
                                    )
                                }
                                campo()
                            }
                        },
                    )
                }
                BotaoPrincipalCarregando(
                    titulo = "Entrar",
                    carregando = estado.entrando,
                    onClick = { vm.entrar() },
                    enabled = estado.podeEntrar,
                )
            }
        }
    }

    if (estado.pedirAssinatura) {
        DialogoDeAssinatura(aoFechar = { vm.assinaturaVista() })
    }
    DialogoDeErro(erro = estado.erro, aoFechar = { vm.erroLido() })
}
