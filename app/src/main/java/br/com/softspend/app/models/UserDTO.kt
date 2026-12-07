package br.com.softspend.app.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `Models/DTOs/UserDTO.swift`. Os tipos que carregam senha ou token são
// `class` comum (não `data class`): o `toString` padrão não imprime os
// campos, então um log descuidado nunca mostra segredo. Os pedidos que o iOS
// apara no `init` têm construtor privado e são criados por `de(...)`, que apara.

@Serializable
data class UserDTO(
    val id: String,
    val nome: String,
    val username: String,
    val email: String,
)

/** `POST /auth/register`. O e-mail vai aparado (a sugestão do teclado costuma
 *  deixar um espaço no fim; o servidor também apara). */
@Serializable
class RegisterRequest private constructor(
    val nome: String,
    val username: String,
    val email: String,
    val senha: String,
) {
    companion object {
        fun de(nome: String, username: String, email: String, senha: String) =
            RegisterRequest(nome, username, email.trim(), senha)
    }
}

/** `POST /auth/login`, com o e-mail aparado. */
@Serializable
class LoginRequest private constructor(
    val email: String,
    val senha: String,
) {
    companion object {
        fun de(email: String, senha: String) = LoginRequest(email.trim(), senha)
    }
}

@Serializable
class RefreshTokenRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
class LogoutRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
class AuthResponse(
    val id: String,
    val nome: String,
    val username: String,
    val email: String,
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Int,
    @SerialName("token_type") val tokenType: String,
) {
    override fun toString(): String = "AuthResponse(id=$id)"
}

/** `POST /auth/senha/esqueci`. */
@Serializable
class EsqueciSenhaRequest private constructor(
    val email: String,
) {
    companion object {
        fun de(email: String) = EsqueciSenhaRequest(email.trim())
    }
}

/** Resposta do `POST /auth/senha/esqueci`: a mesma com ou sem conta. */
@Serializable
data class EsqueciSenhaResponse(
    @SerialName("expires_in_seconds") val expiresInSeconds: Int,
    @SerialName("resend_after_seconds") val resendAfterSeconds: Int,
)

/** `POST /auth/senha/redefinir`, com e-mail e código aparados. */
@Serializable
class RedefinirSenhaRequest private constructor(
    val email: String,
    val codigo: String,
    @SerialName("nova_senha") val novaSenha: String,
) {
    companion object {
        fun de(email: String, codigo: String, novaSenha: String) =
            RedefinirSenhaRequest(email.trim(), codigo.trim(), novaSenha)
    }
}
