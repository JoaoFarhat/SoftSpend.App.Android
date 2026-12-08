package br.com.softspend.app.models

import br.com.softspend.app.network.DecimalDaAPI
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

// `Models/DTOs/FaturaDTO.swift` e os DTOs de fatura de
// `Models/DTOs/OpenFinanceDTO.swift` do iOS (docs/comprovante-android.md §9.1).
// `POST /api/faturas/ler` devolve a prévia [FaturaLida]; o corpo de
// `POST /api/faturas` é a mesma [FaturaLida], já sem as compras que a pessoa
// tirou da conferência.
//
// Nada disto vai para log: o `toString` das classes com descrição, valor ou
// emissor não mostra o conteúdo.

/**
 * As datas da fatura (`data`, `fechamento`, `vencimento`) são dia inteiro,
 * "2026-07-21", sem hora nem fuso. O `DataDaAPI` (ISO com hora) não serve:
 * aqui é [LocalDate] dos dois lados, então a data volta igual e casa com o
 * dia local da viagem sem conta de fuso. Outro formato lança
 * [SerializationException] (o `DecodingError` do iOS).
 */
object DiaDaFatura : KSerializer<LocalDate> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.models.DiaDaFatura", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): LocalDate {
        val texto = decoder.decodeString()
        return try {
            LocalDate.parse(texto, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: DateTimeParseException) {
            throw SerializationException("Data inválida: $texto")
        }
    }

    override fun serialize(encoder: Encoder, value: LocalDate) {
        encoder.encodeString(value.format(DateTimeFormatter.ISO_LOCAL_DATE))
    }
}

/** `TipoCompraFatura` do iOS: só [COMPRA] vira gasto; estorno e encargo aparecem, só leitura. */
@Serializable(with = TipoCompraFaturaSerializer::class)
enum class TipoCompraFatura(val valor: String, val rotulo: String) {
    COMPRA("COMPRA", "Compra"),
    ESTORNO("ESTORNO", "Estorno"),
    ENCARGO("ENCARGO", "Encargo"),
    ;

    companion object {
        /** Texto desconhecido (ou ausente) cai em [COMPRA], como o `?? .compra` do iOS. */
        fun deValor(valor: String?): TipoCompraFatura = entries.firstOrNull { it.valor == valor } ?: COMPRA
    }
}

/** Lê o tipo sem quebrar (desconhecido ou `null` = [TipoCompraFatura.COMPRA]); escreve o `rawValue`. */
object TipoCompraFaturaSerializer : KSerializer<TipoCompraFatura> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.models.TipoCompraFatura", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): TipoCompraFatura = TipoCompraFatura.deValor(textoOuNulo(decoder))
    override fun serialize(encoder: Encoder, value: TipoCompraFatura) = encoder.encodeString(value.valor)
}

/** A categoria da compra lida: desconhecida (ou `null`) cai em [Categoria.OUTROS], como no iOS. */
object CategoriaDaFatura : KSerializer<Categoria> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.models.CategoriaDaFatura", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): Categoria =
        Categoria.deValorServidor(textoOuNulo(decoder)) ?: Categoria.OUTROS

    override fun serialize(encoder: Encoder, value: Categoria) = encoder.encodeString(value.valorServidor)
}

/** O texto do campo, ou `null` se veio `null`/não-texto (só o JSON chega aqui). */
private fun textoOuNulo(decoder: Decoder): String? {
    if (decoder !is JsonDecoder) return decoder.decodeString()
    val elemento = decoder.decodeJsonElement() as? JsonPrimitive ?: return null
    return elemento.takeIf { it.isString }?.content
}

/**
 * Vínculo sugerido na prévia: ainda não é um match gravado (não tem id); o
 * [gastoId] é o `backendId` do gasto que bateu.
 */
@Serializable
data class MatchPreviaFatura(
    @SerialName("gasto_id") val gastoId: Long,
    val score: Int,
    val status: String,
) {
    val matchStatus: OpenFinanceMatchStatus? get() = OpenFinanceMatchStatus.deValor(status)
}

