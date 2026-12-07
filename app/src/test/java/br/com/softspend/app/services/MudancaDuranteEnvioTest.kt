package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T2 (docs/sync-android.md §4.2 e §8.4, `MudancaDuranteEnvioTests` do iOS): o
 * usuário muda o item com a requisição dele em voo. Roteiro: o sync chega ao
 * servidor e fica parado no portão; o teste faz o papel da tela; segura a
 * próxima chamada e libera a primeira; quando a próxima chega, a resposta da
 * primeira já foi gravada e o item está `pending` sem backoff; libera a
 * segunda e, na mesma chamada de `sync`, o servidor fica com o valor novo.
 *
 * O `anexarComprovanteNovoDuranteOUploadSobeONovo` do iOS está no `EnvioDeComprovanteTest` (fase 5a).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MudancaDuranteEnvioTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Editar durante o POST: o `backendId` fica gravado (o POST não se repete) e a edição sobe num PUT. */
    @Test fun editarDuranteOPostSobeOValorNovo() = runTest {
        cenario.criarViagemOffline()
        val gastoId = cenario.gastos().single().id
        val post = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync() }
        post.aguardarChegada()

        cenario.editarGasto(gastoId) { it.copy(titulo = "Jantar", valor = BigDecimal("40")) }
        val put = api.segurar(PUT_GASTO)
        post.liberar()
        assertTrue("a edição feita durante o POST não foi enviada", put.chegouAntes(tarefa))

        val meio = checkNotNull(cenario.gasto(gastoId))
        esperarPendenteSemBackoff(meio.estadoSync)
        assertEquals(api.gastos.single().id, meio.backendId)
        assertEquals("Jantar", meio.titulo)
        assertEquals("Almoço", api.gastos.single().titulo)

        put.liberar()
        assertEquals(0, tarefa.await())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO, PUT_GASTO), api.chamadas)
        assertEquals(1, api.gastos.size)
        assertEquals("Jantar", api.gastos.single().titulo)
        assertValor("40", api.gastos.single().valor)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gastoId)?.syncStatus)
    }

    /** Editar de novo durante o PUT: a segunda edição sobe num segundo PUT. */
    @Test fun editarDuranteOPutSobeOValorNovo() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())
        val gastoId = cenario.gastos().single().id

        cenario.editarGasto(gastoId) { it.copy(titulo = "Almoço executivo") }
        val put1 = api.segurar(PUT_GASTO)
        val tarefa = with(cenario) { iniciarSync() }
        put1.aguardarChegada()

        cenario.editarGasto(gastoId) { it.copy(titulo = "Almoço com cliente", categoriaRaw = Categoria.OUTROS.valorServidor) }
        val put2 = api.segurar(PUT_GASTO)
        put1.liberar()
        assertTrue("a edição feita durante o PUT não foi enviada", put2.chegouAntes(tarefa))

        esperarPendenteSemBackoff(checkNotNull(cenario.gasto(gastoId)).estadoSync)
        assertEquals("Almoço executivo", api.gastos.single().titulo)

        put2.liberar()
        assertEquals(0, tarefa.await())

        assertEquals(2, api.chamadas.count { it == PUT_GASTO })
        assertEquals("Almoço com cliente", api.gastos.single().titulo)
        assertEquals("OUTROS", api.gastos.single().categoria)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gastoId)?.syncStatus)
    }

    /** Apagar durante o POST: o gasto recebe o `backendId` e o DELETE sai; o servidor termina sem o gasto. */
    @Test fun apagarDuranteOPostApagaNoServidor() = runTest {
        cenario.criarViagemOffline()
        val gastoId = cenario.gastos().single().id
        val post = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync() }
        post.aguardarChegada()

        cenario.editarGasto(gastoId) { it.copy(deletadoEm = cenario.agora) }
        val delete = api.segurar(DELETE_GASTO)
        post.liberar()
        assertTrue("o delete feito durante o POST não foi enviado", delete.chegouAntes(tarefa))

        val meio = checkNotNull(cenario.gasto(gastoId))
        esperarPendenteSemBackoff(meio.estadoSync)
        assertNotNull(meio.deletadoEm)
        assertEquals(api.gastos.single().id, meio.backendId)

        delete.liberar()
        tarefa.await()

        assertTrue(api.gastos.isEmpty())
        assertEquals(DELETE_GASTO, api.chamadas.last())
        val fim = checkNotNull(cenario.gasto(gastoId))
        assertNotNull(fim.deletadoEm)
        assertEquals(SyncStatus.SYNCED, fim.syncStatus)
    }

    /** Editar a viagem durante o PUT dela: o segundo título sobe (antes o `synced` era incondicional). */
    @Test fun editarCicloDuranteOPutSobeOValorNovo() = runTest {
        val ciclo = cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())

        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Cuiabá e Chapada") }
        val put1 = api.segurar(PUT_CICLO)
        val tarefa = with(cenario) { iniciarSync() }
        put1.aguardarChegada()

        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Chapada dos Guimarães") }
        val put2 = api.segurar(PUT_CICLO)
        put1.liberar()
        assertTrue("a edição feita durante o PUT da viagem não foi enviada", put2.chegouAntes(tarefa))

        val meio = cenario.ciclo()
        esperarPendenteSemBackoff(meio.estadoSync)
        assertEquals("Chapada dos Guimarães", meio.titulo)
        assertEquals("Cuiabá e Chapada", api.ciclos.single().titulo)

        put2.liberar()
        assertEquals(0, tarefa.await())

        assertEquals("Chapada dos Guimarães", api.ciclos.single().titulo)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
    }

    /** Valor com outra escala (`40` → `40.00`) não é mudança: decimais comparam pelo valor. */
    @Test fun mesmoValorComOutraEscalaNaoEhMudanca() = runTest {
        cenario.criarViagemOffline()
        val gastoId = cenario.gastos().single().id
        val post = api.segurar(POST_GASTO)
        val tarefa = with(cenario) { iniciarSync() }
        post.aguardarChegada()

        // Mesmo valor, escrito com duas casas: o iOS compara Decimal e acha igual.
        cenario.alterarGasto(gastoId) { it.copy(valor = BigDecimal("25.00")) }
        post.liberar()
        assertEquals(0, tarefa.await())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(gastoId)?.syncStatus)
    }
}
