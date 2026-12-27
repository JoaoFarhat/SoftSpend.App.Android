package br.com.softspend.app.models

import br.com.softspend.app.network.ComChavesNulas
import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DataOuNulaDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.network.DecimalOuNuloDaAPI
import br.com.softspend.app.network.TextoOuNuloDaAPI
import java.math.BigDecimal
import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// `Models/DTOs/GastosDiaDTO.swift` (com os campos de moeda do PR #304) e o `ExpenseTransactionMatchResponse` de
// `Models/DTOs/OpenFinanceDTO.swift` do iOS (docs/sync-android.md §3).

/**
 * As três chaves de moeda do gasto (`moeda_original`, `valor_original`,
 * `cotacao`): vão **sempre** no POST e no PUT, com `null` explícito no gasto
 * em reais (chave ausente faz o servidor manter o valor antigo).
 */
internal val CHAVES_DE_MOEDA_DO_GASTO = listOf("moeda_original", "valor_original", "cotacao")

/**
 * `POST /dias/{dia_id}/gastos`. A categoria vai com o `rawValue` do iOS.
 * Moeda ([moedaOriginal] em ISO 4217, [valorOriginal] nela e a [cotacao]
 * usada para chegar ao [valor] em reais): `null` no gasto em reais. O corpo
 * sai pelo [serializadorDaAPI], que manda as três chaves mesmo nulas.
 */
@Serializable
data class GastoCreateRequest(
    @SerialName("client_id") val clientId: String?,
    val titulo: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val categoria: String,
    @SerialName("dia_id") val diaId: Long,
    @SerialName("moeda_original") val moedaOriginal: String? = null,
    @SerialName("valor_original") @Serializable(with = DecimalDaAPI::class) val valorOriginal: BigDecimal? = null,
    @Serializable(with = DecimalDaAPI::class) val cotacao: BigDecimal? = null,
    /** Quem pagou (texto cru): sem marca (`null`), a chave não vai (o servidor grava "não informado"). */
    @SerialName(CHAVE_PAGO_POR) val pagoPor: String? = null,
    /**
     * A hora em que o gasto foi lançado no aparelho (o `criadoEm`), em ISO 8601
     * UTC sem fração. Só no `POST`: o `PUT` não leva o campo.
     */
    @SerialName(CHAVE_CRIADO_EM) @Serializable(with = DataDaAPI::class) val criadoEm: Instant? = null,
) {
    companion object {
        /** O corpo do pedido com as três chaves de moeda sempre presentes. */
        val serializadorDaAPI: KSerializer<GastoCreateRequest> by lazy { ComChavesNulas(serializer(), CHAVES_DE_MOEDA_DO_GASTO) }
    }
}

/**
 * `PUT /gastos/{id}`. O corpo sai pelo [serializadorDaAPI]: as três chaves
 * de moeda vão sempre, com `null` explícito no gasto em reais (um gasto
 * editado de euros para reais não pode ficar com a cotação velha).
 *
 * A chave `pago_por` vai **só** com [incluirPagoPor] (a pessoa mexeu na
 * marca): com o [pagoPor] ou com `null` explícito (limpou). Sem mexer, a chave
 * fica de fora e o servidor mantém a marca gravada — inclusive uma posta em
 * outro aparelho.
 */
@Serializable
data class GastoUpdateRequest(
    val titulo: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    val categoria: String,
    @SerialName("dia_id") val diaId: Long?,
    @SerialName("moeda_original") val moedaOriginal: String? = null,
    @SerialName("valor_original") @Serializable(with = DecimalDaAPI::class) val valorOriginal: BigDecimal? = null,
    @Serializable(with = DecimalDaAPI::class) val cotacao: BigDecimal? = null,
    @SerialName(CHAVE_PAGO_POR) val pagoPor: String? = null,
    @Transient val incluirPagoPor: Boolean = false,
) {
    companion object {
        /** O corpo do pedido: as três chaves de moeda sempre, e `pago_por` só quando [incluirPagoPor]. */
        val serializadorDaAPI: KSerializer<GastoUpdateRequest> by lazy { CorpoDoPutDoGasto(serializer()) }
    }
}

internal const val CHAVE_PAGO_POR = "pago_por"

/** A hora de criação do gasto e da viagem: vai no `POST` e volta na resposta. */
internal const val CHAVE_CRIADO_EM = "criado_em"

