package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale

/** O que a leitura no aparelho achou (`GastoLocalExtraido` do iOS). */
data class GastoLocalExtraido(
    val titulo: String? = null,
    val valor: BigDecimal? = null,
    val categoria: Categoria? = null,
) {
    val temAlgoUtil: Boolean get() = titulo != null || valor != null
}

/**
 * Porta literal de `Services/InterpretadorComprovante.swift` do iOS
 * (docs/comprovante-android.md §5.1): Kotlin puro, sem Android, para rodar no
 * PC. Lê as linhas do OCR e acha título, valor e categoria sem IA.
 *
 * A ordem de [Categoria.entries] precisa ser a de `Categoria.allCases` do
 * iOS: [inferirCategoria] devolve a primeira que casa.
 */
object InterpretadorComprovante {

    val rotulosDeTotal = listOf(
        "valor total", "total a pagar", "valor pago", "vlr pago",
        "total r$", "total rs", "total",
    )

    val rotulosProibidos = listOf(
        "subtotal", "sub total", "troco", "desconto", "acrescimo",
        "taxa", "gorjeta", "servico", "dinheiro", "recebido",
    )

    val palavrasPorCategoria: Map<Categoria, List<String>> = mapOf(
        Categoria.ALIMENTACAO to listOf(
            "restaurante", "lanchonete", "mercado", "supermercado",
            "padaria", "ifood", "rappi", "acougue", "hortifruti",
            "pizza", "burger", "lanche", "cafe", "cafeteria",
            "pizzaria", "hipermercado", "mercadinho", "minimercado",
            "churrascaria", "hamburgueria", "sorveteria", "doceria",
        ),
        Categoria.TRANSPORTE to listOf(
            "uber", "taxi", "posto", "combustivel", "gasolina",
            "etanol", "diesel", "ipiranga", "shell", "petrobras",
            "estacionamento", "pedagio", "metro", "onibus",
            "autoposto",
        ),
        Categoria.LAZER to listOf(
            "cinema", "cinemark", "teatro", "show", "netflix", "spotify",
            "parque", "boate", "ingresso",
        ),
        Categoria.COMPRAS to listOf(
            "farmacia", "drogaria", "drogasil", "magazine", "americanas",
            "renner", "riachuelo", "amazon", "mercado livre",
            "mercadolivre", "livraria", "perfumaria",
        ),
    )

    /** "Palavra inteira": "rua" não derruba "Restaurante" nem "nota" derruba "Notável". */
    private val ruidoPalavra = listOf("cnpj", "cpf", "cupom", "fiscal", "nota", "extrato", "rua", "avenida", "inscricao")

    /** Por pedaço: só URL e abreviatura com ponto. */
    private val ruidoPedaco = listOf("www", "http", "av.")

    /**
     * O valor não pode estar colado a outro dígito nem a ".", "," ou "/"
     * seguido de dígito — senão o CNPJ "12.345.678/0001-90" soltava "12,34" e
     * "5,67". O ponto final de frase ("R$ 12,50.") segue aceito.
     */
    private val padraoValor =
        Regex("""(?<![\d.,/])(?:\d{1,3}(?:\.\d{3})+,\d{2}|\d+,\d{2}|\d+\.\d{2})(?!\d|[.,/]\d)""")

    private val marcas = Regex("\\p{M}+")
    private val localeBr: Locale = Locale.forLanguageTag("pt-BR")

    fun interpretar(linhas: List<String>): GastoLocalExtraido {
        if (linhas.isEmpty()) return GastoLocalExtraido()
        return GastoLocalExtraido(
            titulo = encontrarTitulo(linhas),
            valor = encontrarValor(linhas),
            categoria = inferirCategoria(linhas),
        )
    }

