package br.com.softspend.app.services

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.ListasAPI
import java.math.BigDecimal

/**
 * A `ListasAPI` que o `RepositorioViagens` lê, servindo o que a
 * [FakeSyncApi] gravou, com os campos de moeda e os da viagem compartilhada
 * (`papel`, `membros`, `lancado_por`). O `gastoTotal` é o somado dos gastos do
 * servidor, e a paginação segue o formato real: resumo por `antes_de` (menor
 * `backendId` da página anterior), dias por `skip`. Viagem de que a conta
 * saiu ([FakeSyncApi.tirarAcesso]) some do resumo e dá 404 da API no resto.
 *
 * [ajustarCiclo] e [ajustarGasto] mexem na resposta antes de entregar: o
 * teste simula outro aparelho editando no servidor, ou um servidor antigo
 * que não manda os campos.
 */
internal class ListasDoServidorFalso(private val api: FakeSyncApi) : ListasAPI {
    @Volatile var ajustarCiclo: (CicloResponse) -> CicloResponse = { it }
    @Volatile var ajustarGasto: (GastosDiaResponse) -> GastosDiaResponse = { it }

    override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> =
        api.ciclos.sortedByDescending { it.id }
            .filter { antesDe == null || it.id < antesDe }
            .filterNot { api.semAcessoA(it.id) }
            .drop(skip).take(limit)
            .map { resposta(it) }

    override suspend fun getCiclo(cicloId: Long): CicloResponse {
        if (api.semAcessoA(cicloId)) throw FakeSyncApi.naoEncontrado()
        val ciclo = api.ciclos.firstOrNull { it.id == cicloId } ?: throw FakeSyncApi.naoEncontrado()
        return resposta(ciclo)
    }

    private fun resposta(c: FakeSyncApi.CicloRemoto): CicloResponse {
        val idsDias = api.dias.filter { it.cicloId == c.id }.map { it.id }.toSet()
        return ajustarCiclo(
            CicloResponse(
                id = c.id, clientId = c.clientId, valorTotal = c.valorTotal,
                gastoTotal = api.gastos.filter { it.diaId in idsDias }
                    .fold(BigDecimal.ZERO) { total, g -> total + g.valor },
                periodo = c.periodo, diaria = c.diaria, titulo = c.titulo, moeda = c.moeda,
                papel = c.papel, membros = c.membros, criadoEm = c.criadoEm,
            ),
        )
    }

    override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> {
        if (api.semAcessoA(cicloId)) throw FakeSyncApi.naoEncontrado()
        return api.dias.filter { it.cicloId == cicloId }.sortedBy { it.id }.drop(skip).take(limit)
            .map { d ->
                DiaSoftexResponse(
                    id = d.id, clientId = d.clientId, data = d.data,
                    dataLocal = d.dataLocal, saldo = d.saldo,
                    gastos = api.gastos.filter { it.diaId == d.id }.sortedBy { it.id }.map { g ->
                        ajustarGasto(
                            GastosDiaResponse(
                                id = g.id, clientId = g.clientId, diaId = g.diaId,
                                valor = g.valor, titulo = g.titulo, categoria = g.categoria,
                                comprovanteUrl = api.comprovanteUrl(g.id),
                                moedaOriginal = g.moedaOriginal, valorOriginal = g.valorOriginal, cotacao = g.cotacao,
                                pagoPor = g.pagoPor,
                                lancadoPor = g.lancadoPor,
                                criadoEm = g.criadoEm,
                            ),
                        )
                    },
                )
            }
    }
}
