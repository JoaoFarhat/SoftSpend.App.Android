package br.com.softspend.app.services

import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.SyncApi
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T3 (docs/sync-android.md §4.3 e §8.4, `EdicaoCicloSyncTests` do iOS): a
 * edição da viagem não usa o `PUT .../dias/lote`, que apagava no servidor os
 * dias (e os gastos) fora da lista deste aparelho. Dia novo sobe pelo
 * `POST .../dias/lote` e dia removido pelo `DELETE /dias/{id}`. Mais o
 * teste novo do Android: o `PUT .../dias/lote` nem existe no [SyncApi].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EdicaoCicloSyncTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Viagem com [qtdDias] dias já no servidor falso; o log de chamadas é zerado. */
    private suspend fun subirViagem(qtdDias: Int, gastosPorDia: Int = 0) {
        cenario.criarViagem(qtdDias, gastosPorDia)
        assertEquals(0, cenario.sync(forcar = true))
        check(api.dias.size == qtdDias)
        api.limparChamadas()
    }

    /** R3: outro aparelho criou um dia (com gasto) que este não conhece. Editar só o título não chama o lote nem apaga nada. */
    @Test fun editarSoOTituloNaoApagaDiaNemGasto() = runTest {
        subirViagem(qtdDias = 3)

        // O que veio de outro aparelho: existe no servidor, não existe aqui.
        val cicloId = api.ciclos.single().id
        api.postDiasLote(cicloId, listOf(DiaLoteRequest.de("dia-outro-aparelho", cenario.hoje())))
        val diaOutro = api.dias.single { it.clientId == "dia-outro-aparelho" }
        api.postGasto(GastoCreateRequest("gasto-outro-aparelho", "Táxi", BigDecimal("30"), "TRANSPORTE", diaOutro.id))
        api.limparChamadas()

        cenario.editarCiclo(cenario.ciclo().id) { it.copy(titulo = "Goiânia, GO") }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_CICLO), api.chamadas)
        assertEquals(4, api.dias.size) // 3 deste aparelho + 1 do outro, intactos
        assertEquals(1, api.gastos.size) // o gasto do outro aparelho sobreviveu
        assertEquals("Goiânia, GO", api.ciclos.single().titulo)
        val dias = cenario.dias()
        assertEquals(3, dias.size)
        assertTrue(dias.all { it.deletadoEm == null && it.syncStatus == SyncStatus.SYNCED })
    }

    /** Estender o período cria dias `pending`; eles sobem pelo `POST .../dias/lote`. */
    @Test fun estenderPeriodoSobeOsDiasNovos() = runTest {
        subirViagem(qtdDias = 3)
        val ciclo = cenario.ciclo()
        val novoDia = cenario.inserirDia(ciclo.id, data = cenario.hoje(3), saldo = ciclo.diaria)
        cenario.editarCiclo(ciclo.id) { it.copy(periodo = "01/09 - 04/09") }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals(4, api.dias.size)
        assertTrue(api.dias.any { it.clientId == novoDia.clientId })
        val dias = cenario.dias()
        assertEquals(4, dias.size)
        assertTrue(dias.all { it.syncStatus == SyncStatus.SYNCED && it.backendId != null })
    }

    /** Reduzir o período apaga só o dia removido, por `DELETE`; os gastos dele concluem junto, sem DELETE próprio. */
    @Test fun reduzirPeriodoApagaSoOsRemovidosPorDelete() = runTest {
        subirViagem(qtdDias = 3)
        val dias = cenario.dias()
        cenario.inserirGasto(dias.first().id, valor = BigDecimal("25"), titulo = "Almoço")
        cenario.inserirGasto(dias.last().id, valor = BigDecimal("40"), titulo = "Jantar")
        assertEquals(0, cenario.sync(forcar = true))
        check(api.gastos.size == 2)
        api.limparChamadas()

        cenario.apagarDiaComGastos(dias.last().id)
        cenario.editarCiclo(cenario.ciclo().id) { it.copy(periodo = "01/09 - 02/09") }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_CICLO, DELETE_DIA), api.chamadas)
        assertEquals(2, api.dias.size)
        assertEquals(listOf("Almoço"), api.gastos.map { it.titulo })
        val depois = cenario.dias()
        assertEquals(2, depois.count { it.deletadoEm == null })
        assertEquals(SyncStatus.SYNCED, depois.single { it.deletadoEm != null }.syncStatus)
        assertEquals(SyncStatus.SYNCED, cenario.gastos().single { it.deletadoEm != null }.syncStatus)
    }

    /** Teste novo (não existe no iOS): o contrato nem tem o `PUT .../dias/lote` — nenhum cenário consegue chamá-lo. */
    @Test fun syncApiNaoTemPutDiasLote() {
        val metodos = SyncApi::class.java.declaredMethods.map { it.name }
        assertFalse(metodos.any { it.startsWith("put", ignoreCase = true) && it.contains("dia", ignoreCase = true) })
        assertEquals(
            setOf(
                "postCiclo", "putCiclo", "deleteCiclo", "postDiasLote", "deleteDia", "postGasto", "putGasto", "deleteGasto",
                // Da fase 5a (envio do comprovante; a leitura por IA fica na `ExtracaoAPI`).
                "uploadComprovante", "deleteComprovante",
                // Da viagem compartilhada (conferir se o convidado ainda participa depois de um 404).
                "getCiclo",
            ),
            metodos.toSet(),
        )
    }

    /** Título com mais de 100 caracteres: cortado só no corpo; o banco guarda o inteiro e a viagem fica `synced`. */
    @Test fun tituloLongoCortadoSoNoCorpo() = runTest {
        val longo = "Viagem ".repeat(20) // 140 caracteres
        cenario.inserirCiclo(titulo = longo)

        assertEquals(0, cenario.sync())

        assertEquals(longo.trim().take(100), api.ciclos.single().titulo)
        assertEquals(100, api.ciclos.single().titulo.length)
        assertEquals(longo, cenario.ciclo().titulo)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
    }

    /** O POST da viagem não copia o `gasto_total` da resposta: os gastos feitos sem internet continuam no total. */
    @Test fun postDaViagemNaoZeraOTotalLocal() = runTest {
        val ciclo = cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        val portao = api.segurar(br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE)
        val tarefa = with(cenario) { iniciarSync() }
        portao.aguardarChegada()

        // A viagem já subiu (o servidor ainda tem total 0) e o total local ficou.
        assertNotNull(cenario.ciclo(ciclo.id)?.backendId)
        assertValor("25", cenario.ciclo(ciclo.id)?.gastoTotal)

        portao.liberar()
        assertEquals(0, tarefa.await())
        assertValor("25", cenario.ciclo().gastoTotal)
    }

    /** O `gasto_total` do PUT só entra sem alteração local nos dias e gastos da viagem (`receberGastoTotalDoServidor`). */
    @Test fun totalDoServidorSoEntraSemAlteracaoLocal() = runTest {
        val ciclo = cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        assertEquals(0, cenario.sync())

        // Gasto novo ainda não enviado + edição da viagem: o PUT sai antes do POST do gasto.
        val dia = cenario.dias().single()
        cenario.inserirGasto(dia.id, valor = BigDecimal("10"), titulo = "Café")
        cenario.somarAoTotal(ciclo.id, BigDecimal("10"))
        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Cuiabá e Chapada") }
        val postGasto = api.segurar(br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO)
        val tarefa = with(cenario) { iniciarSync() }
        postGasto.aguardarChegada()

        // O servidor respondeu ao PUT com total 25 (sem o café): o local (35) ficou.
        assertValor("35", cenario.ciclo().gastoTotal)
        postGasto.liberar()
        assertEquals(0, tarefa.await())

        // Sem nada pendente, o total do servidor (agora 35) entra no PUT seguinte.
        cenario.somarAoTotal(ciclo.id, BigDecimal("1000"))
        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Chapada") }
        assertEquals(0, cenario.sync())
        assertValor("35", cenario.ciclo().gastoTotal)
    }
}
