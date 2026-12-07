package br.com.softspend.app.services

import android.content.Context
import androidx.core.content.edit
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.network.jsonDaAPI

/**
 * Onde fica o `user_data` do iOS: o `UserDTO` em JSON no armazenamento do
 * aparelho (SharedPreferences no lugar do `UserDefaults`), **sem tokens** —
 * id, nome, username e e-mail. É o que o `AuthService` grava na entrada e lê
 * na abertura para entrar direto; o logout apaga.
 *
 * `Services/UsuarioSalvo.swift` do iOS, ampliado para ler/gravar/apagar (no
 * iOS a gravação mora no `AuthService` porque o `UserDefaults` é global; aqui
 * a preferência é injetada para os testes não dependerem do aparelho).
 */
interface GuardaUsuarioSalvo {
    /** O DTO salvo, ou `null` sem usuário ou com o JSON ilegível. */
    fun ler(): UserDTO?
    fun gravar(dto: UserDTO)
    fun apagar()

    companion object {
        const val CHAVE = "user_data"
    }
}

/** SharedPreferences `usuario`, chave `user_data` (o mesmo nome do iOS). */
class UsuarioSalvo(contexto: Context) : GuardaUsuarioSalvo {
    private val prefs = contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)

    override fun ler(): UserDTO? {
        val json = prefs.getString(GuardaUsuarioSalvo.CHAVE, null) ?: return null
        return try {
            jsonDaAPI.decodeFromString(UserDTO.serializer(), json)
        } catch (e: Exception) {
            null
        }
    }

    override fun gravar(dto: UserDTO) {
        prefs.edit {
            putString(GuardaUsuarioSalvo.CHAVE, jsonDaAPI.encodeToString(UserDTO.serializer(), dto))
        }
    }

    override fun apagar() {
        prefs.edit { remove(GuardaUsuarioSalvo.CHAVE) }
    }
}

/** Em memória, para os testes. */
class GuardaUsuarioEmMemoria : GuardaUsuarioSalvo {
    var salvo: UserDTO? = null
    override fun ler(): UserDTO? = salvo
    override fun gravar(dto: UserDTO) {
        salvo = dto
    }

    override fun apagar() {
        salvo = null
    }
}
