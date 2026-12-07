package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import java.math.BigDecimal
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `Models/DTOs/GastosDiaDTO.swift` e o `ExpenseTransactionMatchResponse` de
// `Models/DTOs/OpenFinanceDTO.swift` do iOS (docs/sync-android.md §3).

/** `POST /dias/{dia_id}/gastos`. A categoria vai com o `rawValue` do iOS. */
@Serializable
data class GastoCreateRequest(
    @SerialName("client_id") val clientId: String?,
    val titulo: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val categoria: String,
    @SerialName("dia_id") val diaId: Long,
)

/** `PUT /gastos/{id}`. */
@Serializable
data class GastoUpdateRequest(
    val titulo: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val categoria: String,
    @SerialName("dia_id") val diaId: Long?,
)

/**
 * O gasto que o servidor devolve. A [categoria] fica como texto: categoria
 * nova do servidor não derruba a leitura (o banco também guarda o texto cru).
 */
@Serializable
data class GastosDiaResponse(
    val id: Long? = null,
    @SerialName("client_id") val clientId: String? = null,
    @SerialName("dia_id") val diaId: Long? = null,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val titulo: String,
    val categoria: String,
    @SerialName("comprovante_url") val comprovanteUrl: String? = null,
    @SerialName("open_finance_status") val openFinanceStatus: String? = null,
    @SerialName("open_finance_match") val openFinanceMatch: ExpenseTransactionMatchResponse? = null,
)

/**
 * A leitura por IA do comprovante (`POST /gastos/extrair`, o
 * `GastoExtraidoResponse` do iOS). A [categoria] fica como texto: uma
 * categoria que o app não conhece só não é aplicada ([categoriaLida] `null`).
 */
@Serializable
data class GastoExtraidoResponse(
    val titulo: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val categoria: String,
) {
    val categoriaLida: Categoria? get() = Categoria.deValorServidor(categoria)

    /** Nunca imprime o que foi lido. */
    override fun toString(): String = "GastoExtraidoResponse(***)"
}

/** O casamento do gasto com uma transação do cartão (Open Finance). */
@Serializable
data class ExpenseTransactionMatchResponse(
    val id: Long,
    @SerialName("gasto_id") val gastoId: Long,
    @SerialName("cartao_transacao_id") val cartaoTransacaoId: Long,
    @SerialName("provider_transaction_id") val providerTransactionId: String? = null,
    @SerialName("transaction_description") val transactionDescription: String? = null,
    @SerialName("transaction_amount") @Serializable(with = DecimalDaAPI::class) val transactionAmount: BigDecimal? = null,
    @SerialName("transaction_date") @Serializable(with = DataDaAPI::class) val transactionDate: Instant? = null,
    val status: String,
    val score: Int,
    val method: String,
    @SerialName("confirmed_by_user") val confirmedByUser: Boolean,
    @SerialName("matched_at") @Serializable(with = DataDaAPI::class) val matchedAt: Instant,
)

/**
 * `copiarOpenFinance(de:)` do iOS aplicado à resposta do servidor (o
 * `GastosDia(from:)` + `aplicarOpenFinanceStatus` de lá): sem status, volta a
 * `PENDENTE`; sem casamento, os campos do casamento ficam vazios.
 */
fun GastosDia.copiarOpenFinance(de: GastosDiaResponse): GastosDia {
    val match = de.openFinanceMatch
    return copy(
        openFinanceStatusRaw = de.openFinanceStatus ?: GastosDia.OPEN_FINANCE_STATUS_PADRAO,
        openFinanceMatchBackendId = match?.id,
        openFinanceTransactionBackendId = match?.cartaoTransacaoId,
        openFinanceProviderTransactionId = match?.providerTransactionId,
        openFinanceTransactionDescription = match?.transactionDescription,
        openFinanceTransactionAmount = match?.transactionAmount,
        openFinanceTransactionDate = match?.transactionDate,
        openFinanceMatchScore = match?.score,
        openFinanceMatchConfirmed = match?.confirmedByUser ?: false,
    )
}
