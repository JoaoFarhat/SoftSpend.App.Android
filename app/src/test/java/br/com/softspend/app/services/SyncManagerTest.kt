package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A fila de pedidos e os gatilhos do `SyncManager` (docs/sync-android.md §5 e
 * §8.9, `SyncManagerPedidoTests` do iOS) — mais o
 * `logoutNoMeioNaoRodaAVoltaGuardada` do §8.8, que testa a volta guardada e
 * por isso só entra agora, com o manager.
 *
 * - Um pedido com um `sync` no ar roda mais uma volta no fim, e o `forcar`
 *   dela junta com OU tudo que chegou durante a volta (T9).
 * - Sem conexão nada chama a API, mas a contagem local é publicada — a faixa
 *   "N alterações aguardando envio" aparece mesmo offline (0 sem usuário).
 * - A rede voltar dispara `sync(forcar = true)`; conectado → conectado não.
 * - Sem usuário logado os pedidos são zerados e o laço para: pedido de uma
 *   conta não roda com o login de outra.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncManagerTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    private fun novoManager(
        escopo: CoroutineScope,
        conectado: () -> Boolean = { true },
        engine: SyncEngine = cenario.engine,
    ): SyncManager = SyncManager(
        escopo = escopo,
        estaConectado = conectado,
        usuarioAtual = { cenario.usuario.id },
        registrar = { cenario.registros.add(it) },
    ).also { it.injetarEngine(engine) }

    /** O gasto já falhou e está em backoff: uma volta sem `forcar` o pula; só a forçada o envia. */
    private suspend fun gastoEmBackoff() {
        val gasto = cenario.gastos().single()
        cenario.alterarGasto(gasto.id) {
            it.copy(
                syncStatusRaw = SyncStatus.FAILED.valor,
                syncError = "Falha anterior",
                tentativas = 1,
                proximaTentativaEm = cenario.agora.plusSeconds(3600),
            )
        }
    }

    /** O pedido guardado no meio roda a última volta com o `forcar` pedido durante a volta (OU). */
    @Test fun pedidoDuranteOSyncRodaMaisUmaVez() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        gastoEmBackoff()
        val manager = novoManager(escopo = this)
        val portao = api.segurar(POST_CICLO)

        val primeira = async { manager.sync() }
        assertTrue("o sync não chegou ao postCiclo", portao.chegouAntes(primeira))

        // Chegou com um sync no ar: guardado para o fim — e o `forcar` junto.
        manager.sync(forcar = true)

        portao.liberar()
        primeira.await()

        assertFalse(manager.isSyncing.value)
        assertEquals(0, manager.pendentesRestantes.value)
        // 1ª volta (sem forçar): a viagem e o lote de dias; o gasto em backoff
        // ficou. 2ª volta (a guardada, forçada): o gasto.
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals("Almoço", api.gastos.single().titulo)
        val gasto = cenario.gastos().single()
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals(api.gastos.single().id, gasto.backendId)
    }

    /** Sem conexão nenhuma etapa roda e nenhuma requisição sai — mas a contagem local é publicada. */
    @Test fun offlinePublicaOsPendentesSemChamarAAPI() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        // O dia já subiu antes: só a viagem e o gasto esperam na fila.
        val dia = cenario.dias().single()
        cenario.alterarDia(dia.id) { it.copy(backendId = 1, syncStatusRaw = SyncStatus.SYNCED.valor) }
        val manager = novoManager(escopo = this, conectado = { false })
        manager._pendentesRestantes.value = 9

        manager.sync()

        assertEquals(2, manager.pendentesRestantes.value)
        assertTrue("nenhuma requisição pode sair sem conexão", api.chamadas.isEmpty())
        assertFalse(manager.isSyncing.value)
    }

    /** Sem nada na fila, a contagem publicada é 0 (e não a sobra de um sync anterior). */
    @Test fun offlineSemPendentesPublicaZero() = runTest {
        val manager = novoManager(escopo = this, conectado = { false })
        manager._pendentesRestantes.value = 9

        manager.sync()

        assertEquals(0, manager.pendentesRestantes.value)
        assertTrue(api.chamadas.isEmpty())
    }

    /** Deslogado e offline, a faixa mostra 0 — as pendências locais não são da conta de ninguém. */
    @Test fun offlineSemUsuarioPublicaZero() = runTest {
        cenario.usuario.id = null
        cenario.inserirCiclo(dono = "outro-usuario")
        val manager = novoManager(escopo = this, conectado = { false })
        manager._pendentesRestantes.value = 9

        manager.sync()

        assertEquals(0, manager.pendentesRestantes.value)
        assertTrue(api.chamadas.isEmpty())
    }

    /** Online e com tudo novo, o sync sobe tudo e a contagem vai a zero. */
    @Test fun onlineSobeTudoEZeraOsPendentes() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        val manager = novoManager(escopo = this)
        manager._pendentesRestantes.value = 7

        manager.sync()

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(0, manager.pendentesRestantes.value)
        assertFalse(manager.isSyncing.value)
    }

    /** A rede voltar dispara `sync(forcar = true)`; conectado → conectado e a queda, não. */
    @Test fun redeVoltarDisparaSyncForcadoConectadoConectadoNao() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        gastoEmBackoff()
        var conectado = false
        // O manager nasce já desconectado — o `wasConnected` do iOS parte do estado atual.
        val manager = novoManager(escopo = this, conectado = { conectado })

        conectado = true
        val job = manager.aoMudarRede(conectado)
        assertNotNull("a volta da conexão dispara o sync", job)
        checkNotNull(job).join()

        // O gatilho é forçado: até o gasto em backoff subiu.
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.gastos().single().syncStatus)
        assertEquals(0, manager.pendentesRestantes.value)

        // conectado → conectado não dispara: com um gasto novo na fila, nada sai.
        api.limparChamadas()
        cenario.editarGasto(cenario.gastos().single().id) { it.copy(titulo = "Jantar") }
        assertNull(manager.aoMudarRede(conectado))
        assertTrue(api.chamadas.isEmpty())

        // A queda também não — mas dela para a conexão o gatilho dispara de novo.
        conectado = false
        assertNull(manager.aoMudarRede(conectado))
        assertTrue(api.chamadas.isEmpty())
        conectado = true
        val jobVolta = manager.aoMudarRede(conectado)
        assertNotNull(jobVolta)
        checkNotNull(jobVolta).join()
        assertEquals(listOf(PUT_GASTO), api.chamadas)
        assertEquals("Jantar", api.gastos.single().titulo)
    }

    /**
     * Logout no meio do sync: a volta em andamento termina (o engine do teste,
     * como o actor do iOS criado sem `usuarioAtual`, não confere o usuário) e
     * a volta guardada **não** roda — o postGasto forçado nunca sai. Sem
     * ninguém logado, os pedidos guardados são zerados.
     */
    @Test fun logoutNoMeioNaoRodaAVoltaGuardada() = runTest {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        gastoEmBackoff()
        val engine = SyncEngine(
            banco = cenario.banco,
            api = api,
            relogio = cenario.relogio,
            usuarioAtual = { cenario.userId },
            sorteio = semSorteio,
            registrar = { cenario.registros.add(it) },
        )
        val manager = novoManager(escopo = this, engine = engine)
        val portao = api.segurar(POST_CICLO)

        val primeira = async { manager.sync() }
        assertTrue("o sync não chegou ao postCiclo", portao.chegouAntes(primeira))

        manager.sync(forcar = true) // guardado para o fim
        cenario.usuario.id = null   // logout no meio
        portao.liberar()
        primeira.await()

        assertFalse(manager.isSyncing.value)
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals(0, manager.pendentesRestantes.value)

        // E pedido novo com ninguém logado também não roda nada.
        manager.sync(forcar = true)
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
    }
}
