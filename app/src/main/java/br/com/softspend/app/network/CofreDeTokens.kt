package br.com.softspend.app.network

import android.content.Context

/**
 * Resultado de ler um token do cofre (`ResultadoLeituraToken` do iOS, sem o
 * `.indisponivel` do iPhone trancado: no Android a chave do Keystore não
 * depende da tela destravada).
 */
sealed class ResultadoLeituraToken {
    class Achou(val valor: String) : ResultadoLeituraToken() {
        override fun equals(other: Any?) = other is Achou && other.valor == valor
        override fun hashCode() = valor.hashCode()

        /** Nunca imprime o token. */
        override fun toString() = "Achou(***)"
    }

    data object NaoExiste : ResultadoLeituraToken()

    /** O Keystore recusou a leitura ou o segredo estragou. [motivo] é só a
     *  classe do erro (vai para log; nunca o conteúdo). */
    data class Ilegivel(val motivo: String) : ResultadoLeituraToken()

    /** O token lido, ou `null` sem token e na leitura ilegível. */
    val token: String? get() = (this as? Achou)?.valor

    companion object {
        fun de(token: String?): ResultadoLeituraToken = if (token == null) NaoExiste else Achou(token)
    }
}

/** `ResultadoGravacaoToken` do iOS: gravou, ou o cofre recusou ([motivo] é a classe do erro). */
sealed class ResultadoGravacaoToken {
    data object Gravou : ResultadoGravacaoToken()
    data class Recusou(val motivo: String) : ResultadoGravacaoToken()
}

/**
 * Onde o `NetworkManager` lê e grava os tokens da sessão (`CofreDeTokens` do
 * iOS). No app é o [CofreDeTokensNoCofre] sobre o [CofreKeystore]; nos testes,
 * um cofre falso em memória.
 */
interface CofreDeTokens {
    fun buscarAccessToken(): ResultadoLeituraToken
    fun buscarRefreshToken(): ResultadoLeituraToken
    fun gravarAccessToken(token: String): ResultadoGravacaoToken
    fun gravarRefreshToken(token: String): ResultadoGravacaoToken
    fun apagarTokens()
}

/**
 * Os dois tokens no [Cofre], cada um num arquivo cifrado por AES-GCM com a
 * chave do Android Keystore — nunca em texto puro nem em log. Toda falha de
 * leitura do cofre (Keystore recusou, arquivo estragado) é
 * [ResultadoLeituraToken.Ilegivel] — mas a passageira ([CofreIndisponivel],
 * chave ocupada) tenta ler uma segunda vez antes; toda falha de gravação é
 * [ResultadoGravacaoToken.Recusou].
 *
 * O que foi lido ou gravado com sucesso fica em memória: o `NetworkManager`
 * lê o access token em todo pedido, e cada leitura do cofre é uma decifragem
 * no Keystore. Gravação recusada não mexe na memória: ela continua igual ao
 * arquivo (o par novo que não gravou fica no `NetworkManager`, como pendente).
 */
class CofreDeTokensNoCofre(private val cofre: Cofre) : CofreDeTokens {
    private val trava = Any()
    private val emMemoria = HashMap<String, String>()

    override fun buscarAccessToken() = ler(ACCESS)
    override fun buscarRefreshToken() = ler(REFRESH)
    override fun gravarAccessToken(token: String) = gravar(ACCESS, token)
    override fun gravarRefreshToken(token: String) = gravar(REFRESH, token)

    override fun apagarTokens(): Unit = synchronized(trava) {
        emMemoria.clear()
        runCatching { cofre.apagar(REFRESH) }
        runCatching { cofre.apagar(ACCESS) }
    }

    private fun ler(nome: String): ResultadoLeituraToken = synchronized(trava) {
        emMemoria[nome]?.let { return ResultadoLeituraToken.Achou(it) }
        try {
            val valor = lerDoCofre(nome)?.decodeToString() ?: return ResultadoLeituraToken.NaoExiste
            emMemoria[nome] = valor
            ResultadoLeituraToken.Achou(valor)
        } catch (e: Exception) {
            ResultadoLeituraToken.Ilegivel(e::class.simpleName ?: "Exception")
        }
    }

    /**
     * Tenta ler uma segunda vez quando a falha é passageira ([CofreIndisponivel]
     * — Keystore ocupado, por exemplo): um soluço do Keystore não pode derrubar
     * a sessão. Falha de vez ([CofreIlegivel] — chave apagada ou segredo
     * corrompido) sobe direto, sem repetir.
     */
    private fun lerDoCofre(nome: String): ByteArray? = try {
        cofre.ler(nome)
    } catch (e: CofreIlegivel) {
        throw e
    } catch (e: Exception) {
        cofre.ler(nome)
    }

    private fun gravar(nome: String, token: String): ResultadoGravacaoToken = synchronized(trava) {
        try {
            cofre.gravar(nome, token.encodeToByteArray())
            emMemoria[nome] = token
            ResultadoGravacaoToken.Gravou
        } catch (e: Exception) {
            ResultadoGravacaoToken.Recusou(e::class.simpleName ?: "Exception")
        }
    }

    companion object {
        private const val ACCESS = "access_token"
        private const val REFRESH = "refresh_token"

        /** O cofre do app: arquivos cifrados pela chave do Android Keystore. */
        fun doAparelho(contexto: Context): CofreDeTokens = CofreDeTokensNoCofre(CofreKeystore(contexto))
    }
}
