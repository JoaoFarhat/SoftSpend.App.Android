package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.services.DiaDoCalendario
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `Models/DTOs/DiaSoftexDTO.swift` do iOS (docs/sync-android.md §3).

/**
 * Um dia do `POST /ciclos/{id}/dias/lote` (só cria; o servidor deduplica por
 * `client_id`). [dataLocal] é o `"yyyy-MM-dd"` do dia (`docs/data-do-dia.md`
 * do iOS): é a data de calendário que o servidor grava. [data] é a meia-noite
 * UTC desse dia (`…T00:00:00Z`), que o servidor antigo também lê como o mesmo
 * dia (docs/fuso-horario.md §3).
 */
@Serializable
data class DiaLoteRequest(
    @SerialName("client_id") val clientId: String?,
    @Serializable(with = DataDaAPI::class) val data: Instant,
    @SerialName("data_local") val dataLocal: String?,
) {
    companion object {
        /** Monta o pedido de um dia (a data de calendário do Room); não depende do fuso do celular. */
        fun de(clientId: String?, dia: LocalDate) =
            DiaLoteRequest(clientId, DiaDoCalendario.instanteNoFio(dia), DiaDoCalendario.texto(dia))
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
     * A data de calendário do dia (docs/fuso-horario.md §3), sem depender do
     * fuso do celular. Com [dataLocal], aquela data; sem ele (servidor antigo)
     * ou ilegível, a data que a heurística [DiaDoCalendario.diaDeCalendario]
     * tira de [data].
     */
    fun dataDoDia(): LocalDate =
        dataLocal?.let(DiaDoCalendario::data) ?: DiaDoCalendario.diaDeCalendario(data)
}
