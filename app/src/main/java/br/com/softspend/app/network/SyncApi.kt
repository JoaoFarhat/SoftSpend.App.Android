package br.com.softspend.app.network

import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.ConviteResponse
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoExtraidoResponse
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
 * O envio do comprovante ([uploadComprovante], [deleteComprovante]) entrou na
 * fase 5a, junto com o `ComprovanteCrypto` (docs/comprovante-android.md §6).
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

    /**
     * `POST /gastos/{gastoId}/comprovante` (cliente de upload): multipart com o
     * campo `imagem`, parte `comprovante.jpg` (`image/jpeg`) ou
     * `comprovante.pdf` (`application/pdf`). O servidor confere os bytes, então
     * o [mime] tem que ser o real.
     */
    suspend fun uploadComprovante(gastoId: Long, bytes: ByteArray, mime: String): GastosDiaResponse

    /** `DELETE /gastos/{gastoId}/comprovante`. */
    suspend fun deleteComprovante(gastoId: Long): GastosDiaResponse

    /**
     * `GET /ciclos/{cicloId}` (o mesmo da [ListasAPI]): só para conferir,
     * depois de um 404 numa viagem de convidado, se a conta ainda participa
     * dela — o 404 de um gasto apagado pelo outro participante não pode tirar
     * a viagem inteira do aparelho.
     */
    suspend fun getCiclo(cicloId: Long): CicloResponse
}

/**
 * Convite e participantes da viagem compartilhada (`docs/viagem-compartilhada.md`
 * §8 do servidor). Em produção quem implementa é o [NetworkManager].
 * O código do convite nunca vai para o log.
 */
interface ViagemCompartilhadaAPI {
    /** `POST /ciclos/{cicloId}/convites` (só o dono, com assinatura): um código novo. */
    suspend fun gerarConvite(cicloId: Long): ConviteResponse

    /** `DELETE /ciclos/{cicloId}/convites`: os códigos em aberto deixam de valer. */
    suspend fun cancelarConvites(cicloId: Long)

    /** `POST /convites/aceitar {codigo}`: entra na viagem e a recebe com dias e gastos. */
    suspend fun aceitarConvite(codigo: String): CicloResponse

    /** `GET /ciclos/{cicloId}/participantes`: dono primeiro, depois os convidados. */
    suspend fun getParticipantes(cicloId: Long): List<MembroResponse>

    /** `DELETE /ciclos/{cicloId}/participantes/{userId}`: o dono tira alguém, ou o convidado sai. */
    suspend fun removerParticipante(cicloId: Long, userId: String)
}

/** A leitura por IA de uma foto de comprovante (`extrairGastoDeImagem` do iOS). */
interface ExtracaoAPI {
    /** `POST /gastos/extrair` (cliente de upload): multipart com o JPEG no campo `imagem`. */
    suspend fun extrairGastoDeImagem(imagem: ByteArray): GastoExtraidoResponse
}
