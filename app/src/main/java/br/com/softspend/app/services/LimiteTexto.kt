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
     *  bandeira vale 2), sem mexer nos espaços. */
    fun cortarTitulo(texto: String): String {
        if (texto.codePointCount(0, texto.length) <= TITULO_MAXIMO) return texto
        return texto.substring(0, texto.offsetByCodePoints(0, TITULO_MAXIMO))
    }

    /** Apara as pontas e corta em [TITULO_MAXIMO]: o que vai no corpo das requisições. */
    fun titulo(texto: String): String = cortarTitulo(texto.trim())
}
