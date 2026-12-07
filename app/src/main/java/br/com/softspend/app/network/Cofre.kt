package br.com.softspend.app.network

import java.util.concurrent.ConcurrentHashMap

// Copiado de `core/security/Cofre.kt` do Safeel Android. Diferença: o
// [CofreIlegivel], para quem lê saber que o segredo existia e se perdeu (o
// Safeel devolvia `null`, e aqui isso vira o `.ilegivel` do iOS, não um
// "ninguém logado").

/** O cofre não pôde ser lido agora (falha passageira do Keystore); o segredo continua lá. */
class CofreIndisponivel(causa: Throwable) : Exception(causa)

/** O segredo não abre nunca mais (arquivo estragado ou chave do Keystore apagada) e foi apagado. */
class CofreIlegivel(causa: Throwable) : Exception(causa)

/**
 * Guarda segredos pequenos (tokens) por nome. No aparelho é o
 * [CofreKeystore]; nos testes, [CofreEmMemoria].
 */
interface Cofre {
    /**
     * Bytes gravados em [nome], ou `null` se não há nada gravado.
     * Lança [CofreIndisponivel] quando a leitura falha por um motivo passageiro
     * e [CofreIlegivel] quando o segredo se perdeu de vez.
     */
    fun ler(nome: String): ByteArray?

    /** Lança [CofreIndisponivel] se não gravou. */
    fun gravar(nome: String, dados: ByteArray)
    fun apagar(nome: String)

    /** Nomes gravados (para apagar por prefixo). */
    fun nomes(): List<String>
}

class CofreEmMemoria : Cofre {
    private val itens = ConcurrentHashMap<String, ByteArray>()
    override fun ler(nome: String): ByteArray? = itens[nome]?.copyOf()
    override fun gravar(nome: String, dados: ByteArray) { itens[nome] = dados.copyOf() }
    override fun apagar(nome: String) { itens.remove(nome) }
    override fun nomes(): List<String> = itens.keys.toList()
}
