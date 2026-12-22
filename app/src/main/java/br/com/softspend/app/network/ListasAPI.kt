package br.com.softspend.app.network

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse

/**
 * Chamadas de leitura das listas usadas pelo `RepositorioViagens`, e só elas
 * (`Network/ListasAPI.swift` do iOS): o resumo das viagens (paginado por
 * cursor `antes_de`) e os dias da viagem aberta (paginado por `skip`).
 * Em produção quem implementa é o [NetworkManager]; nos testes, uma falsa.
 */
interface ListasAPI {
    /**
     * `GET /usuario/ciclos/resumo?compartilhadas=true`: [antesDe] é o menor
     * `backendId` da página anterior (`null` na primeira). O app sempre pede as
     * viagens em que é convidado junto com as próprias (o servidor só as manda
     * com o `compartilhadas=true`).
     */
    suspend fun getCiclosResumo(antesDe: Long?, skip: Int = 0, limit: Int): List<CicloResponse>

    /** `GET /ciclos/{id}/dias`: página por `skip` (traz os gastos de cada dia). */
    suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse>

    /**
     * `GET /ciclos/{id}`: a viagem com o `papel` e os `membros` (viagem
     * compartilhada). 404 da API = a conta não tem mais acesso a ela.
     */
    suspend fun getCiclo(cicloId: Long): CicloResponse
}
