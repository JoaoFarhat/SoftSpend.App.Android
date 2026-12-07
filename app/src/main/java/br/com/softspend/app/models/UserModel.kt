package br.com.softspend.app.models

/**
 * `Models/UserModel.swift` do iOS, sem os campos do banco local (`syncStatus`,
 * `criadoEm`, `atualizadoEm` entram com o banco na fase 3). É o usuário logado
 * que o `AuthService` expõe; só id, nome, username e e-mail — nunca tokens.
 */
data class UserModel(
    val id: String,
    val nome: String,
    val username: String,
    val email: String,
) {
    constructor(dto: UserDTO) : this(
        id = dto.id,
        nome = dto.nome,
        username = dto.username,
        email = dto.email,
    )
}
