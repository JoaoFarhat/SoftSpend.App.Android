package br.com.softspend.app.services

import android.database.sqlite.SQLiteException
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import java.math.BigDecimal
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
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

    // region Pedido que chega no fim de um envio

    /**
     * Engine falso: anota cada volta (o `forcar` e quantos pedidos já tinham
     * sido feitos quando ela começou) e mede quantas voltas rodam juntas.
     */
    private class MotorFalso(private val pedidosFeitos: AtomicInteger = AtomicInteger()) : MotorDeSync {
        data class Volta(val forcar: Boolean, val pedidosAntes: Int)

        val voltas: MutableList<Volta> = Collections.synchronizedList(mutableListOf())
        private val rodandoAgora = AtomicInteger()
        val maximoJuntas = AtomicInteger()

        override suspend fun sync(userId: String, forcar: Boolean): Int {
            val juntas = rodandoAgora.incrementAndGet()
            maximoJuntas.accumulateAndGet(juntas) { a, b -> maxOf(a, b) }
            try {
                voltas.add(Volta(forcar, pedidosFeitos.get()))
                yield()
                return 0
            } finally {
                rodandoAgora.decrementAndGet()
            }
        }

        override suspend fun contarPendentes(userId: String): Int = 0
    }

    private fun managerComMotor(
        escopo: CoroutineScope,
        motor: MotorDeSync,
        conectado: () -> Boolean = { true },
    ): SyncManager = SyncManager(
        escopo = escopo,
        estaConectado = conectado,
        usuarioAtual = { cenario.usuario.id },
        registrar = { cenario.registros.add(it) },
    ).also { it.injetarMotor(motor) }

    /**
     * Um `pedirSync(forcar = true)` que entra depois da última conferência da
     * fila e antes da liberação não se perde: vira uma segunda volta, forçada.
     */
    @Test fun pedidoEntreAUltimaConferenciaEALiberacaoRodaOutraVolta() = runTest {
        val motor = MotorFalso()
        val manager = managerComMotor(this, motor)
        val noFim = CompletableDeferred<Unit>()
        val segue = CompletableDeferred<Unit>()
        manager.antesDeLiberar = {
            if (noFim.complete(Unit)) segue.await() // pausa só na primeira rodada
        }

        val primeiro = manager.pedirSync()
        noFim.await()
        // A primeira rodada já conferiu a fila e ainda não liberou: o pedido é guardado.
        manager.pedirSync(forcar = true).join()
        assertTrue(manager.isSyncing.value)
        assertEquals(listOf(false), motor.voltas.map { it.forcar })

        segue.complete(Unit)
        primeiro.join()

        assertEquals(listOf(false, true), motor.voltas.map { it.forcar })
        assertFalse(manager.isSyncing.value)
    }

    /** Sem pedido no meio, uma volta só — e nenhuma rodada extra. */
    @Test fun semPedidoNoMeioRodaUmaVoltaSo() = runTest {
        val motor = MotorFalso()
        val manager = managerComMotor(this, motor)
        var pausas = 0
        manager.antesDeLiberar = { pausas++ }

        manager.pedirSync(forcar = true).join()

        assertEquals(listOf(true), motor.voltas.map { it.forcar })
        assertEquals(1, pausas)
        assertFalse(manager.isSyncing.value)
    }

    /**
     * 50 pedidos em paralelo, em threads de verdade: nunca duas voltas ao
     * mesmo tempo, e sempre há uma volta que começou depois do último pedido.
     * Repete várias vezes porque a janela da corrida é curta.
     */
    @Test fun cinquentaPedidosEmParaleloNuncaRodamJuntosEOUltimoEAtendido() = runBlocking {
        val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            repeat(30) { rodada ->
                val pedidosFeitos = AtomicInteger()
                val motor = MotorFalso(pedidosFeitos)
                val manager = managerComMotor(escopo, motor)
                // Alarga a janela entre a última conferência e a liberação.
                manager.antesDeLiberar = { yield() }

                val disparos = (1..50).map { i ->
                    escopo.async {
                        pedidosFeitos.incrementAndGet()
                        manager.pedirSync(forcar = i % 7 == 0)
                    }
                }
                withTimeout(10_000) { disparos.awaitAll().joinAll() }

                assertFalse(manager.isSyncing.value)
                assertEquals("rodada $rodada: duas voltas ao mesmo tempo", 1, motor.maximoJuntas.get())
                assertEquals(
                    "rodada $rodada: nenhuma volta começou depois do último pedido",
                    50,
                    motor.voltas.maxOf { it.pedidosAntes },
                )
            }
        } finally {
            escopo.cancel()
        }
    }

    // endregion

    private class MotorComFalha(
        private val falhaSync: () -> Exception? = { null },
        private val falhaContagem: () -> Exception? = { null },
    ) : MotorDeSync {
        val sincronizacoes = AtomicInteger()
        val contagens = AtomicInteger()
        val forcados: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

        override suspend fun sync(userId: String, forcar: Boolean): Int {
            sincronizacoes.incrementAndGet()
            forcados.add(forcar)
            falhaSync()?.let { throw it }
            return 0
        }

        override suspend fun contarPendentes(userId: String): Int {
            contagens.incrementAndGet()
            falhaContagem()?.let { throw it }
            return 0
        }
    }

    @Test fun sqliteNoEnvioNaoPropagaENovoPedidoRoda() = runTest {
        var falha: Exception? = SQLiteException("disco cheio")
        val motor = MotorComFalha(falhaSync = { falha })
        val manager = managerComMotor(this, motor)
        manager._pendentesRestantes.value = 7

        manager.pedirSync().join()

        assertEquals(1, motor.sincronizacoes.get())
        assertFalse(manager.isSyncing.value)
        assertEquals(7, manager.pendentesRestantes.value)
        assertTrue(cenario.registros.any { it.contains("SQLiteException") })
        assertFalse(cenario.registros.any { it.contains("disco cheio") })

        falha = null
        manager.pedirSync(forcar = true).join()

        assertEquals(2, motor.sincronizacoes.get())
        assertEquals(listOf(false, true), motor.forcados)
        assertEquals(0, manager.pendentesRestantes.value)
        assertFalse(manager.isSyncing.value)
    }

    @Test fun sqliteNaContagemOfflineNaoPropagaEMantemAFaixa() = runTest {
        var falha: Exception? = SQLiteException("erro de E/S")
        val motor = MotorComFalha(falhaContagem = { falha })
        val manager = managerComMotor(this, motor, conectado = { false })
        manager._pendentesRestantes.value = 7

        manager.pedirSync().join()

        assertEquals(7, manager.pendentesRestantes.value)
        assertEquals(1, motor.contagens.get())
        assertTrue(cenario.registros.any { it.contains("SQLiteException") })
        assertFalse(cenario.registros.any { it.contains("erro de E/S") })

        falha = null
        manager.pedirSync().join()

        assertEquals(0, manager.pendentesRestantes.value)
        assertEquals(2, motor.contagens.get())
    }

    @Test fun cancellationExceptionDoEnvioContinuaCancelando() = runTest {
        val motor = MotorComFalha(falhaSync = { CancellationException("cancelou") })
        val manager = managerComMotor(this, motor)

        val job = manager.pedirSync()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(manager.isSyncing.value)
    }

    @Test fun pedidoDuranteAFalhaELimpoSemRodarOutraVez() = runTest {
        var manager: SyncManager? = null
        val sincronizacoes = AtomicInteger()
        val motor = object : MotorDeSync {
            override suspend fun sync(userId: String, forcar: Boolean): Int {
                if (sincronizacoes.incrementAndGet() == 1) manager?.pedirSync(forcar = true)?.join()
                throw SQLiteException("disco cheio")
            }

            override suspend fun contarPendentes(userId: String): Int = 0
        }
        val managerCriado = managerComMotor(this, motor)
        manager = managerCriado

        managerCriado.pedirSync().join()

        assertEquals(1, sincronizacoes.get())
        assertFalse(managerCriado.isSyncing.value)
    }
}