/**
 * O corpo do `PUT` do gasto. O [jsonDaAPI][br.com.softspend.app.network.jsonDaAPI]
 * omite `null` (`explicitNulls = false`), o que esconderia o "limpou a marca";
 * aqui a chave `pago_por` é decidida pelo [GastoUpdateRequest.incluirPagoPor],
 * nunca pelo serializador: entra com o valor ou `null`, ou sai do corpo.
 */
private class CorpoDoPutDoGasto(base: KSerializer<GastoUpdateRequest>) : KSerializer<GastoUpdateRequest> {
    private val comMoeda = ComChavesNulas(base, CHAVES_DE_MOEDA_DO_GASTO)

    override val descriptor: SerialDescriptor = comMoeda.descriptor

    override fun serialize(encoder: Encoder, value: GastoUpdateRequest) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("O corpo do PUT do gasto só sai em JSON")
        val objeto = json.json.encodeToJsonElement(comMoeda, value).jsonObject
        val corpo = if (value.incluirPagoPor) {
            objeto + (CHAVE_PAGO_POR to (value.pagoPor?.let { JsonPrimitive(it) } ?: JsonNull))
        } else {
            objeto - CHAVE_PAGO_POR
        }
        json.encodeJsonElement(JsonObject(corpo))
    }

    override fun deserialize(decoder: Decoder): GastoUpdateRequest = comMoeda.deserialize(decoder)
}

/**
 * O gasto que o servidor devolve. A [categoria] fica como texto: categoria
 * nova do servidor não derruba a leitura (o banco também guarda o texto cru).
 * Os campos de moeda são opcionais e tolerantes: a [cotacao] vem como texto,
 * o [valorOriginal] como número ou texto; ausente, nulo ou ilegível vira
 * `null` (servidor antigo, sem os campos, não quebra a lista).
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
    @SerialName("moeda_original") @Serializable(with = TextoOuNuloDaAPI::class) val moedaOriginal: String? = null,
    @SerialName("valor_original") @Serializable(with = DecimalOuNuloDaAPI::class) val valorOriginal: BigDecimal? = null,
    @Serializable(with = DecimalOuNuloDaAPI::class) val cotacao: BigDecimal? = null,
    /** Quem pagou, cru: ausente, `null` ou de outro tipo vira `null`; texto desconhecido fica (o gasto lê como "não informado"). */
    @SerialName(CHAVE_PAGO_POR) @Serializable(with = TextoOuNuloDaAPI::class) val pagoPor: String? = null,
    /** Id da conta que lançou (viagem compartilhada); ausente, `null` ou de outro tipo vira `null` (= do dono). */
    @SerialName("lancado_por") @Serializable(with = TextoOuNuloDaAPI::class) val lancadoPor: String? = null,
    /** Quando o gasto foi lançado, pelo servidor; ausente, `null` ou ilegível vira `null` (fica a hora do aparelho). */
    @SerialName(CHAVE_CRIADO_EM) @Serializable(with = DataOuNulaDaAPI::class) val criadoEm: Instant? = null,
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
 * Os três campos de moeda do servidor (o `salvarOuAtualizarGastoLocal` do
 * iOS): ausentes na resposta, voltam a `null` (gasto em reais). Só para item
 * sem alteração local — quem chama confere antes.
 */
fun GastosDia.copiarMoeda(de: GastosDiaResponse): GastosDia =
    copy(moedaOriginal = de.moedaOriginal, valorOriginal = de.valorOriginal, cotacao = de.cotacao)

/**
 * Quem pagou, do servidor: ausente na resposta, volta a "não informado".
 * Texto desconhecido é guardado cru (lido como "não informado" e nunca
 * reenviado, porque não liga o `pagoPorMexido`). Só para item sem alteração
 * local — quem chama confere antes.
 */
fun GastosDia.copiarPagoPor(de: GastosDiaResponse): GastosDia = copy(pagoPor = de.pagoPor, pagoPorMexido = false)

/**
 * Quem lançou, do servidor (só leitura: nunca sobe, então vale gravar sempre,
 * mesmo no gasto com alteração local). Resposta sem o campo não apaga o que
 * o aparelho já sabe.
 */
fun GastosDia.copiarLancadoPor(de: GastosDiaResponse): GastosDia =
    if (de.lancadoPor == null) this else copy(lancadoPor = de.lancadoPor)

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
