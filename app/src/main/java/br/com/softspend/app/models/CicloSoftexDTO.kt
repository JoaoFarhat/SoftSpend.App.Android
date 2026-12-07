package br.com.softspend.app.models

import br.com.softspend.app.network.DecimalDaAPI
import java.math.BigDecimal
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `Models/DTOs/CicloSoftexDTO.swift` do iOS: o que vai e volta nas rotas
// `/ciclos` (docs/sync-android.md §3). `moeda` não vai: as requisições do iOS
// não a enviam (§9, pergunta 2).

/** `POST /ciclos`. O [clientId] é a chave de idempotência no servidor. */
@Serializable
data class CicloCreateRequest(
    @SerialName("client_id") val clientId: String?,
    val titulo: String,
    @SerialName("valor_total") @Serializable(with = DecimalDaAPI::class) val valorTotal: BigDecimal,
    @Serializable(with = DecimalDaAPI::class) val diaria: BigDecimal,
    val periodo: String,
)

/** `PUT /ciclos/{id}`. Não leva a lista de dias (T3): dia novo sobe pelo
 *  `POST .../dias/lote` e dia removido pelo `DELETE /dias/{id}`. */
@Serializable
data class CicloUpdateRequest(
    val titulo: String,
    @SerialName("valor_total") @Serializable(with = DecimalDaAPI::class) val valorTotal: BigDecimal,
    @Serializable(with = DecimalDaAPI::class) val diaria: BigDecimal,
    val periodo: String,
)

/** A viagem que o servidor devolve. [dias] só vem na leitura (fase 3d). */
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
)
