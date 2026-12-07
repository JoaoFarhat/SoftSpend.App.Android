package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O servidor apaga os filhos junto com o pai (docs/sync-android.md §4.3 e
 * §8.5, `ApagarEmCascataTests` e `CicloApagadoSyncTests` do iOS): item
 * apagado debaixo de pai apagado não manda `DELETE` próprio e conclui junto
 * quando o do pai termina (sucesso ou 404 da API). Filho de pai apagado não
 * sobe nem conta como pendente (T8).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApagarEmCascataTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Viagem com [qtdDias] dias e [gastosPorDia] gastos em cada, já no servidor; log de chamadas zerado. */
    private suspend fun subirViagem(qtdDias: Int, gastosPorDia: Int) {
        cenario.criarViagem(qtdDias, gastosPorDia)
        assertEquals(0, cenario.sync(forcar = true))
        check(api.dias.size == qtdDias && api.gastos.size == qtdDias * gastosPorDia)
        api.limparChamadas()
    }

    /** (a) Encurtar a viagem: só o `DELETE` do dia — um pedido, não um por gasto — e dia e gastos concluem juntos. */
    @Test fun diaApagadoNaoMandaDeleteDosGastos() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 3)
        cenario.apagarDiaComGastos(cenario.dias().last().id)

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(3, api.gastos.size) // os do dia que ficou
        assertEquals(SyncStatus.SYNCED, cenario.dias().single { it.deletadoEm != null }.syncStatus)
        val gastos = cenario.gastos()
        assertEquals(6, gastos.size)
        assertTrue(gastos.all { it.syncStatus == SyncStatus.SYNCED })
        assertEquals(3, gastos.count { it.deletadoEm != null })
    }

    /** (b) `DELETE` do dia falhou: os gastos apagados dele não concluem; sem a falha, concluem junto no sync seguinte. */
    @Test fun falhaNoDeleteDoDiaSeguraOsGastosAteConcluir() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 3)
        cenario.apagarDiaComGastos(cenario.dias().last().id)
        api.falhar(DELETE_DIA)

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(6, api.gastos.size)
        val marcados = cenario.gastos().filter { it.deletadoEm != null }
        assertEquals(3, marcados.size)
        assertTrue(marcados.all { it.syncStatus == SyncStatus.PENDING })
        assertEquals(SyncStatus.FAILED, cenario.dias().single { it.deletadoEm != null }.syncStatus)

        api.pararDeFalhar(DELETE_DIA)
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(3, api.gastos.size)
        assertEquals(SyncStatus.SYNCED, cenario.dias().single { it.deletadoEm != null }.syncStatus)
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED })
    }

    /** (c) Gasto apagado sozinho, com o dia vivo: o `DELETE` próprio continua saindo. */
    @Test fun gastoApagadoComDiaVivoMandaDeleteProprio() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 3)
        val gasto = cenario.gastos().first()
        cenario.somarAoTotal(cenario.ciclo().id, gasto.valor.negate())
        cenario.editarGasto(gasto.id) { it.copy(deletadoEm = cenario.agora) }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_GASTO), api.chamadas)
        assertEquals(5, api.gastos.size)
        assertEquals(2, api.dias.size)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gasto.id)?.syncStatus)
    }

    /** (d) Viagem apagada com um dia (e os gastos dele) já marcado: só o `DELETE` da viagem, e todos concluem. */
    @Test fun viagemApagadaMandaSoODeleteDaViagem() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 3)
        cenario.apagarDiaComGastos(cenario.dias().last().id)
        cenario.editarCiclo(cenario.ciclo().id) { it.copy(deletadoEm = cenario.agora) }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_CICLO), api.chamadas)
        assertTrue(api.ciclos.isEmpty() && api.dias.isEmpty() && api.gastos.isEmpty())
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
        assertTrue(cenario.dias().filter { it.deletadoEm != null }.all { it.syncStatus == SyncStatus.SYNCED })
        val apagados = cenario.gastos().filter { it.deletadoEm != null }
        assertEquals(3, apagados.size)
        assertTrue(apagados.all { it.syncStatus == SyncStatus.SYNCED })
    }

    /** (e) `DELETE` do dia com 404 da API: o dia já não existe lá; dia e gastos concluem como num sucesso. */
    @Test fun deleteDoDiaCom404DaApiConcluiDiaEGastos() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 2)
        cenario.apagarDiaComGastos(cenario.dias().last().id)
        api.falhar(DELETE_DIA, FakeSyncApi.naoEncontrado())

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.dias().single { it.deletadoEm != null }.syncStatus)
        val marcados = cenario.gastos().filter { it.deletadoEm != null }
        assertEquals(2, marcados.size)
        assertTrue(marcados.all { it.syncStatus == SyncStatus.SYNCED })

        // Nada ficou aguardando envio: um novo sync não chama a API.
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())
    }

    /** (f) `DELETE` do dia com 404 **sem** `request_id` (rota inexistente): falha comum e os gastos ficam; depois conclui tudo. */
    @Test fun deleteDoDiaCom404SemRequestIdFalhaESeguraGastos() = runTest {
        subirViagem(qtdDias = 2, gastosPorDia = 2)
        cenario.apagarDiaComGastos(cenario.dias().last().id)
        api.falhar(DELETE_DIA, FakeSyncApi.rotaInexistente())

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(4, api.gastos.size)
        assertEquals(2, api.dias.size)
        val dia = cenario.dias().single { it.deletadoEm != null }
        assertEquals(SyncStatus.FAILED, dia.syncStatus)
        assertEquals(1, dia.tentativas)
        val marcados = cenario.gastos().filter { it.deletadoEm != null }
        assertEquals(2, marcados.size)
        assertTrue(marcados.all { it.syncStatus == SyncStatus.PENDING && it.tentativas == 0 })

        api.pararDeFalhar(DELETE_DIA)
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(2, api.gastos.size)
        assertEquals(SyncStatus.SYNCED, cenario.dias().single { it.deletadoEm != null }.syncStatus)
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED })
    }

    /** R8/T8: dia e gasto novos numa viagem que o usuário apaga não sobem; só o `DELETE` da viagem, e nada conta como pendente. */
    @Test fun apagarCicloNaoSobeFilhosPendentes() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync(forcar = true))
        api.limparChamadas()

        val ciclo = cenario.ciclo()
        val diaNovo = cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        cenario.inserirGasto(diaNovo.id, valor = BigDecimal("40"), titulo = "Jantar")
        // Como a exclusão da viagem faz: marca só a viagem; os filhos continuam vivos.
        cenario.editarCiclo(ciclo.id) { it.copy(deletadoEm = cenario.agora) }
        assertEquals(0, cenario.engine.contarPendentes(cenario.userId))

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_CICLO), api.chamadas)
        assertTrue(api.ciclos.isEmpty() && api.dias.isEmpty() && api.gastos.isEmpty())
        val dias = cenario.dias()
        val gastos = cenario.gastos()
        assertEquals(2, dias.size)
        assertEquals(2, gastos.size)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
        assertTrue(dias.all { it.deletadoEm == null })
        assertTrue(gastos.any { it.syncStatus == SyncStatus.PENDING })
    }

    /** Gasto `pending` num dia já apagado: não sobe nem conta; o `DELETE` do dia resolve no servidor. */
    @Test fun gastoPendenteEmDiaApagadoNaoSobe() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync(forcar = true))
        api.limparChamadas()

        val dia = cenario.dias().single()
        val jantar = cenario.inserirGasto(dia.id, valor = BigDecimal("40"), titulo = "Jantar")
        // Só o dia é marcado: o gasto novo continua pendente e vivo.
        cenario.editarDia(dia.id) { it.copy(deletadoEm = cenario.agora) }

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertTrue(api.dias.isEmpty())
        assertTrue(api.gastos.isEmpty())
        assertEquals(2, cenario.gastos().size)
        assertNull(cenario.gasto(jantar.id)?.backendId)
    }
}
