package br.com.softspend.app.network

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse

/**
 * `FakeListasAPI` dos testes (o `FakeListasAPI` do iOS): devolve as páginas
 * configuradas e grava os parâmetros de cada chamada.
 */
class FakeListasAPI : ListasAPI {
    var paginasDeResumo: List<List<CicloResponse>> = emptyList()
    var diasPorCiclo: Map<Long, List<List<DiaSoftexResponse>>> = emptyMap()
    val chamadasResumo = mutableListOf<Triple<Long?, Int, Int>>()
    val chamadasDias = mutableListOf<Triple<Long, Int, Int>>()

    override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> {
        chamadasResumo += Triple(antesDe, skip, limit)
        return paginasDeResumo.getOrElse(chamadasResumo.size - 1) { emptyList() }
    }

    override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> {
        chamadasDias += Triple(cicloId, skip, limit)
        return diasPorCiclo[cicloId]?.getOrElse(skip / limit) { emptyList() } ?: emptyList()
    }
}
