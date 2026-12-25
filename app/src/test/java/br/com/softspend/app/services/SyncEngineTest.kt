package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.MarcaQuemPagou
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.UPLOAD_COMPROVANTE
import br.com.softspend.app.network.SyncApi
import br.com.softspend.app.network.jsonDaAPI
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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

    // region Quem pagou (`pago_por`, docs/quem-pagou.md do servidor)

    private val listas by lazy { ListasDoServidorFalso(api) }
    private val repo by lazy {
        RepositorioViagens(
            banco = cenario.banco,
            api = listas,
            usuarioAtual = { cenario.usuario.id },
            estaConectado = { true },
            semEspaco = { false },
            relogio = cenario.relogio,
        )
    }

    private class GastoMarcado(val cicloId: java.util.UUID, val diaId: java.util.UUID, val gastoId: java.util.UUID)

    /** Viagem e dia sem internet e um gasto de R$ 25 criado pelo repositório com a [marca]. */
    private suspend fun criarGastoComMarca(marca: MarcaQuemPagou): GastoMarcado {
        val ciclo = cenario.criarViagemOffline(comGasto = false)
        val dia = cenario.dias().single()
        repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, quemPagou = marca)
        return GastoMarcado(ciclo.id, dia.id, cenario.gastos().single().id)
    }

    /** Editar o título pela tela, com a [marca] (padrão: não mexeu). */
    private suspend fun editarTitulo(g: GastoMarcado, titulo: String, marca: MarcaQuemPagou = MarcaQuemPagou.NaoMexeu) =
        repo.editarGasto(g.gastoId, g.diaId, titulo, BigDecimal("25"), Categoria.ALIMENTACAO, quemPagou = marca)

    private suspend fun lerDoServidor(g: GastoMarcado) {
        repo.atualizar(forcar = true)
        repo.abrirViagem(g.cicloId)
    }

    private fun corpoDoPost(): JsonObject {
        val pedido = (api.pedidosGasto.last() as FakeSyncApi.PedidoDeGasto.Criar).pedido
        return jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(GastoCreateRequest.serializadorDaAPI, pedido)).jsonObject
    }

    @Test fun gastoNovoComMarcaSobeComPagoPor() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        val criado = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(QuemPagou.PROPRIO, criado.quemPagou)
        assertTrue(criado.pagoPorMexido)

        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(JsonPrimitive("PROPRIO"), corpoDoPost()["pago_por"])
        assertEquals("PROPRIO", api.gastos.single().pagoPor)
        val depois = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(QuemPagou.PROPRIO, depois.quemPagou)
        assertFalse("a marca enviada não volta a subir", depois.pagoPorMexido)
    }

    /** A tela lê a marca pelo `Gasto` do domínio (o `paraGasto`). */
    @Test fun gastoDoDominioTrazAMarca() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.EMPRESA))
        assertEquals(QuemPagou.EMPRESA, repo.observarGasto(g.gastoId).first()?.gasto?.quemPagou)
        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(null))
        assertNull(repo.observarGasto(g.gastoId).first()?.gasto?.quemPagou)
    }

    @Test fun gastoNovoSemMarcaSobeSemAChave() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.NaoMexeu)
        assertNull(checkNotNull(cenario.gasto(g.gastoId)).pagoPor)
        assertFalse(checkNotNull(cenario.gasto(g.gastoId)).pagoPorMexido)

        assertEquals(0, cenario.sync(forcar = true))

        assertFalse("o POST sem marca não leva pago_por", "pago_por" in corpoDoPost())
        assertNull(api.gastos.single().pagoPor)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(g.gastoId)?.syncStatus)
    }

    /** Sem mexer na marca, o PUT vai sem a chave e o servidor mantém a marca posta em outro aparelho. */
    @Test fun putSemMexerVaiSemAChave() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        assertEquals(0, cenario.sync(forcar = true))
        api.marcarNoServidor(api.gastos.single().id, "EMPRESA")

        editarTitulo(g, "Almoço com cliente")
        assertFalse(checkNotNull(cenario.gasto(g.gastoId)).pagoPorMexido)
        assertEquals(0, cenario.sync(forcar = true))

        val corpo = api.corposPutGasto.single()
        assertFalse("o PUT sem mexer não leva pago_por: $corpo", "pago_por" in corpo)
        assertEquals("Almoço com cliente", api.gastos.single().titulo)
        assertEquals("EMPRESA", api.gastos.single().pagoPor)
        val depois = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        // A resposta do PUT traz a marca que o servidor manteve: o aparelho já fica com ela.
        assertEquals(QuemPagou.EMPRESA, depois.quemPagou)
        assertFalse(depois.pagoPorMexido)
    }

    @Test fun putComMarcaNovaVaiComOValor() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.NaoMexeu)
        assertEquals(0, cenario.sync(forcar = true))

        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(QuemPagou.EMPRESA))
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(JsonPrimitive("EMPRESA"), api.corposPutGasto.single()["pago_por"])
        assertEquals("EMPRESA", api.gastos.single().pagoPor)
        val depois = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(QuemPagou.EMPRESA, depois.quemPagou)
        assertFalse(depois.pagoPorMexido)

        // O PUT seguinte, sem mexer, já vai sem a chave.
        editarTitulo(g, "Almoço e café")
        assertEquals(0, cenario.sync(forcar = true))
        assertFalse("pago_por" in api.corposPutGasto.last())
        assertEquals("EMPRESA", api.gastos.single().pagoPor)
    }

    @Test fun putComMarcaLimpaVaiNuloExplicito() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.ADIANTAMENTO))
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals("ADIANTAMENTO", api.gastos.single().pagoPor)

        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(null))
        val limpo = checkNotNull(cenario.gasto(g.gastoId))
        assertNull(limpo.pagoPor)
        assertTrue(limpo.pagoPorMexido)
        assertEquals(0, cenario.sync(forcar = true))

        val corpo = api.corposPutGasto.single()
        assertTrue("o PUT de marca limpa leva a chave: $corpo", "pago_por" in corpo)
        assertEquals(JsonNull, corpo["pago_por"])
        assertNull(api.gastos.single().pagoPor)
        assertFalse(checkNotNull(cenario.gasto(g.gastoId)).pagoPorMexido)
    }

    /** O serializador do PUT decide a chave só pelo "mexeu": nunca omite nem escreve `null` por conta própria. */
    @Test fun corpoDoPutSegueOMexeu() {
        fun corpo(pagoPor: String?, incluir: Boolean): JsonObject {
            val pedido = GastoUpdateRequest(
                "Almoço", BigDecimal("25"), "ALIMENTACAO", 3, pagoPor = pagoPor, incluirPagoPor = incluir,
            )
            return jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(GastoUpdateRequest.serializadorDaAPI, pedido)).jsonObject
        }
        assertFalse("pago_por" in corpo(null, incluir = false))
        assertFalse("pago_por" in corpo("PROPRIO", incluir = false))
        assertEquals(JsonNull, corpo(null, incluir = true)["pago_por"])
        assertEquals(JsonPrimitive("PROPRIO"), corpo("PROPRIO", incluir = true)["pago_por"])
        // As três chaves de moeda continuam indo, com `null`.
        for (chave in listOf("moeda_original", "valor_original", "cotacao")) {
            assertEquals(JsonNull, corpo(null, incluir = false)[chave])
        }
        assertFalse("incluirPagoPor" in corpo(null, incluir = true))
    }

    @Test fun marcarDuranteOEnvioDeixaPendente() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.NaoMexeu)
        assertEquals(0, cenario.sync(forcar = true))

        editarTitulo(g, "Almoço executivo")
        val put1 = api.segurar(PUT_GASTO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        put1.aguardarChegada()

        editarTitulo(g, "Almoço executivo", MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        val put2 = api.segurar(PUT_GASTO)
        put1.liberar()
        assertTrue("a marca posta durante o PUT não foi enviada", put2.chegouAntes(tarefa))

        val meio = checkNotNull(cenario.gasto(g.gastoId))
        esperarPendenteSemBackoff(meio.estadoSync)
        assertTrue("a marca ainda precisa subir", meio.pagoPorMexido)
        assertEquals(QuemPagou.PROPRIO, meio.quemPagou)
        assertNull(api.gastos.single().pagoPor)

        put2.liberar()
        assertEquals(0, tarefa.await())
        assertEquals("PROPRIO", api.gastos.single().pagoPor)
        val depois = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertFalse(depois.pagoPorMexido)
    }

    /**
     * Quem pagou e viagem compartilhada juntas: o `lancado_por` da resposta é
     * gravado com a marca enviada, sem marca e com a marca posta durante o envio.
     */
    @Test fun quemLancouEGravadoComESemMarcaDeQuemPagou() = runTest {
        api.contaQueLanca = "u-ana"
        val g = criarGastoComMarca(MarcaQuemPagou.NaoMexeu)

        // Marcou durante o POST: fica pendente, já com quem lançou.
        val post = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        post.aguardarChegada()
        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        val put = api.segurar(PUT_GASTO)
        post.liberar()
        assertTrue("a marca posta durante o POST não foi enviada", put.chegouAntes(tarefa))
        val meio = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals("u-ana", meio.lancadoPor)
        assertTrue(meio.pagoPorMexido)

        // PUT com a marca e, depois, PUT sem ela.
        put.liberar()
        assertEquals(0, tarefa.await())
        val comMarca = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals("u-ana", comMarca.lancadoPor)
        assertEquals(QuemPagou.PROPRIO, comMarca.quemPagou)
        assertFalse(comMarca.pagoPorMexido)

        // Um gasto que o aparelho ainda não sabe de quem é aprende no PUT sem marca.
        cenario.banco.gastoDao().atualizar(comMarca.copy(lancadoPor = null), cenario.userId)
        editarTitulo(g, "Almoço e café")
        assertEquals(0, cenario.sync(forcar = true))
        val semMarca = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals("u-ana", semMarca.lancadoPor)
        assertEquals(QuemPagou.PROPRIO, semMarca.quemPagou)
        assertEquals(SyncStatus.SYNCED, semMarca.syncStatus)
    }

    /**
     * A resposta do 1º POST se perdeu e a pessoa trocou a marca antes do
     * reenvio: o POST repetido devolve o gasto com a marca antiga (o servidor
     * não troca), e a nova sobe por PUT na mesma rodada.
     */
    @Test fun postRepetidoComMarcaTrocadaSobeAMarcaPorPut() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        api.perderResposta(POST_GASTO)
        // Sem `forcar`: com ele a 2ª passada reenviaria o POST na hora (ignora o backoff) e
        // a resposta perdida nem chegaria a existir para o resto do teste.
        assertEquals(1, cenario.sync())
        assertEquals("PROPRIO", api.gastos.single().pagoPor)

        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(QuemPagou.EMPRESA))
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(POST_GASTO, PUT_GASTO), api.chamadas)
        assertEquals(JsonPrimitive("EMPRESA"), api.corposPutGasto.single()["pago_por"])
        assertEquals("EMPRESA", api.gastos.single().pagoPor)
        val depois = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertFalse(depois.pagoPorMexido)
    }

    @Test fun leituraDoServidorNaoTrocaAMarcaComAlteracaoLocal() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        assertEquals(0, cenario.sync(forcar = true))
        api.marcarNoServidor(api.gastos.single().id, "EMPRESA")

        editarTitulo(g, "Almoço", MarcaQuemPagou.Marcar(QuemPagou.ADIANTAMENTO))
        lerDoServidor(g)

        val gasto = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(QuemPagou.ADIANTAMENTO, gasto.quemPagou)
        assertTrue(gasto.pagoPorMexido)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
    }

    /** Sem alteração local, a marca posta em outro aparelho entra. */
    @Test fun leituraDoServidorTrocaAMarcaSemAlteracaoLocal() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        assertEquals(0, cenario.sync(forcar = true))
        api.marcarNoServidor(api.gastos.single().id, "EMPRESA")

        lerDoServidor(g)

        val gasto = checkNotNull(cenario.gasto(g.gastoId))
        assertEquals(QuemPagou.EMPRESA, gasto.quemPagou)
        assertFalse(gasto.pagoPorMexido)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
    }

    /** Marca que o app não conhece: lida como "não informado", e a edição não a regrava (o PUT vai sem a chave). */
    @Test fun marcaDesconhecidaViraNaoInformadoENaoERegravada() = runTest {
        val g = criarGastoComMarca(MarcaQuemPagou.NaoMexeu)
        assertEquals(0, cenario.sync(forcar = true))
        api.marcarNoServidor(api.gastos.single().id, "CARTAO_PESSOAL")

        lerDoServidor(g)
        val lido = checkNotNull(cenario.gasto(g.gastoId))
        assertNull(lido.quemPagou)
        assertFalse(lido.pagoPorMexido)
        assertEquals(SyncStatus.SYNCED, lido.syncStatus)
        assertEquals(BigDecimal.ZERO, ReembolsoDaViagem.aReembolsar(listOf(lido)))

        editarTitulo(g, "Almoço executivo")
        assertEquals(0, cenario.sync(forcar = true))
        assertFalse("pago_por" in api.corposPutGasto.single())
        assertEquals("CARTAO_PESSOAL", api.gastos.single().pagoPor)
    }

    @Test fun respostaSemOCampoNaoQuebra() = runTest {
        val semCampo = jsonDaAPI.decodeFromString(
            GastosDiaResponse.serializer(),
            """{"id": 1, "client_id": "c1", "dia_id": 3, "valor": 25.5, "titulo": "Almoço", "categoria": "ALIMENTACAO"}""",
        )
        assertNull(semCampo.pagoPor)
        val tipoErrado = jsonDaAPI.decodeFromString(
            GastosDiaResponse.serializer(),
            """{"id": 1, "valor": 25.5, "titulo": "Almoço", "categoria": "ALIMENTACAO", "pago_por": 7}""",
        )
        assertNull(tipoErrado.pagoPor)

        // Servidor sem o campo: a lista lê e o gasto sem alteração local fica "não informado".
        val g = criarGastoComMarca(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO))
        assertEquals(0, cenario.sync(forcar = true))
        listas.ajustarGasto = { it.copy(pagoPor = null) }
        lerDoServidor(g)
        val gasto = checkNotNull(cenario.gasto(g.gastoId))
        assertNull(gasto.quemPagou)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals(1, cenario.gastos().size)
    }

    // endregion

    // region P4: gasto recusado pelo conteúdo para (docs/tratamento-erros-rede.md §6 e §7, casos 15 a 22)

    private var enviosForcados = 0
    private val repoP4 by lazy {
        RepositorioViagens(
            banco = cenario.banco,
            api = listas,
            usuarioAtual = { cenario.usuario.id },
            estaConectado = { true },
            semEspaco = { false },
            relogio = cenario.relogio,
            pedirEnvioForcado = { enviosForcados++ },
        )
    }

    private fun recusa(codigo: Int) = APIError.ServerError("Dados inválidos", "req-teste", codigo)

    /** Viagem e dia já no servidor e um gasto novo (R$ 25, sem `backendId`): só ele fica pendente. */
    private suspend fun CenarioDeSync.gastoNovoComViagemNoServidor(): GastosDia {
        criarViagemOffline(comGasto = false, gastoTotal = BigDecimal("25"))
        check(sync(forcar = true) == 0)
        val gasto = inserirGasto(dias().single().id)
        api.limparChamadas()
        return gasto
    }

    /** Viagem, dia e gasto no servidor, depois o gasto editado no aparelho: o PUT fica pendente. */
    private suspend fun CenarioDeSync.gastoEditadoNoServidor(): GastosDia {
        criarViagemOffline(gastoTotal = BigDecimal("25"))
        check(sync(forcar = true) == 0)
        val gasto = gastos().single()
        editarGasto(gasto.id) { it.copy(titulo = "Almoço caro") }
        api.limparChamadas()
        return checkNotNull(gasto(gasto.id))
    }

    /** As três tentativas com o erro de conteúdo; confere o backoff das duas primeiras e a parada da 3ª. */
    private suspend fun CenarioDeSync.tresRecusas(gastoId: java.util.UUID) {
        val inicio = agora
        assertEquals(1, sync(forcar = true))
        checkNotNull(gasto(gastoId)).let {
            assertEquals(SyncStatus.FAILED, it.syncStatus)
            assertEquals(1, it.tentativas)
            assertEquals(inicio.plusSeconds(120), it.proximaTentativaEm)
            assertEquals("Dados inválidos", it.syncError)
        }
        relogio.avancar(121)
        assertEquals(1, sync())
        checkNotNull(gasto(gastoId)).let {
            assertEquals(SyncStatus.FAILED, it.syncStatus)
            assertEquals(2, it.tentativas)
            assertEquals(agora.plusSeconds(240), it.proximaTentativaEm)
            assertFalse(it.parou)
        }
        relogio.avancar(241)
        assertEquals(1, sync())
        checkNotNull(gasto(gastoId)).let {
            assertEquals(SyncStatus.FAILED, it.syncStatus)
            assertEquals(SyncEngine.ERRO_PAROU_DE_ENVIAR, it.syncError)
            assertEquals(3, it.tentativas)
            assertNull(it.proximaTentativaEm)
            assertTrue(it.parou)
        }
    }

    /** Caso 15: 400, 409, 413 e 422 no POST e no PUT do gasto: falhas 1 e 2 com backoff, a 3ª para. */
    @Test fun erroDeConteudoNoPostENoPutParaNaTerceira() = runTest {
        for (codigo in listOf(400, 409, 413, 422)) {
            CenarioDeSync().use { c ->
                val novo = c.gastoNovoComViagemNoServidor()
                c.api.falhar(POST_GASTO, recusa(codigo))
                c.tresRecusas(novo.id)
                assertEquals("POST $codigo", listOf(POST_GASTO, POST_GASTO, POST_GASTO), c.api.chamadas)
            }
            CenarioDeSync().use { c ->
                val editado = c.gastoEditadoNoServidor()
                c.api.falhar(PUT_GASTO, recusa(codigo))
                c.tresRecusas(editado.id)
                assertEquals("PUT $codigo", listOf(PUT_GASTO, PUT_GASTO, PUT_GASTO), c.api.chamadas)
            }
        }
    }

    /** Caso 15, comprovante: 413 no envio da nota para o gasto na 3ª vez; depois nem o `forcar` manda a nota de novo. */
    @Test fun notaGrandeDemaisParaOGasto() = runTest {
        CenarioDeNota().use { c ->
            val gasto = c.subirGastoSemNota()
            c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto(), "image/jpeg")
            c.api.falhar(UPLOAD_COMPROVANTE, recusa(413))

            repeat(2) {
                assertEquals(1, c.sync(forcar = true))
                val falhou = c.gasto()
                assertFalse(falhou.parou)
                assertEquals(it + 1, falhou.tentativas)
                assertNotNull(falhou.proximaTentativaEm)
            }
            assertEquals(1, c.sync(forcar = true))
            val parado = c.gasto()
            assertTrue(parado.parou)
            assertEquals(3, parado.tentativas)
            assertNull(parado.proximaTentativaEm)
            assertEquals(3, c.api.chamadas.count { it == UPLOAD_COMPROVANTE })
            // A nota segue guardada no aparelho para o "Tentar de novo".
            assertNotNull(parado.comprovanteDataCriptografado)

            c.api.limparChamadas()
            c.sync(forcar = true)
            assertTrue(c.api.chamadas.isEmpty())
        }
    }

    /** Trocar a nota do gasto parado recomeça a contagem: um novo 413 é a 1ª falha, com espera. */
    @Test fun trocarNotaDeGastoParadoFaz413VoltarComoPrimeiraFalha() = runTest {
        CenarioDeNota().use { c ->
            val gasto = c.subirGastoSemNota()
            c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto("GRANDE"), "image/jpeg")
            c.api.falhar(UPLOAD_COMPROVANTE, recusa(413))
            repeat(3) { assertEquals(1, c.sync(forcar = true)) }
            assertTrue(c.gasto().parou)

            c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto("MENOR"), "image/jpeg")
            c.gasto().let {
                assertEquals(SyncStatus.PENDING, it.syncStatus)
                assertNull(it.syncError)
                assertEquals(0, it.tentativas)
                assertNull(it.proximaTentativaEm)
            }
            c.api.limparChamadas()
            assertEquals(1, c.sync(forcar = true))

            val depois = c.gasto()
            assertFalse(depois.parou)
            assertEquals(SyncStatus.FAILED, depois.syncStatus)
            assertEquals("Dados inválidos", depois.syncError)
            assertEquals(1, depois.tentativas)
            assertEquals(c.s.agora.plusSeconds(120), depois.proximaTentativaEm)
            assertEquals(listOf(PUT_GASTO, UPLOAD_COMPROVANTE), c.api.chamadas)
        }
    }

    /** Caso 16: rede, 5xx, 403, 404 sem `request_id` e `daily_ai_limit` repetidos 10 vezes nunca param o gasto. */
    @Test fun errosQueNaoSaoDeConteudoNuncaParam() = runTest {
        val erros = listOf<Exception>(
            FakeSyncApi.erroSimulado(),
            APIError.ServerError("Indisponível", "req-teste", 503),
            IOException("sem rede"),
            APIError.ServerError("forbidden", "req-teste", 403),
            FakeSyncApi.rotaInexistente(),
            APIError.ServerError(APIError.CODIGO_LIMITE_DIARIO_IA, "req-teste", 429),
        )
        for (erro in erros) {
            CenarioDeSync().use { c ->
                val gasto = c.gastoNovoComViagemNoServidor()
                c.api.falhar(POST_GASTO, erro)
                repeat(10) { assertEquals(1, c.sync(forcar = true)) }
                val depois = checkNotNull(c.gasto(gasto.id))
                assertFalse("$erro", depois.parou)
                assertEquals("$erro", 10, depois.tentativas)
                assertEquals(SyncStatus.FAILED, depois.syncStatus)
                assertNotNull(depois.proximaTentativaEm)
                assertEquals(10, c.api.chamadas.count { it == POST_GASTO })
            }
        }
    }

    /** Caso 17: o gasto parado não é tentado nem com `forcar`; o outro gasto da fila sobe. Também vale para a exclusão. */
    @Test fun gastoParadoNaoEhTentadoNemComForcar() = runTest {
        val parado = cenario.gastoNovoComViagemNoServidor()
        val outro = cenario.inserirGasto(cenario.dias().single().id, titulo = "Jantar")
        cenario.alterarGasto(parado.id) {
            it.copy(syncStatusRaw = SyncStatus.FAILED.valor, syncError = SyncEngine.ERRO_PAROU_DE_ENVIAR, tentativas = 3, proximaTentativaEm = null)
        }

        cenario.sync()
        cenario.sync(forcar = true)

        val criados = api.pedidosGasto.filterIsInstance<FakeSyncApi.PedidoDeGasto.Criar>().map { it.pedido.clientId }
        assertEquals(listOf(outro.clientId), criados)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(outro.id)?.syncStatus)
        assertTrue(checkNotNull(cenario.gasto(parado.id)).parou)
        // Continua contando em "N alterações aguardando envio".
        assertEquals(1, cenario.engine.contarPendentes(cenario.userId))

        // Um parado já com `backendId` e apagado (sem passar pelo repositório) também não manda o DELETE.
        cenario.alterarGasto(outro.id) {
            it.copy(
                deletadoEm = cenario.agora,
                syncStatusRaw = SyncStatus.FAILED.valor,
                syncError = SyncEngine.ERRO_PAROU_DE_ENVIAR,
                tentativas = 3,
                proximaTentativaEm = null,
            )
        }
        api.limparChamadas()
        cenario.sync(forcar = true)
        assertFalse(DELETE_GASTO in api.chamadas)
        assertTrue(api.chamadas.isEmpty())
    }

    /** Caso 18: "Tentar de novo" volta a `pending` do zero, pede o envio forçado, e o sync forçado sobe o gasto. */
    @Test fun tentarDeNovoVoltaAFilaESobe() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        cenario.tresRecusas(gasto.id)
        api.pararDeFalhar(POST_GASTO)

        repoP4.tentarDeNovoGasto(gasto.id)

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertNull(depois.syncError)
        assertNull(depois.proximaTentativaEm)
        assertEquals(1, enviosForcados)

        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val enviado = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.SYNCED, enviado.syncStatus)
        assertNotNull(enviado.backendId)

        // Num gasto que não parou, o botão não faz nada.
        repoP4.tentarDeNovoGasto(gasto.id)
        assertEquals(1, enviosForcados)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gasto.id)?.syncStatus)
    }

    /** Caso 19: editar um gasto parado zera `tentativas` e o prazo; ele sobe na rodada seguinte, sem `forcar`. */
    @Test fun editarGastoParadoVoltaDoZero() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        cenario.tresRecusas(gasto.id)
        api.pararDeFalhar(POST_GASTO)

        repoP4.editarGasto(gasto.id, gasto.diaId, "Almoço corrigido", BigDecimal("30"), Categoria.ALIMENTACAO)

        val editado = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.PENDING, editado.syncStatus)
        assertEquals(0, editado.tentativas)
        assertNull(editado.proximaTentativaEm)
        assertNull(editado.syncError)

        api.limparChamadas()
        assertEquals(0, cenario.sync())
        assertEquals(listOf(POST_GASTO), api.chamadas)
        assertEquals("Almoço corrigido", api.gastos.single().titulo)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gasto.id)?.syncStatus)
    }

    /** Caso 10 segue valendo: editar um gasto em backoff comum mantém `tentativas` e o prazo. */
    @Test fun editarGastoEmBackoffComumMantemAContagem() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        assertEquals(1, cenario.sync(forcar = true))
        val antes = checkNotNull(cenario.gasto(gasto.id))

        repoP4.editarGasto(gasto.id, gasto.diaId, "Almoço corrigido", BigDecimal("30"), Categoria.ALIMENTACAO)

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(1, depois.tentativas)
        assertEquals(antes.proximaTentativaEm, depois.proximaTentativaEm)
    }

    /** Caso 20 sem `backendId`: apagar o parado tira do banco e do total, sem nenhuma chamada. */
    @Test fun apagarGastoParadoSemBackendIdSaiSemChamada() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        cenario.tresRecusas(gasto.id)
        assertValor("25", cenario.ciclo().gastoTotal)

        repoP4.apagarGasto(gasto.id)

        assertNull(cenario.gasto(gasto.id))
        assertValor("0", cenario.ciclo().gastoTotal)
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())
    }

    /** Caso 20 com `backendId`: apagar o parado marca a exclusão do zero e o DELETE sobe. */
    @Test fun apagarGastoParadoComBackendIdMandaODelete() = runTest {
        val gasto = cenario.gastoEditadoNoServidor()
        api.falhar(PUT_GASTO, recusa(409))
        cenario.tresRecusas(gasto.id)

        repoP4.apagarGasto(gasto.id)

        val marcado = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(marcado.deletadoEm)
        assertEquals(SyncStatus.PENDING, marcado.syncStatus)
        assertEquals(0, marcado.tentativas)
        assertNull(marcado.proximaTentativaEm)
        assertNull(marcado.syncError)
        assertValor("0", cenario.ciclo().gastoTotal)

        api.limparChamadas()
        assertEquals(0, cenario.sync())
        assertEquals(listOf(DELETE_GASTO), api.chamadas)
        assertTrue(api.gastos.isEmpty())
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gasto.id)?.syncStatus)
    }

    /** Caso 21: falha, falha, sucesso, falha, falha (todas de conteúdo) não para: o sucesso zera `tentativas`. */
    @Test fun sucessoNoMeioZeraAContagemDeRecusas() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        repeat(2) { assertEquals(1, cenario.sync(forcar = true)) }
        api.pararDeFalhar(POST_GASTO)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(0, cenario.gasto(gasto.id)?.tentativas)

        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço caro") }
        api.falhar(PUT_GASTO, recusa(422))
        repeat(2) { assertEquals(1, cenario.sync(forcar = true)) }

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertFalse(depois.parou)
        assertEquals(2, depois.tentativas)
        assertNotNull(depois.proximaTentativaEm)
    }

    /** Caso 22: a conta troca durante a 3ª recusa: nada é gravado (o gasto segue com 2 falhas, sem parar). */
    @Test fun trocaDeContaNaTerceiraRecusaNaoGrava() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        repeat(2) { assertEquals(1, cenario.sync(forcar = true)) }
        val antes = checkNotNull(cenario.gasto(gasto.id))

        val portao = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        portao.aguardarChegada()
        cenario.usuario.id = "outra-conta"
        portao.liberar()
        tarefa.await()

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(antes, depois)
        assertEquals(2, depois.tentativas)
        assertFalse(depois.parou)
    }

    /** Erro de conteúdo com o gasto editado durante o pedido: o conteúdo novo ainda não foi tentado, então não para. */
    @Test fun recusaDeGastoEditadoDuranteOPedidoNaoPara() = runTest {
        val gasto = cenario.gastoNovoComViagemNoServidor()
        api.falhar(POST_GASTO, recusa(422))
        repeat(2) { assertEquals(1, cenario.sync(forcar = true)) }

        val portao = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        portao.aguardarChegada()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço corrigido") }
        portao.liberar()
        tarefa.await()

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertFalse(depois.parou)
        assertEquals(3, depois.tentativas)
        assertNotNull(depois.proximaTentativaEm)
    }

    // endregion
}
