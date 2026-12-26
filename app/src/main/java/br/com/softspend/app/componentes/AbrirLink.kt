package br.com.softspend.app.componentes

import androidx.compose.ui.platform.UriHandler

class AbridorDeLinkSeguro(
    private val original: UriHandler,
    private val aoFalhar: () -> Unit,
) : UriHandler {
    override fun openUri(uri: String) {
        try {
            original.openUri(uri)
        } catch (e: Exception) {
            aoFalhar()
        }
    }
}
