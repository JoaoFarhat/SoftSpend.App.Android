package br.com.softspend.app.services

import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import java.math.BigDecimal
import java.util.UUID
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
 * Editar uma viagem que ainda não subiu (sem `backendId`) salva no aparelho,
 * como todo o resto do app (tarefa de 23/12). A edição entra no `POST` da
 * criação; se um `POST` anterior chegou ao servidor e a resposta se perdeu, o
 * `client_id` deduplica, a resposta volta com os campos de antes e o motor
 * manda o `PUT` na passada seguinte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditarViagemNaoEnviadaTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    /** Começa sem internet: a viagem é criada e editada no avião. */
    private var conectado = false

    private val repo = RepositorioViagens(
        banco = cenario.banco,
        api = ListasDoServidorFalso(api),
        usuarioAtual = { cenario.usuario.id },
        estaConectado = { conectado },
        semEspaco = { false },
        relogio = cenario.relogio,
    )

    @After fun fechar() = cenario.close()

    /** "Cuiabá, MT", 3 dias a partir de hoje, R$ 300, criada sem internet. */
    private suspend fun criarNoAviao(): UUID {
        val hoje = cenario.hoje()
        repo.criarViagem("Cuiabá, MT", hoje, hoje.plusDays(2), BigDecimal("300"))
        return cenario.ciclo().id
    }

    /** Título novo e um dia a menos (o último sai). */
    private suspend fun corrigirNomeEEncurtar(id: UUID) {
        val hoje = cenario.hoje()
        repo.editarViagem(id, "Recife, PE", hoje, hoje.plusDays(1), BigDecimal("300"))
    }

    @Test fun editadaSemInternetSobeNumPostSoComOsCamposNovos() = runTest {
        val id = criarNoAviao()
        corrigirNomeEEncurtar(id)
        assertNull(cenario.ciclo(id)?.backendId)

        conectado = true
        assertEquals(0, cenario.sync(forcar = true))

        // Um POST só, já com o título novo; o dia tirado nunca subiu e sai sem pedido.
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertFalse(api.chamadas.any { it == PUT_CICLO || it == DELETE_DIA || it == DELETE_CICLO })
        val remoto = api.ciclos.single()
        assertEquals("Recife, PE", remoto.titulo)
        assertEquals("${cenario.hoje().format(DDMM)} - ${cenario.hoje(1).format(DDMM)}", remoto.periodo)
        assertValor("150", remoto.diaria)
        assertEquals(1, api.lotesDias.size)
        assertEquals(2, api.lotesDias.single().size)
        assertEquals(2, api.dias.size)

        val ciclo = checkNotNull(cenario.ciclo(id))
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertNotNull(ciclo.backendId)
        val dias = cenario.dias()
        assertEquals(2, dias.count { it.deletadoEm == null })
        assertTrue(dias.all { it.syncStatus == SyncStatus.SYNCED })
    }

    @Test fun postComRespostaPerdidaEdicaoENovoSyncTerminaComOTituloNovo() = runTest {
        val id = criarNoAviao()
        conectado = true
        // O POST chega ao servidor, mas a resposta se perde.
        api.perderResposta(POST_CICLO)
        cenario.sync(forcar = true)
        assertEquals("Cuiabá, MT", api.ciclos.single().titulo)
        assertNull(cenario.ciclo(id)?.backendId)

        repo.editarViagem(id, "Recife, PE", cenario.hoje(), cenario.hoje(2), BigDecimal("450"))
        api.limparChamadas()

        assertEquals(0, cenario.sync(forcar = true))

        // O POST deduplicou (resposta com os campos de antes): o PUT vem depois.
        val chamadas = api.chamadas
        assertEquals(1, chamadas.count { it == POST_CICLO })
        assertEquals(1, chamadas.count { it == PUT_CICLO })
        assertTrue(chamadas.indexOf(POST_CICLO) < chamadas.indexOf(PUT_CICLO))
        val remoto = api.ciclos.single()
        assertEquals("Recife, PE", remoto.titulo)
        assertValor("450", remoto.valorTotal)
        assertValor("150", remoto.diaria)
        val ciclo = checkNotNull(cenario.ciclo(id))
        assertEquals(remoto.id, ciclo.backendId)
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertEquals("Recife, PE", ciclo.titulo)
    }

    @Test fun aguardandoAssinaturaPodeSerEditadaEVoltaAEsperar() = runTest {
        val id = criarNoAviao()
        conectado = true
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        cenario.sync(forcar = true)
        assertEquals(SyncEngine.ERRO_ASSINATURA_NECESSARIA, cenario.ciclo(id)?.syncError)

        corrigirNomeEEncurtar(id)
        assertEquals("Recife, PE", cenario.ciclo(id)?.titulo)

        // Ainda sem assinatura: volta a esperar, sem backoff e sem nada no servidor.
        cenario.sync(forcar = true)
        val esperando = checkNotNull(cenario.ciclo(id))
        assertEquals(SyncEngine.ERRO_ASSINATURA_NECESSARIA, esperando.syncError)
        assertEquals(SyncStatus.PENDING, esperando.syncStatus)
        assertNull(esperando.proximaTentativaEm)
        assertTrue(api.ciclos.isEmpty())

        // Comprou: sobe num POST só, com o que foi editado.
        api.pararDeFalhar(POST_CICLO)
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
        assertEquals("Recife, PE", api.ciclos.single().titulo)
        assertEquals(2, api.dias.size)
    }

    /** POST normal (sem deduplicar): a resposta bate com o pedido e não há PUT. */
    @Test fun respostaIgualAoPedidoNaoPedePut() = runTest {
        criarNoAviao()
        conectado = true
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE), api.chamadas)
    }

    @Test fun respostaBateComOPedidoConfereOsCampos() {
        val pedido = CicloCreateRequest("c1", "Recife, PE", BigDecimal("300"), BigDecimal("100"), "01/09 - 03/09", "EUR")
        fun resposta(
            titulo: String = "Recife, PE",
            total: String = "300.00",
            diaria: String = "100.0",
            periodo: String = "01/09 - 03/09",
            moeda: String? = "EUR",
        ) = CicloResponse(
            id = 1, clientId = "c1", valorTotal = BigDecimal(total), gastoTotal = BigDecimal.ZERO,
            periodo = periodo, diaria = BigDecimal(diaria), titulo = titulo, moeda = moeda,
        )

        assertTrue(SyncEngine.respostaBateComOPedido(resposta(), pedido))
        // Servidor antigo, sem a moeda: não conta.
        assertTrue(SyncEngine.respostaBateComOPedido(resposta(moeda = null), pedido))
        assertFalse(SyncEngine.respostaBateComOPedido(resposta(titulo = "Cuiabá, MT"), pedido))
        assertFalse(SyncEngine.respostaBateComOPedido(resposta(total = "450"), pedido))
        assertFalse(SyncEngine.respostaBateComOPedido(resposta(diaria = "150"), pedido))
        assertFalse(SyncEngine.respostaBateComOPedido(resposta(periodo = "01/09 - 02/09"), pedido))
        assertFalse(SyncEngine.respostaBateComOPedido(resposta(moeda = "BRL"), pedido))
    }

    private companion object {
        val DDMM: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("dd/MM")
    }
}
