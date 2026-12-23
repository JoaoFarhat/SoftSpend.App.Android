package br.com.softspend.app.network

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse

/**
 * `FakeListasAPI` dos testes (o `FakeListasAPI` do iOS): devolve as páginas
 * configuradas e grava os parâmetros de cada chamada. `erroNa*` joga exceção
 * na N-ésima chamada (1 = a primeira); `durante` roda dentro da chamada — o
 * teste escreve no banco "durante" a leitura.
 */
class FakeListasAPI : ListasAPI {
    var paginasDeResumo: List<List<CicloResponse>> = emptyList()
    var diasPorCiclo: Map<Long, List<List<DiaSoftexResponse>>> = emptyMap()
    val chamadasResumo = mutableListOf<Triple<Long?, Int, Int>>()
    val chamadasDias = mutableListOf<Triple<Long, Int, Int>>()

    var erroNaChamadaResumo: Int? = null
    var erroNaChamadaDias: Int? = null
    var duranteResumo: (suspend (Int) -> Unit)? = null
    var duranteDias: (suspend (Int) -> Unit)? = null

    override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> {
        chamadasResumo += Triple(antesDe, skip, limit)
        val n = chamadasResumo.size
        duranteResumo?.invoke(n)
        if (n == erroNaChamadaResumo) throw APIError.ServerError("leitura falhou", "req-$n", 500)
        // Como a API de verdade: `antes_de` é o menor id da página anterior; uma
        // página que falhou continua sendo pedida de novo, não "consumida".
        if (antesDe == null) return paginasDeResumo.getOrElse(0) { emptyList() }
        val anterior = paginasDeResumo.indexOfFirst { p -> p.mapNotNull { it.id }.minOrNull() == antesDe }
        return if (anterior < 0) emptyList() else paginasDeResumo.getOrElse(anterior + 1) { emptyList() }
    }

    override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> {
        chamadasDias += Triple(cicloId, skip, limit)
        val n = chamadasDias.size
        duranteDias?.invoke(n)
        erroEmTudoDaViagem?.let { throw it }
        if (n == erroNaChamadaDias) throw APIError.ServerError("leitura falhou", "req-$n", 500)
        return diasPorCiclo[cicloId]?.getOrElse(skip / limit) { emptyList() } ?: emptyList()
    }

    /** O que o `GET /ciclos/{id}` devolve; sem entrada, a viagem das páginas do resumo, ou 404 da API. */
    var ciclosPorId: Map<Long, CicloResponse> = emptyMap()
    val chamadasCiclo = mutableListOf<Long>()

    /** Com valor, todo `getDias` e `getCiclo` lança este erro (a conta saiu da viagem: 404 da API). */
    var erroEmTudoDaViagem: Exception? = null

    override suspend fun getCiclo(cicloId: Long): CicloResponse {
        chamadasCiclo += cicloId
        erroEmTudoDaViagem?.let { throw it }
        return ciclosPorId[cicloId]
            ?: paginasDeResumo.flatten().firstOrNull { it.id == cicloId }
            ?: throw APIError.ServerError("Ciclo não encontrado", "req-ciclo", 404)
    }
}
