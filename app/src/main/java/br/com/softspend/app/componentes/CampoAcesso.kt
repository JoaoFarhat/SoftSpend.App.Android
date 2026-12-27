package br.com.softspend.app.componentes

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.softspend.app.tema.Espaco
import br.com.softspend.app.tema.Raio
import br.com.softspend.app.tema.coresTema

/**
 * Campo das telas de acesso (`CampoAcesso` do `RegisterView.swift` do iOS):
 * rótulo pequeno sobre o texto, num bloco de superfície. O rótulo é escondido
 * da leitura de tela e vira a descrição do campo, como o `accessibilityLabel`
 * do iOS — para o TalkBack.
 */
@Composable
fun CampoAcesso(
    rotulo: String,
    valor: String,
    onValorChange: (String) -> Unit,
    seguro: Boolean = false,
    teclado: KeyboardType = KeyboardType.Text,
    tipoDeConteudo: ContentType? = null,
    acaoDoTeclado: ImeAction = ImeAction.Default,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(Raio.lista + 4.dp),
        color = coresTema.superficie,
        modifier = modifier.fillMaxWidth(),
    ) {
        // `BasicTextField`, não o `TextField` do Material: este reserva 56 dp
        // e margens próprias, e o bloco ficava com quase o dobro da altura.
        // O rótulo vai no `decorationBox` para o bloco inteiro ser tocável.
        BasicTextField(
            value = valor,
            onValueChange = onValorChange,
            singleLine = true,
            visualTransformation = if (seguro) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = teclado, imeAction = acaoDoTeclado),
            textStyle = TextStyle(fontSize = 17.sp, color = coresTema.texto),
            cursorBrush = SolidColor(coresTema.marcaTexto),
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = rotulo
                    tipoDeConteudo?.let { contentType = it }
                },
            decorationBox = { campo ->
                Column(modifier = Modifier.padding(horizontal = Espaco.g + 4.dp, vertical = Espaco.m)) {
                    Text(
                        text = rotulo,
                        fontSize = 13.sp,
                        color = coresTema.textoFraco,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                    campo()
                }
            },
        )
    }
}
