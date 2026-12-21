package br.com.softspend.app.services

import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import br.com.softspend.app.network.SyncApi
import java.io.IOException
import java.net.SocketTimeoutException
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

    /** Timeout no POST do gasto: o `syncError` é a frase de conexão, não o texto técnico da exceção. */
    @Test fun timeoutNoGastoGravaFraseDeConexao() = runTest {
        cenario.criarViagemOffline()
        val gasto = cenario.gastos().single()
        api.falhar(POST_GASTO, SocketTimeoutException("timeout"))

        assertEquals(1, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(PoliticaDeReenvio.MENSAGEM_SEM_CONEXAO, depois.syncError)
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

    /** O 404 da API no PUT de gasto com `backendId` grava o marcador; a leitura completa decide a remoção. */
    @Test fun putGasto404GravaMarcadorDeNaoEncontrado() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())
        val gasto = cenario.gastos().single()
        api.deleteGasto(checkNotNull(gasto.backendId))
        api.limparChamadas()

        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço caro") }
        assertEquals(1, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_GASTO), api.chamadas)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(SyncEngine.ERRO_GASTO_NAO_ENCONTRADO, depois.syncError)
        assertEquals(1, depois.tentativas)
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

        override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean {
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
            return true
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
        assertEquals(PoliticaDeReenvio.MENSAGEM_GENERICA_DE_ENVIO, depois.syncError)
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
        assertEquals(PoliticaDeReenvio.MENSAGEM_GENERICA_DE_ENVIO, falha.syncError)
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
            override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean {
                chamadasAntes += api.chamadas.size
                assertEquals(api.gastos.single().id, backendId)
                assertTrue(envio.mesmoUsuario())
                envio.gravarGasto(gasto.id, "teste") { atual ->
                    envio.concluirGasto(atual.copy(comprovanteDataCriptografado = null), mudou = FotoGasto(atual) != foto)
                }
                return true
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

    /** A nota que não abre é resolvida localmente: sem requisição, ela não zera o freio de servidor fora. */
    @Test fun notaQueNaoAbreNaoZeraFreioDeServidorFora() = runTest {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        val dia = cenario.dias().single()
        val ids = (0 until 5).map { cenario.inserirGasto(dia.id, titulo = "Gasto $it").id }
        ids.forEachIndexed { i, id ->
            cenario.alterarGasto(id) { it.copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(i.toByte()))) }
        }
        val chamadas = mutableListOf<java.util.UUID>()
        val envio = object : EnvioDeComprovante {
            override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean {
                chamadas += gasto.id
                if (chamadas.size != 3) throw IOException("sem rede")
                envio.gravarGasto(gasto.id, "teste-nao-abre") { atual ->
                    envio.marcarFalha(atual, SyncEngine.ERRO_NOTA_NAO_ABRE)
                }
                return false
            }
        }
        val engine = SyncEngine(cenario.banco, api, cenario.relogio, { cenario.usuario.id }, envio, sorteio = semSorteio, registrar = {})

        engine.sync(cenario.userId)

        assertEquals("o 5º não é chamado depois que a 3ª falha fecha o freio", 4, chamadas.size)
    }

    private suspend fun prepararGastosPendentes(quantidade: Int): List<GastosDia> {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        val dia = cenario.dias().single()
        val gastos = mutableListOf<GastosDia>()
        for (i in 0 until quantidade) {
            gastos += cenario.inserirGasto(dia.id, titulo = "Gasto $i")
        }
        api.limparChamadas()
        return gastos
    }

    private suspend fun conferirFreioAposTresFalhas(erro: Exception) {
        val gastos = prepararGastosPendentes(4)
        api.falhar(POST_GASTO, erro)
        val agora = cenario.agora

        assertEquals(4, cenario.sync())

        assertEquals(listOf(POST_GASTO, POST_GASTO, POST_GASTO), api.chamadas)
        for (gasto in gastos.take(3)) {
            val atual = checkNotNull(cenario.gasto(gasto.id))
            assertEquals(SyncStatus.FAILED, atual.syncStatus)
            assertEquals(1, atual.tentativas)
            assertEquals(agora.plusSeconds(120), atual.proximaTentativaEm)
        }
        val quarto = checkNotNull(cenario.gasto(gastos[3].id))
        assertEquals(SyncStatus.PENDING, quarto.syncStatus)
        assertEquals(0, quarto.tentativas)
        assertNull(quarto.proximaTentativaEm)
        assertTrue(cenario.registros.any { it == "sync: servidor fora (3 falhas seguidas), passadas restantes canceladas" })
    }

    @Test fun tresFalhasDeRedeSeguidasInterrompemARodada() = runTest {
        conferirFreioAposTresFalhas(IOException("sem rede"))
    }

    @Test fun tresErros503SeguidosInterrompemARodada() = runTest {
        conferirFreioAposTresFalhas(APIError.ServerError("Servidor indisponível", "req-teste", 503))
    }

    @Test fun tresErros422SeguidosNaoAcionamFreio() = runTest {
        val gastos = prepararGastosPendentes(4)
        api.falhar(POST_GASTO, APIError.ServerError("valor inválido", "req-teste", 422))

        assertEquals(4, cenario.sync())

        assertEquals(listOf(POST_GASTO, POST_GASTO, POST_GASTO, POST_GASTO), api.chamadas)
        assertFalse(cenario.registros.any { it.startsWith("sync: servidor fora") })
        for (gasto in gastos) {
            val atual = checkNotNull(cenario.gasto(gasto.id))
            assertEquals(SyncStatus.FAILED, atual.syncStatus)
            assertEquals(1, atual.tentativas)
        }
    }

    private class PostGastoEmSequencia(
        private val base: SyncApi,
        private val erros: List<Exception?>,
    ) : SyncApi by base {
        val chamadasPostGasto = mutableListOf<GastoCreateRequest>()

        override suspend fun postGasto(pedido: GastoCreateRequest): GastosDiaResponse {
            val indice = chamadasPostGasto.size
            chamadasPostGasto += pedido
            erros.getOrNull(indice)?.let { throw it }
            return base.postGasto(pedido)
        }
    }

    private fun engineCom(api: SyncApi): SyncEngine = SyncEngine(
        banco = cenario.banco,
        api = api,
        relogio = cenario.relogio,
        usuarioAtual = { cenario.usuario.id },
        registrar = { cenario.registros.add(it) },
    )

    @Test fun sucessoNoMeioZeraAContaDeFalhasSeguidas() = runTest {
        val gastos = prepararGastosPendentes(5)
        val sequencia = PostGastoEmSequencia(
            api,
            listOf(IOException("queda 1"), null, IOException("queda 2"), IOException("queda 3"), null),
        )
        val engine = engineCom(sequencia)

        assertEquals(3, engine.sync(cenario.userId))

        assertEquals(5, sequencia.chamadasPostGasto.size)
        assertFalse(cenario.registros.any { it.startsWith("sync: servidor fora") })
        assertEquals(SyncStatus.FAILED, checkNotNull(cenario.gasto(gastos[0].id)).syncStatus)
        assertEquals(SyncStatus.SYNCED, checkNotNull(cenario.gasto(gastos[1].id)).syncStatus)
        assertEquals(SyncStatus.FAILED, checkNotNull(cenario.gasto(gastos[2].id)).syncStatus)
        assertEquals(SyncStatus.FAILED, checkNotNull(cenario.gasto(gastos[3].id)).syncStatus)
        assertEquals(SyncStatus.SYNCED, checkNotNull(cenario.gasto(gastos[4].id)).syncStatus)
    }

    @Test fun erro422NoMeioNaoZeraAContaDeFalhasSeguidas() = runTest {
        val gastos = prepararGastosPendentes(5)
        val sequencia = PostGastoEmSequencia(
            api,
            listOf(
                IOException("queda 1"),
                APIError.ServerError("valor inválido", "req-teste", 422),
                IOException("queda 2"),
                IOException("queda 3"),
            ),
        )
        val engine = engineCom(sequencia)

        assertEquals(5, engine.sync(cenario.userId))

        assertEquals(4, sequencia.chamadasPostGasto.size)
        assertTrue(cenario.registros.any { it == "sync: servidor fora (3 falhas seguidas), passadas restantes canceladas" })
        val quinto = checkNotNull(cenario.gasto(gastos[4].id))
        assertEquals(SyncStatus.PENDING, quinto.syncStatus)
        assertEquals(0, quinto.tentativas)
        assertNull(quinto.proximaTentativaEm)
    }

    @Test fun loteDeDiasQueFalhaInteiroContaUmaFalhaSo() = runTest {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        val ciclo = cenario.ciclo()
        val diaBase = cenario.dias().single()
        for (i in 1..3) cenario.inserirDia(ciclo.id, data = cenario.hoje(i.toLong()))
        val gastos = mutableListOf<GastosDia>()
        for (i in 0 until 3) gastos += cenario.inserirGasto(diaBase.id, titulo = "Gasto $i")
        api.limparChamadas()
        api.falhar(POST_DIAS_LOTE, IOException("sem rede"))
        api.falhar(POST_GASTO, IOException("sem rede"))

        cenario.sync()

        assertEquals(listOf(POST_DIAS_LOTE, POST_GASTO, POST_GASTO), api.chamadas)
        val terceiro = checkNotNull(cenario.gasto(gastos[2].id))
        assertEquals(SyncStatus.PENDING, terceiro.syncStatus)
        assertEquals(0, terceiro.tentativas)
        assertNull(terceiro.proximaTentativaEm)
    }

    /**
     * Dois gastos apagados no aparelho, já no servidor: A sem `backendId`
     * depois de uma tentativa (POST de recuperação e, se achar, `DELETE`) e B
     * só `DELETE`. Para o `sync` forçado rodar uma 2ª passada (que tenta A e B
     * de novo) sem nenhum sucesso no meio (o sucesso zeraria a conta): um dia
     * novo cuja viagem sumiu no servidor (404: sai do aparelho e os pendentes
     * caem) e uma viagem nova sem assinatura (403: fica pendente, sem chamada
     * na 2ª passada). Nenhum dos dois conta nem zera o freio.
     */
    private suspend fun prepararGastosApagados(): Pair<GastosDia, GastosDia> {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        val ciclo = cenario.ciclo()
        val dia = cenario.dias().single()
        val a = cenario.inserirGasto(dia.id, titulo = "Gasto A")
        val b = cenario.inserirGasto(dia.id, titulo = "Gasto B")
        cenario.alterarGasto(a.id) {
            it.copy(deletadoEm = cenario.agora, tentativas = 1, syncStatusRaw = SyncStatus.FAILED.valor, syncError = "Falha simulada")
        }
        cenario.alterarGasto(b.id) { it.copy(deletadoEm = cenario.agora, backendId = 9_999) }
        cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        cenario.inserirCiclo(titulo = "Outra viagem")
        api.falhar(POST_DIAS_LOTE, FakeSyncApi.naoEncontrado())
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        api.limparChamadas()
        return a to b
    }

    /**
     * O POST de recuperação do mesmo gasto, falhando de rede na passada e de
     * novo na passada forçada seguinte, conta 1: com 2 itens a rodada não
     * para (antes, a 3ª chamada com falha parava a rodada antes do B).
     */
    @Test fun recuperacaoDoMesmoGastoFalhandoDeNovoNaoSomaNoFreio() = runTest {
        val (a, b) = prepararGastosApagados()
        api.falhar(POST_GASTO, IOException("sem rede"))
        api.falhar(DELETE_GASTO, IOException("sem rede"))

        assertEquals(1, cenario.sync(forcar = true))

        assertEquals(
            listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO, DELETE_GASTO, POST_GASTO, DELETE_GASTO),
            api.chamadas,
        )
        assertFalse(cenario.registros.any { it.startsWith("sync: servidor fora") })
        assertEquals(3, checkNotNull(cenario.gasto(a.id)).tentativas)
        assertEquals(2, checkNotNull(cenario.gasto(b.id)).tentativas)
    }

    /**
     * POST de recuperação e `DELETE` do mesmo gasto são o mesmo alvo: o
     * `DELETE` dele falhando de rede de novo na passada forçada não soma, e a
     * rodada não para com 2 itens (antes, a 3ª falha parava antes do B).
     */
    @Test fun recuperacaoEDeleteDoMesmoGastoContamUmaFalhaSo() = runTest {
        val (a, b) = prepararGastosApagados()
        api.falhar(DELETE_GASTO, IOException("sem rede"))

        assertEquals(1, cenario.sync(forcar = true))

        assertEquals(
            listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO, DELETE_GASTO, DELETE_GASTO, DELETE_GASTO, DELETE_GASTO),
            api.chamadas,
        )
        assertFalse(cenario.registros.any { it.startsWith("sync: servidor fora") })
        val apagadoA = checkNotNull(cenario.gasto(a.id))
        assertNotNull(apagadoA.backendId)
        assertEquals(SyncStatus.FAILED, apagadoA.syncStatus)
        assertEquals(3, apagadoA.tentativas)
        assertEquals(2, checkNotNull(cenario.gasto(b.id)).tentativas)
    }

    /** Três `DELETE` de gastos diferentes falhando de rede continuam parando a rodada; o 4º não é chamado. */
    @Test fun tresDeletesDeItensDiferentesInterrompemARodada() = runTest {
        cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, cenario.sync())
        val dia = cenario.dias().single()
        val gastos = (1..4).map { cenario.inserirGasto(dia.id, titulo = "Gasto $it") }
        gastos.forEachIndexed { i, gasto ->
            cenario.alterarGasto(gasto.id) { it.copy(deletadoEm = cenario.agora, backendId = 9_000L + i) }
        }
        api.limparChamadas()
        api.falhar(DELETE_GASTO, IOException("sem rede"))

        cenario.sync(forcar = true)

        assertEquals(listOf(DELETE_GASTO, DELETE_GASTO, DELETE_GASTO), api.chamadas)
        assertTrue(cenario.registros.any { it == "sync: servidor fora (3 falhas seguidas), passadas restantes canceladas" })
        val quarto = checkNotNull(cenario.gasto(gastos[3].id))
        assertEquals(SyncStatus.PENDING, quarto.syncStatus)
        assertEquals(0, quarto.tentativas)
        assertNull(quarto.proximaTentativaEm)
    }

    @Test fun editarGastoJaEmBackoffMantemOMesmoRelogio() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO)
        assertEquals(1, cenario.sync())
        val gasto = cenario.gastos().single()
        val horarioDaProxima = checkNotNull(checkNotNull(cenario.gasto(gasto.id)).proximaTentativaEm)

        api.pararDeFalhar(POST_GASTO)
        api.limparChamadas()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço executivo") }

        val editado = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.PENDING, editado.syncStatus)
        assertNull(editado.syncError)
        assertEquals(1, editado.tentativas)
        assertEquals(horarioDaProxima, editado.proximaTentativaEm)

        cenario.relogio.avancar(119)
        assertEquals(1, cenario.sync())
        assertTrue(api.chamadas.isEmpty())

        cenario.relogio.avancar(1)
        assertEquals(0, cenario.sync())
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertNull(depois.proximaTentativaEm)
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
