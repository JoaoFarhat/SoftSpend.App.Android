package br.com.softspend.app.componentes

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.scenes.QuandoDestrancado
import br.com.softspend.app.tema.coresTema

/**
 * O diálogo de erro (docs/telas-android.md §6.3.1 — o alerta do `ErrorManager`
 * do iOS): título "Erro", a mensagem e, se o erro trouxe `request_id`, a
 * linha pequena "ID: <request_id>"; botão "OK". Um por vez.
 */
@Composable
fun DialogoDeErro(erro: MensagemDeErro?, aoFechar: () -> Unit) {
    if (erro == null) return
    QuandoDestrancado {
        AlertDialog(
            onDismissRequest = aoFechar,
            confirmButton = {
                TextButton(onClick = aoFechar) {
                    Text("OK", color = coresTema.marcaTexto)
                }
            },
            title = { Text(erro.titulo) },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(erro.mensagem)
                    erro.requestId?.let { Text("ID: $it", fontSize = 12.sp, color = coresTema.textoFraco) }
                }
            },
        )
    }
}
