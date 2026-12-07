package br.com.softspend.app.network

import br.com.softspend.app.models.EsqueciSenhaResponse

/**
 * `Network/RedefinicaoSenhaAPI.swift` do iOS: rotas do "Esqueci minha senha"
 * usadas pelo `RedefinirSenhaViewModel`. Interface para os testes usarem uma
 * API falsa; em produção é o [NetworkManager].
 */
interface RedefinicaoSenhaAPI {
    /// `POST /auth/senha/esqueci`: `202` igual com ou sem conta;
    /// `503 email_unavailable` quando o servidor ainda não envia e-mail.
    suspend fun pedirCodigoRedefinicao(email: String): EsqueciSenhaResponse

    /// `POST /auth/senha/redefinir`: `204`; `400 invalid_reset_code` para
    /// código errado, expirado, já usado ou sem pedido.
    suspend fun redefinirSenha(email: String, codigo: String, novaSenha: String)
}
