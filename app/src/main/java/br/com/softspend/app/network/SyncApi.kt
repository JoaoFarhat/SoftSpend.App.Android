package br.com.softspend.app.network

import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDiaResponse

/**
 * As chamadas de rede do motor de envio, e só elas (`Network/SyncAPI.swift` do
 * iOS; docs/sync-android.md §3). Em produção quem implementa é o
 * [NetworkManager]; nos testes, a `FakeSyncApi`.
 *
 * Todas são `suspend` e lançam [APIError] (fora de 2xx), `IOException` (rede)
 * ou erro de leitura da resposta.
 *
 * **De propósito não existe `PUT /ciclos/{id}/dias/lote`**: o PUT em lote
 * apaga no servidor os dias (com os gastos) que o aparelho não conhece
 * (R3/T3). Dia novo sobe pelo [postDiasLote] e dia removido pelo [deleteDia].
 *
 * O envio do comprovante (`uploadComprovante`, `deleteComprovante`) entra na
 * fase 5, junto com o `ComprovanteCrypto` (§4.8).
 */
interface SyncApi {
    /** `POST /ciclos`. Com um `client_id` que já existe, o servidor devolve a viagem existente. */
    suspend fun postCiclo(pedido: CicloCreateRequest): CicloResponse

    /** `PUT /ciclos/{cicloId}`. */
    suspend fun putCiclo(cicloId: Long, pedido: CicloUpdateRequest): CicloResponse

    /** `DELETE /ciclos/{cicloId}`: o servidor apaga dias e gastos em cascata. */
    suspend fun deleteCiclo(cicloId: Long)

    /** `POST /ciclos/{cicloId}/dias/lote`: só cria (deduplica por `client_id`). */
    suspend fun postDiasLote(cicloId: Long, dias: List<DiaLoteRequest>): List<DiaSoftexResponse>

    /** `DELETE /dias/{diaId}`: o servidor apaga os gastos do dia junto. */
    suspend fun deleteDia(diaId: Long)

    /** `POST /dias/{dia_id}/gastos` (o dia vai em [GastoCreateRequest.diaId]). */
    suspend fun postGasto(pedido: GastoCreateRequest): GastosDiaResponse

    /** `PUT /gastos/{gastoId}`. */
    suspend fun putGasto(gastoId: Long, pedido: GastoUpdateRequest): GastosDiaResponse

    /** `DELETE /gastos/{gastoId}`. */
    suspend fun deleteGasto(gastoId: Long)
}
