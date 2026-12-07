package br.com.softspend.app.network

/**
 * `Models/Enums/APIError.swift` do iOS. A [message] é o `errorDescription`
 * de lá: a frase que a tela mostra.
 *
 * O `chaveIndisponivel` do iOS (iPhone trancado, token `WhenUnlocked`) não
 * existe aqui: no Android a chave do Keystore não depende da tela destravada,
 * e toda falha de leitura do cofre é [LoginIlegivel].
 */
sealed class APIError : Exception() {

    /** Resposta fora de 2xx. [mensagem] é o `error` do corpo (ou a frase do
     *  `CampoRecusado` no 422 com `campos`); [requestId] é `"-"` quando o
     *  corpo não veio da API. */
    class ServerError(
        val mensagem: String,
        val requestId: String,
        val statusCode: Int,
    ) : APIError()

    /** A sessão acabou: a renovação foi recusada ou não havia login. */
    class Authentication : APIError()

    /** O pedido saiu com o login de uma conta e, antes da resposta, a conta do
     *  aparelho mudou. O pedido não é reenviado com o login da outra conta, o
     *  token não é renovado e ninguém é deslogado. */
    class SessaoTrocada : APIError()

    /** O cofre não conseguiu ler o login (Keystore recusou ou o arquivo
     *  estragou). O pedido nem sai; o `NetworkManager` faz o logout local uma
     *  vez só e a tela de entrada mostra esta frase. */
    class LoginIlegivel : APIError()

    class Unknown : APIError()

    override val message: String
        get() = when (this) {
            is ServerError ->
                if (statusCode == 422 && mensagem == CODIGO_TOTAL_VIAGEM_ACIMA_DO_LIMITE) {
                    "O total da viagem passaria de R$ 99.999.999,99. Diminua o valor ou apague outro gasto."
                } else {
                    mensagem
                }
            is Authentication -> "Sessão expirada. Faça login novamente."
            is SessaoTrocada -> "Sua conta mudou durante o envio. Tente de novo."
            is LoginIlegivel -> "Não foi possível ler seu login neste celular. Entre de novo."
            is Unknown -> "Erro inesperado"
        }

    /** O servidor recusou porque a conta não tem assinatura ativa: `403
     *  subscription_required`. Esse 403 nunca renova token nem desloga. */
    val assinaturaNecessaria: Boolean
        get() = this is ServerError && statusCode == 403 && mensagem == CODIGO_ASSINATURA_NECESSARIA

    /** O cadastro foi recusado porque o e-mail já tem conta (`409 email_in_use`). */
    val emailJaCadastrado: Boolean
        get() = this is ServerError && statusCode == 409 && mensagem == CODIGO_EMAIL_JA_CADASTRADO

    /** A cota diária de leituras por IA acabou (`429 daily_ai_limit`). O
     *  outro 429 (por minuto) não conta. */
    val limiteDiarioIA: Boolean
        get() = this is ServerError && statusCode == 429 && mensagem == CODIGO_LIMITE_DIARIO_IA

    companion object {
        const val CODIGO_ASSINATURA_NECESSARIA = "subscription_required"
        const val CODIGO_EMAIL_JA_CADASTRADO = "email_in_use"
        const val CODIGO_LIMITE_DIARIO_IA = "daily_ai_limit"
        const val CODIGO_TOTAL_VIAGEM_ACIMA_DO_LIMITE = "total_da_viagem_acima_do_limite"
    }
}
