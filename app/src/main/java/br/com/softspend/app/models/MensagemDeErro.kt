package br.com.softspend.app.models

import br.com.softspend.app.network.APIError

/**
 * O erro que a tela mostra (docs/telas-android.md §6.3.1 — o `ErrorManager`
 * do iOS): o ViewModel nunca guarda `Throwable`, só a frase pronta.
 */
data class MensagemDeErro(
    val titulo: String = "Erro",
    val mensagem: String,
    val requestId: String? = null,
)

/** Traduz o erro para a [MensagemDeErro] do diálogo. `requestId` `"-"` (sem id) some. */
fun Throwable.paraErro(): MensagemDeErro = when (this) {
    is APIError -> MensagemDeErro(
        mensagem = message ?: "Erro inesperado",
        requestId = (this as? APIError.ServerError)?.requestId?.takeIf { it != "-" },
    )
    else -> MensagemDeErro(mensagem = message ?: "Erro inesperado")
}