    fun encontrarValor(linhas: List<String>): BigDecimal? {
        for (rotulo in rotulosDeTotal) {
            for ((indice, linha) in linhas.withIndex()) {
                val normalizada = normalizar(linha)
                if (!normalizada.contains(rotulo) || rotulosProibidos.any { normalizada.contains(it) }) continue

                valoresMonetarios(linha).maxOrNull()?.let { return it }
                if (indice + 1 < linhas.size) {
                    valoresMonetarios(linhas[indice + 1]).maxOrNull()?.let { return it }
                }
            }
        }
        return linhas.flatMap { valoresMonetarios(it) }.maxOrNull()
    }

    fun encontrarTitulo(linhas: List<String>): String? {
        for (linha in linhas.take(8)) {
            val limpa = linha.trim()
            val normalizada = normalizar(limpa)
            val palavras = palavrasDo(normalizada)

            if (limpa.length < 4) continue
            if (limpa.none { it.isLetter() }) continue
            if (ruidoPedaco.any { normalizada.contains(it) }) continue
            if (ruidoPalavra.any { it in palavras }) continue
            // Ignora linhas majoritariamente numéricas (data, CNPJ, cupom).
            if (limpa.count { it.isDigit() } * 2 >= limpa.length) continue

            return prefixo(formatarTitulo(limpa), 40)
        }
        return null
    }

    fun inferirCategoria(linhas: List<String>): Categoria? {
        val palavras = palavrasDo(normalizar(linhas.joinToString(" ")))

        // Expressões de várias palavras casam como sequência de palavras e vêm
        // antes das palavras simples de todas as categorias — sem isso
        // "mercado livre" virava Alimentação pelo "mercado".
        for (categoria in Categoria.entries) {
            val chaves = palavrasPorCategoria[categoria] ?: continue
            for (chave in chaves) {
                val termos = palavrasDo(normalizar(chave))
                if (termos.size > 1 && contemSequencia(termos, palavras)) return categoria
            }
        }

        // Palavra simples só casa palavra inteira, ou com "s" no fim: "pizza"
        // casa "pizzas", mas "posto" não casa "impostos" nem "uber" casa "uberlandia".
        for (categoria in Categoria.entries) {
            val chaves = palavrasPorCategoria[categoria] ?: continue
            for (chave in chaves) {
                if (chave.contains(" ")) continue
                if (palavras.any { it == chave || it == chave + "s" }) return categoria
            }
        }
        return null
    }

    /** Quebra o texto normalizado em palavras: tudo que não é letra ou número separa. */
    fun palavrasDo(texto: String): List<String> =
        texto.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    fun contemSequencia(termos: List<String>, palavras: List<String>): Boolean {
        if (termos.isEmpty() || termos.size > palavras.size) return false
        return (0..(palavras.size - termos.size)).any { inicio -> palavras.subList(inicio, inicio + termos.size) == termos }
    }

    fun valoresMonetarios(linha: String): List<BigDecimal> =
        padraoValor.findAll(linha).mapNotNull { achado ->
            var texto = achado.value
            if (texto.contains(",")) texto = texto.replace(".", "").replace(",", ".")
            texto.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
        }.toList()

    /** Só mexe se o texto está todo em maiúsculas: cada palavra com a primeira maiúscula e o resto minúsculo. */
    fun formatarTitulo(texto: String): String {
        if (texto != texto.uppercase(Locale.ROOT)) return texto
        return texto.split(" ")
            .filter { it.isNotEmpty() }
            .joinToString(" ") { palavra -> palavra.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) } }
    }

    /** Sem acento e em minúsculas (o `folding` do iOS). */
    fun normalizar(texto: String): String =
        Normalizer.normalize(texto, Normalizer.Form.NFD).replace(marcas, "").lowercase(localeBr)

    /** Os primeiros [n] pontos Unicode de [texto] (não parte um emoji ao meio). */
    internal fun prefixo(texto: String, n: Int): String {
        if (texto.codePointCount(0, texto.length) <= n) return texto
        return texto.substring(0, texto.offsetByCodePoints(0, n))
    }
}
