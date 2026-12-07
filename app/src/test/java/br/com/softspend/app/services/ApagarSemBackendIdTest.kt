package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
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
 * T7 (docs/sync-android.md §4.6 e §8.7, `ApagarSemBackendIdTests` do iOS):
 * item apagado no aparelho sem `backendId`, mas cujo POST já foi tentado,
 * pode existir no servidor (o pedido foi atendido e a resposta se perdeu). O
 * motor repete o POST com o mesmo `client_id` só para descobrir o id e manda o
 * `DELETE`. Item nunca enviado conclui só no aparelho, sem requisição.
 *
 * No iOS a marcação vem do `CiclosViewModel` (`deleteCiclo`, `deleteGasto`,
 * `editCiclo`); as escritas locais são da fase 3d, então aqui o teste marca
 * `deletadoEm` direto, como elas vão marcar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApagarSemBackendIdTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    private suspend fun sync() = cenario.sync(forcar = true)

    /** Viagem com um dia, criada no aparelho (nada enviado). */
    private suspend fun criarViagem() = cenario.inserirCiclo().also { cenario.inserirDia(it.id) }

    /** Viagem com um dia já no servidor; log de chamadas zerado. */
    private suspend fun subirViagem() {
        criarViagem()
        assertEquals(0, sync())
        check(api.dias.size == 1)
        api.limparChamadas()
    }

    /** Estado de quem ficou com o POST "no ar": sem id, com a tentativa contada. */
    private fun esperarRespostaPerdida(estado: EstadoSync, backendId: Long?) {
        assertNull(backendId)
        assertEquals(SyncStatus.FAILED, estado.syncStatus)
        assertEquals(1, estado.tentativas)
    }

    /** Como a exclusão faz com item que pode estar no servidor: marca `deletadoEm` e volta a `pending`. */
    private suspend fun marcarCicloApagado(id: UUID) =
        cenario.alterarCiclo(id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.PENDING.valor) }

    private suspend fun marcarGastoApagado(id: UUID) =
        cenario.alterarGasto(id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.PENDING.valor) }

    /** Viagem: o POST foi atendido e a resposta se perdeu; o usuário a apaga; o sync descobre o id e manda o DELETE. */
    @Test fun viagemComRespostaPerdidaSaiDoServidor() = runTest {
        val ciclo = criarViagem()
        api.perderResposta(POST_CICLO)
        sync()
        check(api.ciclos.size == 1)
        val local = checkNotNull(cenario.ciclo(ciclo.id))
        esperarRespostaPerdida(local.estadoSync, local.backendId)
        assertTrue(local.podeTerSidoCriadoNoServidor)

        marcarCicloApagado(ciclo.id)
        api.limparChamadas()
        assertEquals(0, sync())

        assertTrue(api.ciclos.isEmpty())
        assertEquals(listOf(POST_CICLO, DELETE_CICLO), api.chamadas)
        val final = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
        assertNotNull(final.backendId)
    }

    /** Gasto: o mesmo caso. */
    @Test fun gastoComRespostaPerdidaSaiDoServidor() = runTest {
        subirViagem()
        val gasto = cenario.inserirGasto(cenario.dias().single().id)
        api.perderResposta(POST_GASTO)
        sync()
        check(api.gastos.size == 1)
        val local = checkNotNull(cenario.gasto(gasto.id))
        esperarRespostaPerdida(local.estadoSync, local.backendId)

        marcarGastoApagado(gasto.id)
        api.limparChamadas()
        assertEquals(0, sync())

        assertTrue(api.gastos.isEmpty())
        assertEquals(listOf(POST_GASTO, DELETE_GASTO), api.chamadas)
        val final = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(final.deletadoEm)
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
    }

    /** Dia removido na edição da viagem cujo POST se perdeu: o sync descobre o id (POST do lote com 1 dia) e apaga; o outro fica. */
    @Test fun diaRemovidoNaEdicaoComRespostaPerdidaSaiDoServidor() = runTest {
        subirViagem()
        val ciclo = cenario.ciclo()
        val diaNovo = cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        api.perderResposta(POST_DIAS_LOTE)
        sync()
        check(api.dias.size == 2)
        val diaQueFica = api.dias.first().id
        val perdido = checkNotNull(cenario.dia(diaNovo.id))
        esperarRespostaPerdida(perdido.estadoSync, perdido.backendId)

        // A edição mantém só o primeiro dia: o outro ganha `deletadoEm`.
        cenario.editarDia(diaNovo.id) { it.copy(deletadoEm = cenario.agora) }
        cenario.editarCiclo(ciclo.id) { it.copy(periodo = "01/09 - 01/09") }
        api.limparChamadas()
        assertEquals(0, sync())

        assertEquals(listOf(diaQueFica), api.dias.map { it.id })
        assertTrue(POST_DIAS_LOTE in api.chamadas)
        assertTrue(DELETE_DIA in api.chamadas)
        assertEquals(1, api.lotesDias.single().size)
        assertEquals(SyncStatus.SYNCED, cenario.dia(diaNovo.id)?.syncStatus)
    }

    /**
     * Viagem com o dia A no servidor e o dia B cujo POST se perdeu; o usuário
     * apaga B. Monta o caso e devolve (id local de B, id remoto de A, id remoto de B).
     */
    private suspend fun diaPerdidoEApagado(): Triple<UUID, Long, Long> {
        subirViagem()
        val ciclo = cenario.ciclo()
        val diaNovo = cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        api.perderResposta(POST_DIAS_LOTE)
        sync()
        check(api.dias.size == 2)
        val remotoA = api.dias.single { it.clientId != diaNovo.clientId }.id
        val remotoB = api.dias.single { it.clientId == diaNovo.clientId }.id
        val perdido = checkNotNull(cenario.dia(diaNovo.id))
        esperarRespostaPerdida(perdido.estadoSync, perdido.backendId)
        cenario.editarDia(diaNovo.id) { it.copy(deletadoEm = cenario.agora) }
        api.limparChamadas()
        return Triple(diaNovo.id, remotoA, remotoB)
    }

    /**
     * Na recuperação do id, o servidor devolve 2 dias com o outro primeiro: o
     * dia apagado recebe o id do seu `client_id` e só ele sai do servidor (com
     * o id da posição, o `DELETE` apagaria o dia A).
     */
    @Test fun recuperacaoDoDiaCasaPeloClientIdComRespostaEmOrdemTrocada() = runTest {
        val (idB, remotoA, remotoB) = diaPerdidoEApagado()
        api.reescreverRespostaDosDias = { resposta, daViagem ->
            daViagem.filter { remoto -> resposta.none { it.clientId == remoto.clientId } } + resposta
        }

        assertEquals(0, sync())

        assertEquals(listOf(POST_DIAS_LOTE, DELETE_DIA), api.chamadas)
        assertEquals(listOf(remotoA), api.dias.map { it.id })
        val final = checkNotNull(cenario.dia(idB))
        assertEquals(remotoB, final.backendId)
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
    }

    /** Resposta da recuperação sem o `client_id` do dia: nenhum id é gravado, nada é apagado e o dia fica em backoff. */
    @Test fun recuperacaoDoDiaSemOClientIdNaRespostaNaoGravaId() = runTest {
        val (idB, remotoA, remotoB) = diaPerdidoEApagado()
        api.reescreverRespostaDosDias = { resposta, daViagem ->
            daViagem.filter { remoto -> resposta.none { it.clientId == remoto.clientId } }
        }

        sync()

        assertEquals(listOf(POST_DIAS_LOTE), api.chamadas)
        assertEquals(setOf(remotoA, remotoB), api.dias.map { it.id }.toSet())
        val marcado = checkNotNull(cenario.dia(idB))
        assertNull(marcado.backendId)
        assertNotNull(marcado.deletadoEm)
        assertEquals(SyncStatus.FAILED, marcado.syncStatus)
        assertEquals(SyncEngine.ERRO_DIA_AUSENTE, marcado.syncError)
        assertEquals(2, marcado.tentativas)
        assertNotNull(marcado.proximaTentativaEm)

        // O servidor volta a responder certo: o sync seguinte apaga só o dia B.
        api.reescreverRespostaDosDias = null
        assertEquals(0, sync())
        assertEquals(listOf(remotoA), api.dias.map { it.id })
        assertEquals(remotoB, cenario.dia(idB)?.backendId)
    }

    /** Recuperação do id que falha (servidor fora): o item continua marcado, com backoff, e sai no sync seguinte. */
    @Test fun recuperacaoQueFalhaTentaDeNovo() = runTest {
        val ciclo = criarViagem()
        api.perderResposta(POST_CICLO)
        sync()
        marcarCicloApagado(ciclo.id)

        api.falhar(POST_CICLO)
        api.limparChamadas()
        sync()
        assertEquals(listOf(POST_CICLO), api.chamadas)
        assertEquals(1, api.ciclos.size)
        val marcada = checkNotNull(cenario.ciclo(ciclo.id))
        assertNotNull(marcada.deletadoEm)
        assertEquals(SyncStatus.FAILED, marcada.syncStatus)
        assertEquals(2, marcada.tentativas)

        api.pararDeFalhar(POST_CICLO)
        sync()
        assertTrue(api.ciclos.isEmpty())
    }

    /** Viagem criada sem internet e nunca enviada: apagá-la não gera requisição. */
    @Test fun viagemNuncaEnviadaNaoGeraRequisicao() = runTest {
        val ciclo = criarViagem()
        assertFalse(checkNotNull(cenario.ciclo(ciclo.id)).podeTerSidoCriadoNoServidor)
        marcarCicloApagado(ciclo.id)

        assertEquals(0, sync())

        assertTrue(api.chamadas.isEmpty())
        assertTrue(api.ciclos.isEmpty())
        assertEquals(SyncStatus.SYNCED, cenario.ciclo(ciclo.id)?.syncStatus)
    }

    /** Gasto nunca enviado (num dia já no servidor): o sync só o dá como resolvido, sem requisição. */
    @Test fun gastoNuncaEnviadoNaoGeraRequisicao() = runTest {
        subirViagem()
        val gasto = cenario.inserirGasto(cenario.dias().single().id)
        marcarGastoApagado(gasto.id)

        assertEquals(0, sync())

        assertTrue(api.chamadas.isEmpty())
        assertTrue(api.gastos.isEmpty())
        val final = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(final.deletadoEm)
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
    }

    /** A regra do "talvez no servidor": só conta envio já tentado; os dois marcadores ficam de fora. */
    @Test fun regraDoTalvezNoServidor() {
        var gasto = GastosDia(diaId = UUID.randomUUID(), valor = BigDecimal.ONE, titulo = "x", categoria = Categoria.ALIMENTACAO)
        assertFalse(gasto.podeTerSidoCriadoNoServidor) // nunca enviado

        gasto = gasto.copy(tentativas = 1)
        assertTrue(gasto.podeTerSidoCriadoNoServidor) // POST tentado

        gasto = gasto.copy(tentativas = 0, syncStatusRaw = SyncStatus.FAILED.valor, syncError = "timeout")
        assertTrue(gasto.podeTerSidoCriadoNoServidor) // falhou

        gasto = gasto.copy(tentativas = 0, syncStatusRaw = SyncStatus.PENDING.valor, syncError = "timeout")
        assertTrue(gasto.podeTerSidoCriadoNoServidor) // erro registrado

        gasto = gasto.copy(tentativas = 0, syncStatusRaw = SyncStatus.FAILED.valor, syncError = null)
        assertTrue(gasto.podeTerSidoCriadoNoServidor) // `failed` sozinho

        gasto = gasto.copy(syncError = SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO, tentativas = 1)
        assertFalse(gasto.podeTerSidoCriadoNoServidor) // 404 final: o pai não existe lá

        gasto = gasto.copy(syncError = SyncEngine.ERRO_ASSINATURA_NECESSARIA, tentativas = 3)
        assertFalse(gasto.podeTerSidoCriadoNoServidor) // 403 de assinatura: o client_id não existe lá
    }
}
