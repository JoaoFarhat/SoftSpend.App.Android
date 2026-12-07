package br.com.softspend.app.services

/**
 * O título do gasto a partir do nome do estabelecimento (o `tituloDoGasto` de
 * `Services/RegistroApplePay.swift` do iOS; docs/comprovante-android.md
 * §10.2). Nasce na fase 5a; a fatura (5d) e as compras sem viagem (5e/6) o
 * reaproveitam.
 *
 * Espaços das pontas e repetidos saem; MAIÚSCULAS passam pelo
 * [InterpretadorComprovante.formatarTitulo]; vazio vira "Compra no cartão";
 * corta em [LIMITE] caracteres.
 */
object TituloDoGasto {
    const val LIMITE = 60
    const val SEM_NOME = "Compra no cartão"

    fun formatar(estabelecimento: String): String {
        val limpo = estabelecimento.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val base = if (limpo.isEmpty()) SEM_NOME else InterpretadorComprovante.formatarTitulo(limpo)
        return InterpretadorComprovante.prefixo(base, LIMITE).trim()
    }
}
