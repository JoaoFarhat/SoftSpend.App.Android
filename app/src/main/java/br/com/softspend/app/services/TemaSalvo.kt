package br.com.softspend.app.services

import android.content.Context
import androidx.core.content.edit
import br.com.softspend.app.tema.PreferenciaTema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Onde mora o tema escolhido em Perfil e ajustes (o `@AppStorage("temaApp")`
 * do iOS). A raiz do app observa [tema]: trocar vale na hora, no app inteiro
 * (docs/telas-android.md §5 e §7.8).
 */
interface GuardaTema {
    val tema: StateFlow<PreferenciaTema>
    fun gravar(tema: PreferenciaTema)
}

/** O tema nas SharedPreferences `softspend` (chave `temaApp`, padrão automático). */
class TemaSalvo(contexto: Context) : GuardaTema {
    private val preferencias = contexto.getSharedPreferences(ARQUIVO, Context.MODE_PRIVATE)

    private val _tema = MutableStateFlow(ler())
    override val tema: StateFlow<PreferenciaTema> = _tema.asStateFlow()

    override fun gravar(tema: PreferenciaTema) {
        preferencias.edit { putString(PreferenciaTema.chave, tema.name) }
        _tema.value = tema
    }

    private fun ler(): PreferenciaTema =
        PreferenciaTema.entries.firstOrNull { it.name == preferencias.getString(PreferenciaTema.chave, null) }
            ?: PreferenciaTema.automatico

    companion object {
        const val ARQUIVO = "softspend"
    }
}
