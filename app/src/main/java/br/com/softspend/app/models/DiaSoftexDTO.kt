package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.services.DiaDoCalendario
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `Models/DTOs/DiaSoftexDTO.swift` do iOS (docs/sync-android.md §3).

/**
 * Um dia do `POST /ciclos/{id}/dias/lote` (só cria; o servidor deduplica por
 * `client_id`). [dataLocal] é o `"yyyy-MM-dd"` do dia no fuso do aparelho
 * (`docs/data-do-dia.md` do iOS): é a data de calendário que o servidor grava.
 */
@Serializable
data class DiaLoteRequest(
    @SerialName("client_id") val clientId: String?,
    @Serializable(with = DataDaAPI::class) val data: Instant,
    @SerialName("data_local") val dataLocal: String?,
) {
    companion object {
        /** Monta o pedido com o `data_local` de [data] no fuso do aparelho. */
        fun de(clientId: String?, data: Instant, fuso: ZoneId = ZoneId.systemDefault()) =
            DiaLoteRequest(clientId, data, DiaDoCalendario.texto(data, fuso))
    }
}

/** O dia que o servidor devolve. [dataLocal] é opcional: servidor antigo não manda. */
@Serializable
data class DiaSoftexResponse(
    val id: Long? = null,
    @SerialName("client_id") val clientId: String? = null,
    @Serializable(with = DataDaAPI::class) val data: Instant,
    @SerialName("data_local") val dataLocal: String? = null,
    @Serializable(with = DecimalDaAPI::class) val saldo: BigDecimal,
    val gastos: List<GastosDiaResponse>? = null,
) {
    /**
     * A data do dia como o app guarda (`DiaSoftex(from:)` do iOS): com
     * [dataLocal], o início daquele dia no fuso do aparelho — dois aparelhos
     * em fusos diferentes concordam sobre qual é o dia; sem ele (ou ilegível),
     * a [data] como veio.
     */
    fun dataNoAparelho(fuso: ZoneId = ZoneId.systemDefault()): Instant =
        dataLocal?.let { DiaDoCalendario.inicioDoDia(it, fuso) } ?: data
}
