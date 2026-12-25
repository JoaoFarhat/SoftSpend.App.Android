package br.com.softspend.app.services

/**
 * Limite de texto que o servidor impõe (`max_length` nos DTOs), o
 * `Services/LimiteTexto.swift` do iOS. Sem ele, um título longo voltava 422 e
 * o sync retentava com backoff para sempre.
 *
 * O sync corta **só no corpo** do POST/PUT: o banco e a "foto" do envio
 * guardam o título inteiro (docs/sync-android.md §3).
 */
object LimiteTexto {
    /** Teto do `max_length` de `titulo` no servidor. */
    const val TITULO_MAXIMO = 100

    /** Corta em [TITULO_MAXIMO] pontos Unicode (o `len` do Python: uma
     *  bandeira vale 2), sem mexer nos espaços. Se o corte cair no meio de um
     *  caractere formado por vários pontos (acento solto, emoji com ZWJ/tom de
     *  pele ou bandeira), recua até o começo dele; se esse recuo chegar ao
     *  começo do texto, mantém o corte por pontos para nunca devolver vazio.
     *  Texto com até 100 pontos sai igual, inclusive um título antigo já partido. */
    fun cortarTitulo(texto: String): String {
        if (texto.codePointCount(0, texto.length) <= TITULO_MAXIMO) return texto
        val cortePorPontos = texto.offsetByCodePoints(0, TITULO_MAXIMO)
        var fim = cortePorPontos
        while (fim > 0 && !podeCortarEm(texto, fim)) {
            fim -= Character.charCount(texto.codePointBefore(fim))
        }
        if (fim <= 0) fim = cortePorPontos
        return texto.substring(0, fim)
    }

    /**
     * Regra de fronteira escrita à mão: o `java.text.BreakIterator` do JVM 17
     * dos testes não junta emoji com ZWJ. Cobre o que o título pode partir:
     * marcas que continuam o caractere anterior, ZWJ e pares de bandeira.
     */
    private fun podeCortarEm(texto: String, fim: Int): Boolean {
        if (fim <= 0 || fim >= texto.length) return true
        val antes = texto.codePointBefore(fim)
        val depois = texto.codePointAt(fim)
        if (antes == ZWJ || depois == ZWJ || seJuntaAoAnterior(depois)) return false
        if (ehIndicadorRegional(antes) && ehIndicadorRegional(depois)) {
            return indicadoresRegionaisAntes(texto, fim) % 2 == 0
        }
        return true
    }

    /** Marcas combinantes, o seletor de emoji e os tons de pele continuam o caractere anterior. */
    private fun seJuntaAoAnterior(ponto: Int): Boolean =
        when (Character.getType(ponto)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt() -> true
            else -> ponto == SELETOR_EMOJI || ponto in PRIMEIRO_TOM_DE_PELE..ULTIMO_TOM_DE_PELE
        }

    private fun ehIndicadorRegional(ponto: Int): Boolean =
        ponto in PRIMEIRO_INDICADOR_REGIONAL..ULTIMO_INDICADOR_REGIONAL

    /** Quantos indicadores regionais seguidos há antes do corte; as bandeiras contam em pares. */
    private fun indicadoresRegionaisAntes(texto: String, fim: Int): Int {
        var inicio = fim
        var total = 0
        while (inicio > 0) {
            val ponto = texto.codePointBefore(inicio)
            if (!ehIndicadorRegional(ponto)) break
            total++
            inicio -= Character.charCount(ponto)
        }
        return total
    }

    private const val ZWJ = 0x200D
    private const val SELETOR_EMOJI = 0xFE0F
    private const val PRIMEIRO_TOM_DE_PELE = 0x1F3FB
    private const val ULTIMO_TOM_DE_PELE = 0x1F3FF
    private const val PRIMEIRO_INDICADOR_REGIONAL = 0x1F1E6
    private const val ULTIMO_INDICADOR_REGIONAL = 0x1F1FF

    /** Apara as pontas e corta em [TITULO_MAXIMO]: o que vai no corpo das requisições. */
    fun titulo(texto: String): String = cortarTitulo(texto.trim())
}

/**
 * Tetos de valor que o servidor impõe (`max_digits=10` nos valores em reais e
 * `max_digits=12` no valor original em outra moeda, ambos com `decimal_places=2`),
 * o `LimiteValor` do `LimiteTexto.swift`. Sem eles, um zero a mais no gasto ou no
 * total/diária da viagem voltava 422 e o sync retentava para sempre.
 */
object LimiteValor {
    /** R$ 99.999.999,99. */
    val MAXIMO: java.math.BigDecimal = java.math.BigDecimal("99999999.99")

    /** 9.999.999.999,99 na moeda original. */
    val MAXIMO_ORIGINAL: java.math.BigDecimal = java.math.BigDecimal("9999999999.99")

    /** Frase única do teto, no formulário da viagem e no do gasto. */
    const val MENSAGEM = "O valor máximo é R$ 99.999.999,99"

    /** Frase do teto do valor digitado em outra moeda. */
    const val MENSAGEM_ORIGINAL = "O valor máximo é 9.999.999.999,99"
}
