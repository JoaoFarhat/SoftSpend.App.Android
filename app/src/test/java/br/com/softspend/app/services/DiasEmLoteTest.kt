package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import java.math.BigDecimal
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Os dias pendentes de uma viagem sobem num `POST .../dias/lote` só, em partes
 * de 60 (docs/sync-android.md §4.3 e §8.4, `DiasEmLoteTests` do iOS). Cada
 * dia da resposta casa pelo `client_id`, não pela posição; o que não volta
 * falha sozinho; 404 descarta os dias do lote.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiasEmLoteTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Viagem de 10 dias criada sem internet: um único `postDiasLote` com os 10, todos `synced` com `backendId`. */
    @Test fun dezDiasSobemNumPedidoSo() = runTest {
        cenario.criarViagem(qtdDias = 10)

        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals(listOf(10), api.lotesDias.map { it.size })
        assertEquals(10, api.dias.size)
        val remotos = api.dias.associate { it.clientId to it.id }
        val dias = cenario.dias()
        assertEquals(10, dias.size)
        for (dia in dias) {
            assertEquals(SyncStatus.SYNCED, dia.syncStatus)
            assertEquals(remotos[dia.clientId], dia.backendId)
        }
    }

    /** Cada pedido do lote leva o `data_local` do dia (a data da meia-noite UTC guardada), e o servidor o devolve. */
    @Test fun loteEnviaDataLocalDeCadaDia() = runTest {
        cenario.criarViagem(qtdDias = 3)

        assertEquals(0, cenario.sync())

        val lote = api.lotesDias.single()
        assertEquals(3, lote.size)
        assertEquals(cenario.dias().map { DiaDoCalendario.texto(it.data) }.toSet(), lote.map { it.dataLocal }.toSet())
        for (pedido in lote) {
            val dia = DiaDoCalendario.data(pedido.dataLocal!!)!!
            assertEquals(dia.atStartOfDay(ZoneOffset.UTC).toInstant(), pedido.data)
        }
        assertEquals(lote.map { it.dataLocal }.toSet(), api.dias.map { it.dataLocal }.toSet())
    }

    /**
     * Servidor antigo: a resposta vem sem `data_local` e com o `data` em
     * outra meia-noite. O app lê o mesmo dia de calendário, não troca a data
     * guardada e não conta isso como mudança do usuário: um único
     * `postDiasLote` e o dia fica `synced`.
     */
    @Test fun respostaSemDataLocalNaoMudaODiaNemReenvia() = runTest {
        cenario.criarViagem(qtdDias = 3)
        val antes = cenario.dias().associate { it.id to it.data }
        // Servidor antigo: sem `data_local` e com o `data` na meia-noite de São Paulo (03:00Z).
        api.reescreverRespostaDosDias = { resposta, _ ->
            resposta.map { it.copy(data = it.data.plusSeconds(3 * 3600), dataLocal = null) }
        }

        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals(listOf(3), api.lotesDias.map { it.size })
        for (dia in cenario.dias()) {
            assertEquals(SyncStatus.SYNCED, dia.syncStatus)
            assertNotNull(dia.backendId)
            assertEquals(antes[dia.id], dia.data)
        }
    }

    /**
     * Saldo mexido durante o envio (um gasto entrou no meio): o dia volta a
     * `pending` sem backoff e sobe de novo na passada seguinte, com o saldo
     * local preservado (o do servidor não o substitui).
     */
    @Test fun saldoEditadoDuranteOEnvioFicaPending() = runTest {
        cenario.criarViagem(qtdDias = 3)
        val post1 = api.segurar(POST_DIAS_LOTE)
        val tarefa = with(cenario) { iniciarSync() }
        post1.aguardarChegada()

        val editado = cenario.dias().first().id
        cenario.editarDia(editado) { it.copy(saldo = BigDecimal("42")) }

        val post2 = api.segurar(POST_DIAS_LOTE)
        post1.liberar()
        assertTrue("o dia com saldo mexido durante o envio não foi reenviado", post2.chegouAntes(tarefa))

        val meio = cenario.dias()
        meio.filter { it.id != editado }.forEach { assertEquals(SyncStatus.SYNCED, it.syncStatus) }
        val aindaPendente = meio.single { it.id == editado }
        esperarPendenteSemBackoff(aindaPendente.estadoSync)
        assertNotNull(aindaPendente.backendId)
        assertValor("42", aindaPendente.saldo)

        post2.liberar()
        assertEquals(0, tarefa.await())
        assertEquals(listOf(3, 1), api.lotesDias.map { it.size })
        cenario.dias().forEach { assertEquals(SyncStatus.SYNCED, it.syncStatus) }
        // O dia já tinha backendId no reenvio: o saldo do servidor não substitui o do usuário.
        assertValor("42", cenario.dia(editado)?.saldo)
    }

    /** Acima de 60, em partes de 60: 70 dias viram dois pedidos (60 + 10). */
    @Test fun setentaDiasSobemEmDoisLotes() = runTest {
        cenario.criarViagem(qtdDias = 70)

        assertEquals(0, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_DIAS_LOTE), api.chamadas)
        assertEquals(listOf(60, 10), api.lotesDias.map { it.size })
        assertEquals(70, api.dias.size)
        val dias = cenario.dias()
        assertEquals(70, dias.size)
        dias.forEach {
            assertEquals(SyncStatus.SYNCED, it.syncStatus)
            assertNotNull(it.backendId)
        }
    }

    /** Um dia com a data mexida durante o envio fica `pending` (sem backoff) e sobe de novo; os outros ficam `synced`. */
    @Test fun diaEditadoDuranteOEnvioFicaPending() = runTest {
        cenario.criarViagem(qtdDias = 5)
        val post1 = api.segurar(POST_DIAS_LOTE)
        val tarefa = with(cenario) { iniciarSync() }
        post1.aguardarChegada()

        val editado = cenario.dias().first().id
        cenario.editarDia(editado) { it.copy(data = it.data.plusDays(100)) }

        val post2 = api.segurar(POST_DIAS_LOTE)
        post1.liberar()
        assertTrue("o dia editado durante o envio não foi reenviado", post2.chegouAntes(tarefa))

        val meio = cenario.dias()
        meio.filter { it.id != editado }.forEach {
            assertEquals(SyncStatus.SYNCED, it.syncStatus)
            assertNotNull(it.backendId)
        }
        val aindaPendente = meio.single { it.id == editado }
        esperarPendenteSemBackoff(aindaPendente.estadoSync)
        assertNotNull(aindaPendente.backendId)

        post2.liberar()
        assertEquals(0, tarefa.await())
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_DIAS_LOTE), api.chamadas)
        assertEquals(listOf(5, 1), api.lotesDias.map { it.size })
        assertEquals(5, api.dias.size)
        cenario.dias().forEach { assertEquals(SyncStatus.SYNCED, it.syncStatus) }
    }

    /** Resposta sem um dos dias enviados: só ele falha; os outros sobem. */
    @Test fun diaAusenteDaRespostaFalhaSozinho() = runTest {
        cenario.criarViagem(qtdDias = 5)
        val ausente = cenario.dias()[2]
        api.omitirDaResposta(ausente.clientId)

        assertEquals(1, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals(5, api.dias.size)
        val dias = cenario.dias()
        dias.filter { it.id != ausente.id }.forEach {
            assertEquals(SyncStatus.SYNCED, it.syncStatus)
            assertNotNull(it.backendId)
        }
        val falho = dias.single { it.id == ausente.id }
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertEquals(SyncEngine.ERRO_DIA_AUSENTE, falho.syncError)
        assertEquals(1, falho.tentativas)
        assertEquals(cenario.agora.plusSeconds(120), falho.proximaTentativaEm)
        assertNull(falho.backendId)
    }

    /** Resposta com os 2 dias em ordem trocada: cada dia local recebe o id do seu `client_id`, não o da posição. */
    @Test fun respostaEmOrdemTrocadaCasaPeloClientId() = runTest {
        cenario.criarViagem(qtdDias = 2)
        api.reescreverRespostaDosDias = { resposta, _ -> resposta.reversed() }

        assertEquals(0, cenario.sync())

        val remotos = api.dias.associate { it.clientId to it.id }
        assertEquals(2, remotos.size)
        for (dia in cenario.dias()) {
            assertEquals(SyncStatus.SYNCED, dia.syncStatus)
            assertEquals(remotos[dia.clientId], dia.backendId)
        }
    }

    /** Erro que não é 404 nem 429: o pedido falhou para o lote inteiro; resolvido, um sync forçado sobe tudo. */
    @Test fun erroGenericoFalhaOLoteInteiro() = runTest {
        cenario.criarViagem(qtdDias = 5)
        api.falhar(POST_DIAS_LOTE)

        assertEquals(5, cenario.sync())
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertTrue(api.dias.isEmpty())
        cenario.dias().forEach {
            assertEquals(SyncStatus.FAILED, it.syncStatus)
            assertEquals(1, it.tentativas)
            assertNotNull(it.syncError)
            assertNotNull(it.proximaTentativaEm)
            assertNull(it.backendId)
        }

        api.pararDeFalhar(POST_DIAS_LOTE)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(5, 5), api.lotesDias.map { it.size })
        cenario.dias().forEach {
            assertEquals(SyncStatus.SYNCED, it.syncStatus)
            assertNotNull(it.backendId)
        }
    }

    /** 404 da API no lote (a viagem foi apagada em outro aparelho): os dias saem com os gastos, que saem do total. */
    @Test fun erro404DescartaOsDiasDoLote() = runTest {
        val ciclo = cenario.criarViagem(qtdDias = 5)
        api.falhar(POST_DIAS_LOTE, FakeSyncApi.naoEncontrado())
        // Um gasto vivo num dos dias (como o lançamento faz: entra no total).
        cenario.inserirGasto(cenario.dias().first().id, valor = BigDecimal("40"), titulo = "Hotel")
        cenario.somarAoTotal(ciclo.id, BigDecimal("40"))

        assertEquals(0, cenario.sync())
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)

        // Segundo sync (forçado): nada foi reenviado — o lote foi descartado.
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())

        assertTrue(cenario.dias().isEmpty())
        assertTrue(cenario.gastos().isEmpty())
        assertValor("0", cenario.ciclo().gastoTotal)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
    }
}
