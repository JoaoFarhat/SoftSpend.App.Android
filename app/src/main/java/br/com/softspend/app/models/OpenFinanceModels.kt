package br.com.softspend.app.models

/**
 * `OpenFinanceMatchStatus` de `Models/OpenFinanceModels.swift` do iOS. [valor]
 * é o `rawValue` de lá, gravado na coluna `openFinanceStatusRaw` do gasto.
 * As tabelas de cartão, fatura e transação são da fase 6.
 */
enum class OpenFinanceMatchStatus(val valor: String, val titulo: String) {
    PENDENTE("PENDENTE", "Aguardando fatura"),
    AUTO_MATCHED("AUTO_MATCHED", "Na fatura"),
    REVIEW("REVIEW", "Revisar"),
    CONFIRMED("CONFIRMED", "Confirmado"),
    ;

    companion object {
        /** `null` para um texto desconhecido; o gasto cai em [PENDENTE], como o `?? .pendente` do iOS. */
        fun deValor(valor: String?): OpenFinanceMatchStatus? = entries.firstOrNull { it.valor == valor }
    }
}
