package br.com.softspend.app.services

import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.deveRenovarToken
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 403 `subscription_required` (docs/sync-android.md §4.4 e §8.6,
 * `AssinaturaSyncTests` do iOS): a viagem nova sem assinatura fica na fila
 * (`pending`, sem backoff, sem descarte, sem logout); dias e gastos dela
 * esperam o `backendId` e sobem todos no `sync(forcar = true)` depois da compra.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssinaturaSyncTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Viagem com dois dias e um gasto no primeiro, criada no aparelho (nada enviado). */
    private suspend fun criarViagem(titulo: String = "Cuiabá, MT"): CicloSoftex {
        val ciclo = cenario.inserirCiclo(
            titulo = titulo,
            valorTotal = BigDecimal("200"),
            gastoTotal = BigDecimal("25"),
            periodo = "01/09 - 02/09",
        )
        val dia1 = cenario.inserirDia(ciclo.id, data = cenario.hoje(), saldo = BigDecimal("75"))
        cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        cenario.inserirGasto(dia1.id)
        return ciclo
    }

    /** Viagem nova recusada pelo servidor (o cenário de quase todos os testes). */
    private suspend fun viagemBloqueada(): UUID {
        val ciclo = criarViagem()
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        cenario.sync(forcar = true)
        return ciclo.id
    }

    @Test fun viagemNovaCom403FicaPendenteSemBackoff() = runTest {
        val id = viagemBloqueada()

        val local = checkNotNull(cenario.ciclo(id))
        assertEquals(SyncStatus.PENDING, local.syncStatus)
        assertEquals(0, local.tentativas)
        assertNull(local.proximaTentativaEm)
        assertEquals(SyncEngine.ERRO_ASSINATURA_NECESSARIA, local.syncError)
        assertNull(local.backendId)
        assertTrue(api.ciclos.isEmpty())
    }

    @Test fun diasEGastosDaViagemBloqueadaNaoSaoEnviados() = runTest {
        viagemBloqueada()
        cenario.sync(forcar = true)

        assertFalse(POST_DIAS_LOTE in api.chamadas)
        assertFalse(POST_GASTO in api.chamadas)
        assertTrue(api.dias.isEmpty() && api.gastos.isEmpty())
        val dias = cenario.dias()
        val gastos = cenario.gastos()
        assertEquals(2, dias.size)
        assertEquals(1, gastos.size)
        assertTrue(dias.all { it.syncStatus == SyncStatus.PENDING && it.tentativas == 0 })
        assertTrue(gastos.all { it.syncStatus == SyncStatus.PENDING && it.tentativas == 0 })
    }

    @Test fun soUmPostCicloPorSync() = runTest {
        criarViagem()
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())

        // Viagem + 2 dias + 1 gasto contam como aguardando envio.
        assertEquals(4, cenario.sync(forcar = true))
        assertEquals(listOf(POST_CICLO), api.chamadas)

        api.limparChamadas()
        cenario.sync(forcar = true)
        assertEquals(listOf(POST_CICLO), api.chamadas)
    }

    /** Outra viagem progredindo faz o sync rodar mais passadas; a bloqueada não é reenviada nelas. */
    @Test fun viagemBloqueadaNaoReenviaNasPassadasSeguintes() = runTest {
        val antiga = criarViagem(titulo = "Recife, PE")
        assertEquals(0, cenario.sync(forcar = true))
        cenario.inserirDia(antiga.id, data = cenario.hoje(2))

        criarViagem()
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        api.limparChamadas()
        cenario.sync(forcar = true)

        assertEquals(1, api.chamadas.count { it == POST_CICLO })
        assertTrue(POST_DIAS_LOTE in api.chamadas)
    }

    @Test fun depoisDaCompraTudoSobeNaMesmaChamada() = runTest {
        val id = viagemBloqueada()

        api.pararDeFalhar(POST_CICLO)
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(1, api.ciclos.size)
        assertEquals(2, api.dias.size)
        assertEquals(1, api.gastos.size)
        assertEquals(1, api.chamadas.count { it == POST_CICLO })
        val local = checkNotNull(cenario.ciclo(id))
        assertEquals(SyncStatus.SYNCED, local.syncStatus)
        assertNull(local.syncError)
        assertNotNull(local.backendId)
        assertTrue(cenario.dias().all { it.syncStatus == SyncStatus.SYNCED })
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED })
    }

    @Test fun outro403VaiParaFalhaComBackoff() = runTest {
        val ciclo = criarViagem()
        api.falhar(POST_CICLO, APIError.ServerError("forbidden", "-", 403))
        cenario.sync(forcar = true)

        val local = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals(SyncStatus.FAILED, local.syncStatus)
        assertEquals(1, local.tentativas)
        assertNotNull(local.proximaTentativaEm)
        assertEquals("forbidden", local.syncError)
    }

    /** 500 e erro de rede seguem como sempre: falha com backoff, e a viagem pode estar no servidor (T7). */
    @Test fun erro500ERedeSeguemComoHoje() = runTest {
        for (erro in listOf(FakeSyncApi.erroSimulado(), IOException("sem conexão"))) {
            val ciclo = criarViagem()
            api.falhar(POST_CICLO, erro)
            cenario.sync(forcar = true)

            val local = checkNotNull(cenario.ciclo(ciclo.id))
            assertEquals(SyncStatus.FAILED, local.syncStatus)
            assertEquals(1, local.tentativas)
            assertNotNull(local.proximaTentativaEm)
            assertEquals(PoliticaDeReenvio.mensagem(erro), local.syncError)
            assertNotEquals(SyncEngine.ERRO_ASSINATURA_NECESSARIA, local.syncError)
            assertTrue(local.podeTerSidoCriadoNoServidor)
            // A próxima volta do laço começa sem esta viagem na fila.
            cenario.alterarCiclo(ciclo.id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.SYNCED.valor) }
        }
    }

    @Test fun assinaturaNaoRenovaTokenNemDesloga() = runTest {
        // Só o 401 passa pela renovação/logout do NetworkManager.
        assertTrue(deveRenovarToken(401, logout401 = true))
        assertFalse(deveRenovarToken(403, logout401 = true))
        assertFalse(deveRenovarToken(401, logout401 = false))

        // Detecção no erro tipado.
        assertTrue(FakeSyncApi.semAssinatura().assinaturaNecessaria)
        assertFalse(APIError.ServerError("forbidden", "-", 403).assinaturaNecessaria)
        assertFalse(APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "-", 401).assinaturaNecessaria)
        assertFalse(APIError.Authentication().assinaturaNecessaria)

        // O sync não faz nada além do POST recusado: nenhuma outra chamada, nada apagado no aparelho.
        viagemBloqueada()
        assertEquals(listOf(POST_CICLO), api.chamadas)
        assertEquals(1, cenario.ciclos().size)
        assertEquals(2, cenario.dias().size)
        assertEquals(1, cenario.gastos().size)
    }

    /**
     * Apagar a viagem bloqueada não faz requisição: ela não pode estar no
     * servidor. (No iOS a exclusão local tira a linha na hora — isso é do
     * repositório da fase 3d; aqui o motor recebe a viagem marcada e conclui
     * sem chamar a API.)
     */
    @Test fun apagarViagemBloqueadaNaoFazRequisicao() = runTest {
        val id = viagemBloqueada()
        val viagem = checkNotNull(cenario.ciclo(id))
        assertFalse(viagem.podeTerSidoCriadoNoServidor)

        cenario.alterarCiclo(id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.PENDING.valor) }
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertTrue(api.chamadas.isEmpty())
        assertEquals(SyncStatus.SYNCED, cenario.ciclo(id)?.syncStatus)
    }

    /** O marcador vale mais que `tentativas`: uma tentativa anterior seguida do 403 garante que o `client_id` não está lá. */
    @Test fun marcadorTiraDoTalvezNoServidorMesmoComTentativas() {
        val ciclo = CicloSoftex(
            userId = cenario.userId,
            valorTotal = BigDecimal("100"),
            gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("100"),
            periodo = "01/09 - 01/09",
            titulo = "x",
            tentativas = 2,
            syncError = SyncEngine.ERRO_ASSINATURA_NECESSARIA,
        )
        assertFalse(ciclo.podeTerSidoCriadoNoServidor)
    }

    /** Viagem marcada como apagada (POST com resposta perdida) cuja recuperação do id recebe o 403: sai sem DELETE. */
    @Test fun recuperacaoDoIdCom403ContaComoNaoExiste() = runTest {
        val ciclo = criarViagem()
        api.falhar(POST_CICLO)
        cenario.sync(forcar = true)
        check(checkNotNull(cenario.ciclo(ciclo.id)).podeTerSidoCriadoNoServidor)
        cenario.alterarCiclo(ciclo.id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.PENDING.valor) }

        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        api.limparChamadas()
        cenario.sync(forcar = true)

        assertEquals(listOf(POST_CICLO), api.chamadas)
        val final = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
        assertNull(final.backendId)
    }

    /** A viagem que já existe no servidor não é afetada: a edição sobe pelo PUT normalmente. */
    @Test fun edicaoDeViagemExistenteSegueNormal() = runTest {
        val ciclo = criarViagem()
        assertEquals(0, cenario.sync(forcar = true))
        val backendId = checkNotNull(cenario.ciclo(ciclo.id)?.backendId)

        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Cuiabá e Chapada") }
        api.falhar(POST_CICLO, FakeSyncApi.semAssinatura())
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_CICLO), api.chamadas)
        assertEquals("Cuiabá e Chapada", api.ciclos.single { it.id == backendId }.titulo)
        val final = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
        assertNull(final.syncError)
    }

    /**
     * O gasto da viagem bloqueada fica na fila e o marcador fica na viagem —
     * é o que o `EstadoEnvio.de(gasto)` do iOS lê para mostrar "Assinatura
     * necessária" (o componente de tela entra na fase 4).
     */
    @Test fun gastoDaViagemBloqueadaMostraAssinaturaNecessaria() = runTest {
        val id = viagemBloqueada()

        val gasto = cenario.gastos().single()
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        assertNull(gasto.syncError)
        assertEquals(SyncEngine.ERRO_ASSINATURA_NECESSARIA, cenario.ciclo(id)?.syncError)
    }
}