/** Uma compra da fatura lida. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CompraLida(
    val indice: Int,
    @Serializable(with = DiaDaFatura::class) val data: LocalDate,
    val descricao: String,
    @Serializable(with = DecimalDaAPI::class) val valor: BigDecimal,
    @SerialName("parcela_atual") val parcelaAtual: Int? = null,
    @SerialName("parcela_total") val parcelaTotal: Int? = null,
    // `@EncodeDefault`: o iOS sempre manda tipo, categoria e `dentro_da_viagem`
    // (o `encode`, não o `encodeIfPresent`), mesmo no valor padrão.
    @EncodeDefault val tipo: TipoCompraFatura = TipoCompraFatura.COMPRA,
    @EncodeDefault @Serializable(with = CategoriaDaFatura::class) val categoria: Categoria = Categoria.OUTROS,
    @SerialName("valor_original") val valorOriginal: String? = null,
    @EncodeDefault @SerialName("dentro_da_viagem") val dentroDaViagem: Boolean = false,
    @SerialName("dia_id") val diaId: Long? = null,
    val match: MatchPreviaFatura? = null,
) {
    /** "parcela 2 de 5", como a conferência mostra; só com mais de uma parcela. */
    val textoParcela: String?
        get() {
            val atual = parcelaAtual ?: return null
            val total = parcelaTotal ?: return null
            return if (total > 1) "parcela $atual de $total" else null
        }

    override fun toString(): String = "CompraLida(indice=$indice, ***)"
}

/** Prévia de `POST /api/faturas/ler` e corpo (filtrado) de `POST /api/faturas`. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FaturaLida(
    val emissor: String? = null,
    @SerialName("final_cartao") val finalCartao: String? = null,
    @Serializable(with = DiaDaFatura::class) val fechamento: LocalDate? = null,
    /** O "Importar" preenche com a data informada quando o arquivo não trouxe (sem ela o POST dá 422). */
    @Serializable(with = DiaDaFatura::class) val vencimento: LocalDate? = null,
    @SerialName("total_fatura") @Serializable(with = DecimalDaAPI::class) val totalFatura: BigDecimal? = null,
    @EncodeDefault val moeda: String = "BRL",
    @SerialName("soma_confere") val somaConfere: Boolean? = null,
    @Serializable(with = DecimalDaAPI::class) val diferenca: BigDecimal? = null,
    @EncodeDefault val avisos: List<String> = emptyList(),
    @EncodeDefault val compras: List<CompraLida> = emptyList(),
) {
    override fun toString(): String = "FaturaLida(compras=${compras.size}, ***)"
}

/**
 * Uma transação da fatura gravada (`CreditCardTransactionResponse` do iOS).
 * Só o [id] é obrigatório: a tela usa [id] e [openFinanceMatch]. Os outros
 * campos não são usados e ficam opcionais (as datas como texto cru): uma
 * resposta com formato inesperado depois do `POST /api/faturas` não pode
 * virar "erro" com a fatura já gravada no servidor.
 */
@Serializable
data class CreditCardTransactionResponse(
    val id: Long,
    @SerialName("cartao_id") val cartaoId: Long? = null,
    @SerialName("fatura_id") val faturaId: Long? = null,
    @SerialName("transaction_id") val transactionId: String? = null,
    val description: String? = null,
    @SerialName("description_raw") val descriptionRaw: String? = null,
    @Serializable(with = DecimalDaAPI::class) val amount: BigDecimal? = null,
    @SerialName("amount_in_account_currency") @Serializable(with = DecimalDaAPI::class)
    val amountInAccountCurrency: BigDecimal? = null,
    @SerialName("currency_code") val currencyCode: String? = null,
    val date: String? = null,
    val category: String? = null,
    val status: String? = null,
    val type: String? = null,
    @SerialName("provider_code") val providerCode: String? = null,
    @SerialName("provider_id") val providerId: String? = null,
    @SerialName("merchant_name") val merchantName: String? = null,
    @SerialName("open_finance_match") val openFinanceMatch: ExpenseTransactionMatchResponse? = null,
) {
    override fun toString(): String = "CreditCardTransactionResponse(id=$id, ***)"
}

/** A fatura gravada com as transações e os vínculos já com id (`CreditCardBillDetailResponse` do iOS). */
@Serializable
data class CreditCardBillDetailResponse(
    val id: Long,
    @SerialName("cartao_id") val cartaoId: Long? = null,
    @SerialName("bill_id") val billId: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("closing_date") val closingDate: String? = null,
    @SerialName("total_amount") @Serializable(with = DecimalDaAPI::class) val totalAmount: BigDecimal? = null,
    @SerialName("currency_code") val currencyCode: String? = null,
    @SerialName("minimum_payment_amount") @Serializable(with = DecimalDaAPI::class)
    val minimumPaymentAmount: BigDecimal? = null,
    @SerialName("allows_installments") val allowsInstallments: Boolean? = null,
    val transacoes: List<CreditCardTransactionResponse> = emptyList(),
) {
    override fun toString(): String = "CreditCardBillDetailResponse(id=$id, transacoes=${transacoes.size})"
}
