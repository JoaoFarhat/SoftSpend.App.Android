// `@EncodeDefault` ainda é experimental no kotlinx.serialization.
@file:OptIn(ExperimentalSerializationApi::class)

package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DataOuNulaDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.network.TextoOuNuloDaAPI
import java.math.BigDecimal
import java.time.Instant
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

// `Models/DTOs/CicloSoftexDTO.swift` do iOS: o que vai e volta nas rotas
// `/ciclos` (docs/sync-android.md §3). A `moeda` da viagem (ISO 4217) vai
// sempre, com padrão "BRL" — o `jsonDaAPI` não escreve valor padrão, então
// ela leva `@EncodeDefault`.

/** `POST /ciclos`. O [clientId] é a chave de idempotência no servidor. */
@Serializable
data class CicloCreateRequest(
    @SerialName("client_id") val clientId: String?,
    val titulo: String,
    @SerialName("valor_total") @Serializable(with = DecimalDaAPI::class) val valorTotal: BigDecimal,
    @Serializable(with = DecimalDaAPI::class) val diaria: BigDecimal,
    val periodo: String,
    @EncodeDefault val moeda: String = CicloSoftex.MOEDA_PADRAO,
    /**
     * A hora em que a viagem foi criada no aparelho (o `criadoEm`), em ISO 8601
     * UTC sem fração. Só no `POST`: o `PUT` não leva o campo.
     */
    @SerialName(CHAVE_CRIADO_EM) @Serializable(with = DataDaAPI::class) val criadoEm: Instant? = null,
)

/** `PUT /ciclos/{id}`. Não leva a lista de dias (T3): dia novo sobe pelo
 *  `POST .../dias/lote` e dia removido pelo `DELETE /dias/{id}`. */
@Serializable
data class CicloUpdateRequest(
    val titulo: String,
    @SerialName("valor_total") @Serializable(with = DecimalDaAPI::class) val valorTotal: BigDecimal,
    @Serializable(with = DecimalDaAPI::class) val diaria: BigDecimal,
    val periodo: String,
    @EncodeDefault val moeda: String = CicloSoftex.MOEDA_PADRAO,
)

/**
 * A viagem que o servidor devolve. [dias] só vem na leitura (fase 3d).
 * [moeda] `null` na resposta de servidor que ainda não conhece o campo (ou
 * com outro tipo): a viagem fica em "BRL" ([moedaOuPadrao]).
 */
@Serializable
data class CicloResponse(
    val id: Long? = null,
    @SerialName("client_id") val clientId: String? = null,
    @SerialName("valor_total") @Serializable(with = DecimalDaAPI::class) val valorTotal: BigDecimal,
    @SerialName("gasto_total") @Serializable(with = DecimalDaAPI::class) val gastoTotal: BigDecimal,
    val periodo: String,
    @Serializable(with = DecimalDaAPI::class) val diaria: BigDecimal,
    val titulo: String,
    val dias: List<DiaSoftexResponse>? = null,
    @Serializable(with = TextoOuNuloDaAPI::class) val moeda: String? = null,
    /** Viagem compartilhada: o papel de quem pediu; ausente (servidor antigo) vale "dono". */
    @Serializable(with = TextoOuNuloDaAPI::class) val papel: String? = null,
    /**
     * Quem participa (dono primeiro). `null` = o servidor não carregou a lista,
     * nunca "sem membros". Lê também `participantes`, o nome de antes da troca
     * no servidor (as duas versões do servidor funcionam).
     */
    @JsonNames("participantes") @Serializable(with = MembrosDaAPI::class) val membros: List<MembroResponse>? = null,
    /** Quando a viagem foi criada, pelo servidor; ausente, `null` ou ilegível vira `null` (fica a hora do aparelho). */
    @SerialName(CHAVE_CRIADO_EM) @Serializable(with = DataOuNulaDaAPI::class) val criadoEm: Instant? = null,
) {
    /** A moeda a gravar no aparelho: a do servidor ou "BRL" (o `CicloSoftex(from:)` do iOS). */
    val moedaOuPadrao: String get() = moeda ?: CicloSoftex.MOEDA_PADRAO

    /** "convidado" ou "dono" (ausente, nulo ou desconhecido). */
    val papelOuPadrao: String get() = PapelNaViagem.normalizar(papel)
}
