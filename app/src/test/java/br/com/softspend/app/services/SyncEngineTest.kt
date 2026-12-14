package br.com.softspend.app.services

import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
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
 * Cascata e passadas do motor de envio (docs/sync-android.md §8.3,
 * `SyncActorTests` e `semMudancaNaoHaPassadaExtra` do iOS), mais a contagem
 * de pendentes (§4.9) e o "um sync por vez".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncEngineTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Tudo criado sem internet sobe numa única chamada de `sync`, cada etapa destravada pelo `backendId` do pai. */
    @Test fun cicloDiaEGastoSobemEmCascata() = runTest {
        cenario.criarViagemOffline()

        val restantes = cenario.sync()

        assertEquals(0, restantes)
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        val cicloRemoto = api.ciclos.single()
        val diaRemoto = api.dias.single()
        val gastoRemoto = api.gastos.single()
        assertEquals(cicloRemoto.id, diaRemoto.cicloId)
        assertEquals(diaRemoto.id, gastoRemoto.diaId)

        val ciclo = cenario.ciclo()
        val dia = cenario.dias().single()
        val gasto = cenario.gastos().single()
        assertEquals(cicloRemoto.id, ciclo.backendId)
        assertEquals(diaRemoto.id, dia.backendId)
        assertEquals(gastoRemoto.id, gasto.backendId)
        assertEquals(cicloRemoto.clientId, ciclo.clientId)
        assertEquals(diaRemoto.clientId, dia.clientId)
        assertEquals(gastoRemoto.clientId, gasto.clientId)
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertEquals(SyncStatus.SYNCED, dia.syncStatus)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
    }

    /** Se a viagem não sobe, nada abaixo dela é enviado; resolvida a falha, um sync forçado sobe tudo. */
    @Test fun falhaNoCicloSeguraOsFilhos() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_CICLO)

        assertEquals(3, cenario.sync())

        assertEquals(listOf(POST_CICLO), api.chamadas)
        assertTrue(api.ciclos.isEmpty())
        val ciclo = cenario.ciclo()
        assertEquals(SyncStatus.FAILED, ciclo.syncStatus)
        assertEquals(1, ciclo.tentativas)
        // 1ª falha: 120 s depois do agora do relógio.
        assertEquals(cenario.agora.plusSeconds(120), ciclo.proximaTentativaEm)
        assertEquals("Falha simulada", ciclo.syncError)
        assertEquals(SyncStatus.PENDING, cenario.dias().single().syncStatus)
        assertEquals(SyncStatus.PENDING, cenario.gastos().single().syncStatus)

        api.pararDeFalhar(POST_CICLO)
        assertEquals(0, cenario.sync(forcar = true))

        val depois = cenario.ciclo()
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertEquals(api.gastos.single().id, cenario.gastos().single().backendId)
    }

    /** A resposta segurada pela API falsa para o sync no POST da viagem até o teste liberar; depois a cascata segue. */
    @Test fun respostaAtrasadaSeguraOSyncAteLiberar() = runTest {
        cenario.criarViagemOffline()
        val portao = api.segurar(POST_CICLO)

        val tarefa = with(cenario) { iniciarSync() }
        portao.aguardarChegada()

        assertEquals(listOf(POST_CICLO), api.chamadas)
        assertTrue(api.ciclos.isEmpty())
        assertFalse(tarefa.isCompleted)

        portao.liberar()
        assertEquals(0, tarefa.await())
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.gastos().single().syncStatus)
    }

    /** Sem mudança durante o envio, uma passada só: a edição sobe num PUT e nada mais. */
    @Test fun semMudancaNaoHaPassadaExtra() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())
        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço executivo") }

        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO, PUT_GASTO), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gasto.id)?.syncStatus)
        // Duas chamadas de sync, uma passada em cada.
        assertEquals(2, cenario.registros.count { it.startsWith("sync: passada") })
    }

    /** Dois `sync` ao mesmo tempo: o segundo espera o primeiro terminar (Mutex) e não reenvia nada. */
    @Test fun umSyncPorVez() = runTest {
        cenario.criarViagemOffline()
        val portao = api.segurar(POST_CICLO)

        val primeiro = with(cenario) { iniciarSync() }
        portao.aguardarChegada()
        val segundo = async { cenario.sync() }

        portao.liberar()
        assertEquals(0, primeiro.await())
        assertEquals(0, segundo.await())
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(1, api.ciclos.size)
    }

    // MARK: contarPendentes (§4.9)

    /** Viagem, dias e gastos não sincronizados contam; filho de pai apagado não (T8); sem rede nenhuma. */
    @Test fun contarPendentesSegueORegraDoT8() = runTest {
        val ciclo = cenario.criarViagem(qtdDias = 2, gastosPorDia = 2)
        assertEquals(1 + 2 + 4, cenario.engine.contarPendentes(cenario.userId))

        // Dia apagado: ele e os gastos dele saem da conta.
        val primeiroDia = cenario.dias().first()
        cenario.editarDia(primeiroDia.id) { it.copy(deletadoEm = cenario.agora) }
        assertEquals(1 + 1 + 2, cenario.engine.contarPendentes(cenario.userId))

        // Viagem apagada: nada dela conta.
        cenario.editarCiclo(ciclo.id) { it.copy(deletadoEm = cenario.agora) }
        assertEquals(0, cenario.engine.contarPendentes(cenario.userId))

        assertTrue(api.chamadas.isEmpty())
    }

    /** A contagem é só do usuário pedido: as alterações de outra conta do aparelho não entram. */
    @Test fun contarPendentesSoDoUsuario() = runTest {
        cenario.criarViagemOffline()
        val outro = cenario.inserirCiclo(dono = "outra-conta")
        cenario.inserirDia(outro.id, dono = "outra-conta")

        assertEquals(3, cenario.engine.contarPendentes(cenario.userId))
        assertEquals(2, cenario.engine.contarPendentes("outra-conta"))
    }

    /** O sync de uma conta nunca envia a viagem de outra conta guardada no aparelho. */
    @Test fun syncNaoEnviaDadosDeOutraConta() = runTest {
        val outro = cenario.inserirCiclo(titulo = "Da outra conta", dono = "outra-conta")
        cenario.inserirDia(outro.id, dono = "outra-conta")

        assertEquals(0, cenario.sync())

        assertTrue(api.chamadas.isEmpty())
        val intocada = cenario.banco.cicloDao().buscar(outro.id, "outra-conta")
        assertNotNull(intocada)
        assertEquals(SyncStatus.PENDING, intocada?.syncStatus)
    }

    // MARK: Encaixe do comprovante (§4.8)

    /**
     * Fase 3: com a implementação vazia, o gasto com nota guardada sobe, mas
     * fica pendente esperando a fase 5 — sem erro, sem backoff e com uma
     * tentativa só por `sync` (as passadas seguintes não repetem o envio).
     */
    @Test fun gastoComNotaFicaPendenteComUmaTentativaPorSync() = runTest {
        cenario.criarViagemOffline()
        val gasto = cenario.gastos().single()
        cenario.alterarGasto(gasto.id) { it.copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(1, 2, 3))) }

        assertEquals(1, cenario.sync(forcar = true))

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(1, api.gastos.size)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(depois.backendId)
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertNull(depois.syncError)
        assertNull(depois.proximaTentativaEm)

        // O sync seguinte não reenvia o gasto: nada mudou no aparelho, só a nota espera.
        api.limparChamadas()
        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(emptyList<Any>(), api.chamadas)
        assertEquals(0, checkNotNull(cenario.gasto(gasto.id)).tentativas)

        // Mudou no aparelho: o gasto é reenviado uma vez.
        cenario.alterarGasto(gasto.id) { it.copy(titulo = "Outro título") }
        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(listOf(PUT_GASTO), api.chamadas)
    }

    /** Envio de nota de mentira: falha as primeiras [falhas] vezes e depois conclui o gasto como sucesso. */
    private inner class NotaQueFalha(var falhas: Int) : EnvioDeComprovante {
        val instantes = mutableListOf<java.time.Instant>()

        override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento) {
            instantes += cenario.agora
            if (falhas > 0) {
                falhas--
                error("Nota não abre com a chave atual")
            }
            envio.gravarGasto(gasto.id, "teste-nota") { atual ->
                envio.concluirGasto(
                    atual.copy(comprovanteDataCriptografado = null),
                    mudou = FotoGasto(atual) != foto,
                )
            }
        }
    }

    private suspend fun gastoComNota(envio: EnvioDeComprovante): Pair<SyncEngine, GastosDia> {
        val engine = SyncEngine(cenario.banco, api, cenario.relogio, { cenario.usuario.id }, envio, sorteio = semSorteio, registrar = {})
        cenario.criarViagemOffline()
        val gasto = cenario.gastos().single()
        cenario.alterarGasto(gasto.id) { it.copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(1, 2, 3))) }
        return engine to gasto
    }

    /** Nota que nunca sobe: tentativas a cada 120, 240, 480... s e nenhum PUT extra do gasto. */
    @Test fun notaQueSempreFalhaSegueOBackoffSemReenviarOGasto() = runTest {
        val nota = NotaQueFalha(falhas = Int.MAX_VALUE)
        val (engine, gasto) = gastoComNota(nota)

        val inicio = cenario.agora
        repeat(6) {
            engine.sync(cenario.userId)
            // Dentro da espera, um sync sem forçar não chama nada.
            engine.sync(cenario.userId)
            val atual = checkNotNull(cenario.gasto(gasto.id))
            cenario.relogio.avancar(EstadoSync.backoff(atual.tentativas, semSorteio).seconds)
        }

        val esperas = nota.instantes.zipWithNext { a, b -> java.time.Duration.between(a, b).seconds }
        assertEquals(listOf(120L, 240L, 480L, 960L, 1920L), esperas)
        assertEquals(inicio, nota.instantes.first())
        assertEquals(1, api.chamadas.count { it == POST_GASTO })
        assertEquals(0, api.chamadas.count { it == PUT_GASTO })
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(6, depois.tentativas)
        assertEquals("Nota não abre com a chave atual", depois.syncError)
    }

    /** Nota que falha uma vez e depois sobe: o gasto termina `synced`, sem PUT extra. */
    @Test fun notaQueFalhaUmaVezEDepoisSobeTerminaSynced() = runTest {
        val nota = NotaQueFalha(falhas = 1)
        val (engine, gasto) = gastoComNota(nota)

        engine.sync(cenario.userId)
        assertEquals(SyncStatus.FAILED, checkNotNull(cenario.gasto(gasto.id)).syncStatus)

        cenario.relogio.avancar(120)
        assertEquals(0, engine.sync(cenario.userId))

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertNull(depois.comprovanteDataCriptografado)
        assertEquals(2, nota.instantes.size)
        assertEquals(0, api.chamadas.count { it == PUT_GASTO })
    }

    /**
     * Gasto com nota guardada que estava `failed` (o POST falhou antes): quando
     * o envio dá certo, ele termina `pending`, sem erro, com 0 tentativas e sem
     * backoff (§4.10 item 2), e não fica preso no ritmo do backoff.
     */
    @Test fun gastoFalhoComNotaTerminaPendenteSemTentativas() = runTest {
        cenario.criarViagemOffline()
        val gasto = cenario.gastos().single()
        cenario.alterarGasto(gasto.id) { it.copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(1, 2, 3))) }
        api.falhar(POST_GASTO)
        // Sem forçar: a passada seguinte respeita o backoff e o gasto fica com 1 tentativa.
        assertEquals(1, cenario.sync())
        val falho = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertEquals(1, falho.tentativas)
        assertNotNull(falho.proximaTentativaEm)

        api.pararDeFalhar(POST_GASTO)
        assertEquals(1, cenario.sync(forcar = true))

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(depois.backendId)
        esperarPendenteSemBackoff(depois.estadoSync)
        assertNotNull(depois.comprovanteDataCriptografado)
    }

    /**
     * Resposta do POST da viagem sem `id`: falha comum com backoff, como no
     * gasto. DIVERGÊNCIA PROPOSITAL do iOS, que marcaria `synced` com
     * `backendId` nulo e os dias nunca subiriam. Depois, o reenvio com o mesmo
     * `client_id` acha a viagem já criada, sem duplicar.
     */
    @Test fun postDaViagemSemIdEhFalhaComBackoff() = runTest {
        val ciclo = cenario.criarViagemOffline()
        api.responderViagemSemId = true

        assertEquals(3, cenario.sync())

        assertEquals(listOf(POST_CICLO), api.chamadas)
        val falha = checkNotNull(cenario.ciclo(ciclo.id))
        assertNull(falha.backendId)
        assertEquals(SyncStatus.FAILED, falha.syncStatus)
        assertEquals(1, falha.tentativas)
        assertEquals(cenario.agora.plusSeconds(120), falha.proximaTentativaEm)
        assertEquals("Resposta do servidor sem id da viagem", falha.syncError)
        assertEquals(SyncStatus.PENDING, cenario.dias().single().syncStatus)

        api.responderViagemSemId = false
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(1, api.ciclos.size)
        assertEquals(api.ciclos.single().id, cenario.ciclo(ciclo.id)?.backendId)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo(ciclo.id)?.syncStatus)
        assertEquals(1, api.dias.size)
    }

    /** O passo do comprovante roda depois do envio do gasto, com o `backendId`, e pode concluir o gasto. */
    @Test fun passoDoComprovanteRodaDepoisDoGasto() = runTest {
        val chamadasAntes = mutableListOf<Int>()
        val envio = object : EnvioDeComprovante {
            override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento) {
                chamadasAntes += api.chamadas.size
                assertEquals(api.gastos.single().id, backendId)
                assertTrue(envio.mesmoUsuario())
                envio.gravarGasto(gasto.id, "teste") { atual ->
                    envio.concluirGasto(atual.copy(comprovanteDataCriptografado = null), mudou = FotoGasto(atual) != foto)
                }
            }
        }
        val engine = SyncEngine(cenario.banco, api, cenario.relogio, { cenario.usuario.id }, envio, sorteio = semSorteio, registrar = {})
        cenario.criarViagemOffline()
        val gasto = cenario.gastos().single()
        cenario.alterarGasto(gasto.id) { it.copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(9))) }

        assertEquals(0, engine.sync(cenario.userId))

        assertEquals(listOf(3), chamadasAntes)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertNull(depois.comprovanteDataCriptografado)
    }

    /** Backoff: 120 s, 240 s, ... dobrando até o teto de 3600 s. */
    @Test fun backoffDobraAteOTeto() {
        val esperados = listOf(120L, 240L, 480L, 960L, 1920L, 3600L, 3600L, 3600L)
        esperados.forEachIndexed { i, segundos ->
            assertEquals(segundos, EstadoSync.backoff(i + 1, semSorteio).seconds)
        }
        assertEquals(3600L, EstadoSync.backoff(1000, semSorteio).seconds)
        val falha = EstadoSync.falha(EstadoSync.sucesso(), "x", cenario.agora, semSorteio)
        assertEquals(cenario.agora.plusSeconds(120), falha.proximaTentativaEm)
        assertEquals(1, falha.tentativas)
        assertEquals(SyncStatus.FAILED, falha.syncStatus)
    }
}
