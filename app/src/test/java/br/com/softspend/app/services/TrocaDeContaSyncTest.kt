package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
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
 * Trocar de conta no meio do envio não pode mandar dados de uma conta com o
 * login da outra (docs/sync-android.md §4.7 e §8.8, `TrocaDeContaSyncTests`
 * do iOS). O motor confere o logado antes e depois de cada chamada e, se ele
 * mudou, para sem marcar nada (sem falha, sem sucesso, sem descarte).
 *
 * O `logoutNoMeioNaoRodaAVoltaGuardada` do iOS testa o `SyncManager` (a volta
 * guardada) e entra com ele na fase 3c.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrocaDeContaSyncTest {

    private val cenario = CenarioDeSync(userId = "A")
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Como o item estava antes do envio: nada marcado. */
    private fun esperarIntocado(estado: EstadoSync) {
        assertEquals(SyncStatus.PENDING, estado.syncStatus)
        assertEquals(0, estado.tentativas)
        assertNull(estado.syncError)
        assertNull(estado.proximaTentativaEm)
    }

    /** Gasto novo (ainda não enviado) no dia que já existe, somado ao total. */
    private suspend fun lancarGasto() {
        cenario.inserirGasto(cenario.dias().single().id)
        cenario.somarAoTotal(cenario.ciclo().id, BigDecimal("25"))
    }

    /** (a) A sai e B entra com o POST da viagem de A em voo: nada mais é chamado e a resposta é ignorada. */
    @Test fun trocaDuranteOPostDaViagemNaoEnviaMaisNada() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        val portao = api.segurar(POST_CICLO)
        val tarefa = with(cenario) { iniciarSync() }
        assertTrue("o sync não chegou ao postCiclo", portao.chegouAntes(tarefa))

        cenario.usuario.id = "B"
        portao.liberar()

        assertEquals(3, tarefa.await())
        assertEquals(listOf(POST_CICLO), api.chamadas)
        val ciclo = cenario.ciclo()
        assertNull(ciclo.backendId)
        esperarIntocado(ciclo.estadoSync)
        val dia = cenario.dias().single()
        assertNull(dia.backendId)
        esperarIntocado(dia.estadoSync)
        val gasto = cenario.gastos().single()
        assertNull(gasto.backendId)
        assertNull(gasto.deletadoEm)
        esperarIntocado(gasto.estadoSync)
    }

    /** Quando A entra de novo, tudo sobe; o `client_id` faz o servidor devolver a viagem já criada, sem duplicar. */
    @Test fun quandoODonoVoltaTudoSobeSemDuplicar() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        val portao = api.segurar(POST_CICLO)
        val tarefa = with(cenario) { iniciarSync() }
        assertTrue("o sync não chegou ao postCiclo", portao.chegouAntes(tarefa))
        cenario.usuario.id = "B"
        portao.liberar()
        tarefa.await()

        cenario.usuario.id = "A"
        api.limparChamadas()
        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(1, api.ciclos.size)
        assertEquals(1, api.gastos.size)
        assertEquals(SyncStatus.SYNCED, cenario.gastos().single().syncStatus)
    }

    /** Logout puro (ninguém logado) no meio do envio também para tudo. */
    @Test fun logoutDuranteOEnvioParaTudo() = runTest {
        cenario.criarViagemOffline()
        val portao = api.segurar(POST_CICLO)
        val tarefa = with(cenario) { iniciarSync() }
        assertTrue("o sync não chegou ao postCiclo", portao.chegouAntes(tarefa))
        cenario.usuario.id = null
        portao.liberar()
        tarefa.await()

        assertEquals(listOf(POST_CICLO), api.chamadas)
        esperarIntocado(cenario.ciclo().estadoSync)
    }

    /** Com outra conta já logada quando o sync começa, nenhuma chamada sai. */
    @Test fun outraContaJaLogadaNaoChamaAAPI() = runTest {
        cenario.criarViagemOffline()
        cenario.usuario.id = "B"

        assertEquals(3, cenario.sync())

        assertTrue(api.chamadas.isEmpty())
        esperarIntocado(cenario.gastos().single().estadoSync)
    }

    /** (b) 404 da API no POST do gasto de A chegado depois da troca: não prova nada; o gasto **não** é descartado. */
    @Test fun notFoundDepoisDaTrocaNaoDescartaOGasto() = runTest {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        lancarGasto()
        api.limparChamadas()
        val portao = api.segurar(POST_GASTO)
        api.falhar(POST_GASTO, FakeSyncApi.naoEncontrado())

        val tarefa = with(cenario) { iniciarSync() }
        assertTrue("o sync não chegou ao postGasto", portao.chegouAntes(tarefa))
        cenario.usuario.id = "B"
        portao.liberar()
        tarefa.await()

        assertEquals(listOf(POST_GASTO), api.chamadas)
        val gasto = cenario.gastos().singleOrNull() ?: throw AssertionError("o gasto de A foi descartado")
        assertNull(gasto.backendId)
        esperarIntocado(gasto.estadoSync)
        assertValor("25", cenario.ciclo().gastoTotal)
    }

    /** Controle do caso (b): sem troca, o mesmo 404 descarta o gasto (prova que o teste acima passou pelo ramo do 404). */
    @Test fun notFoundSemTrocaDescartaComoHoje() = runTest {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        lancarGasto()
        api.falhar(POST_GASTO, FakeSyncApi.naoEncontrado())

        cenario.sync()

        assertTrue(cenario.gastos().isEmpty())
        assertValor("0", cenario.ciclo().gastoTotal)
    }

    /** `DELETE` do gasto em voo durante a troca: a exclusão não é dada como feita e volta quando A entrar. */
    @Test fun trocaDuranteODeleteNaoMarcaSucesso() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())
        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(deletadoEm = cenario.agora) }
        api.limparChamadas()
        val portao = api.segurar(DELETE_GASTO)

        val tarefa = with(cenario) { iniciarSync() }
        assertTrue("o sync não chegou ao deleteGasto", portao.chegouAntes(tarefa))
        cenario.usuario.id = "B"
        portao.liberar()
        tarefa.await()

        assertEquals(listOf(DELETE_GASTO), api.chamadas)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertEquals(0, depois.tentativas)
    }

    /**
     * Troca de conta logo depois do `DELETE` do dia e antes do encerramento da
     * cascata: o motor relê o usuário e sai sem escrever — os gastos do dia
     * não concluem. DIVERGÊNCIA PROPOSITAL do iOS, que encerraria mesmo assim.
     * No sync seguinte da conta certa a cascata conclui, sem nenhum pedido.
     */
    @Test fun trocaAntesDoEncerramentoDaCascataNaoEscreve() = runTest {
        cenario.criarViagem(qtdDias = 2, gastosPorDia = 2)
        assertEquals(0, cenario.sync(forcar = true))
        val dia = cenario.dias().last()
        cenario.apagarDiaComGastos(dia.id)
        api.limparChamadas()

        // O logado vira "B" assim que o DELETE do dia é dado como feito.
        val engine = SyncEngine(
            banco = cenario.banco,
            api = api,
            relogio = cenario.relogio,
            usuarioAtual = { if (cenario.dia(dia.id)?.syncStatus == SyncStatus.SYNCED) "B" else "A" },
            sorteio = semSorteio,
            registrar = {},
        )
        engine.sync("A", forcar = true)

        assertEquals(listOf(DELETE_DIA), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.dia(dia.id)?.syncStatus)
        val marcados = cenario.gastos().filter { it.deletadoEm != null }
        assertEquals(2, marcados.size)
        assertTrue(marcados.all { it.syncStatus == SyncStatus.PENDING })

        // A conta certa de volta: a cascata conclui sem pedido nenhum.
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED })
    }

    /** (c) Sem troca, o envio é igual ao de sempre. */
    @Test fun semTrocaOEnvioEIgualAoDeHoje() = runTest {
        cenario.criarViagemOffline()

        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        val ciclo = cenario.ciclo()
        val dia = cenario.dias().single()
        val gasto = cenario.gastos().single()
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertEquals(SyncStatus.SYNCED, dia.syncStatus)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals(api.ciclos.single().id, ciclo.backendId)
        assertEquals(api.dias.single().id, dia.backendId)
        assertEquals(api.gastos.single().id, gasto.backendId)
    }
}
