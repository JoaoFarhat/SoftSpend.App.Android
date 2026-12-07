package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import java.math.BigDecimal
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
 * 429 do limite por minuto (docs/sync-android.md §4.4 e §8.6,
 * `LimitePorMinutoTests` do iOS): não é falha — o item fica `pending`, sem
 * contar tentativa e sem erro na tela, tenta de novo em 60 s, e nenhuma
 * chamada sai depois dele no mesmo `sync` (mesmo com `forcar`). O 429
 * `daily_ai_limit` e os outros erros seguem como falha comum.
 *
 * O `comprovanteRecusadoFicaPendingSemErro` do iOS está no `EnvioDeComprovanteTest` (fase 5a).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LimitePorMinutoTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    private suspend fun subirViagem() {
        cenario.criarViagemOffline()
        assertEquals(0, cenario.sync())
        check(api.gastos.size == 1)
        api.limparChamadas()
    }

    /** `pending`, sem erro na tela, tenta de novo daqui a 60 s do agora do sync. */
    private fun esperarAguardandoLimite(estado: EstadoSync, agora: java.time.Instant) {
        assertEquals(SyncStatus.PENDING, estado.syncStatus)
        assertNull(estado.syncError)
        assertEquals(agora.plusSeconds(60), estado.proximaTentativaEm)
    }

    /** 429 no POST do gasto: viagem e dia sobem, o gasto fica `pending` sem tentativa e sem erro. */
    @Test fun gastoRecusadoFicaPendingSemErro() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO, FakeSyncApi.limitePorMinuto())
        val agora = cenario.agora

        assertEquals(1, cenario.sync())

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        assertTrue(api.gastos.isEmpty())
        assertEquals(SyncStatus.SYNCED, cenario.ciclo().syncStatus)
        assertEquals(SyncStatus.SYNCED, cenario.dias().single().syncStatus)
        val gasto = cenario.gastos().single()
        esperarAguardandoLimite(gasto.estadoSync, agora)
        assertEquals(0, gasto.tentativas)
    }

    /** Sem o erro, o sync seguinte (61 s depois) sobe o que ficou esperando. */
    @Test fun depoisDeUmMinutoSobeTudo() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO, FakeSyncApi.limitePorMinuto())
        cenario.sync()

        api.pararDeFalhar(POST_GASTO)
        api.limparChamadas()
        cenario.relogio.avancar(61)

        assertEquals(0, cenario.sync())
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val gasto = cenario.gastos().single()
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals(api.gastos.single().id, gasto.backendId)
    }

    /** Antes dos 60 s a espera é respeitada: nenhuma chamada. */
    @Test fun antesDeUmMinutoNaoTentaDeNovo() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO, FakeSyncApi.limitePorMinuto())
        cenario.sync()

        api.pararDeFalhar(POST_GASTO)
        api.limparChamadas()
        cenario.relogio.avancar(30)
        cenario.sync()

        assertTrue(api.chamadas.isEmpty())
        assertEquals(SyncStatus.PENDING, cenario.gastos().single().syncStatus)
    }

    /** 429 logo no POST da viagem: nenhuma chamada depois dele — nem a segunda viagem, nem as etapas, nem as passadas — mesmo forçado. */
    @Test fun limiteNaViagemParaTodasAsEtapasMesmoForcado() = runTest {
        cenario.criarViagemOffline()
        cenario.criarViagemOffline()
        api.falhar(POST_CICLO, FakeSyncApi.limitePorMinuto())

        cenario.sync(forcar = true)

        assertEquals(listOf(POST_CICLO), api.chamadas)
        assertTrue(api.ciclos.isEmpty() && api.dias.isEmpty() && api.gastos.isEmpty())
        val ciclos = cenario.ciclos()
        assertEquals(2, ciclos.size)
        ciclos.forEach {
            assertEquals(SyncStatus.PENDING, it.syncStatus)
            assertEquals(0, it.tentativas)
            assertNull(it.syncError)
        }
    }

    /** O 429 `daily_ai_limit` (teto diário de IA) continua falha: tentativa contada e backoff. */
    @Test fun limiteDiarioIAContinuaFalha() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO, APIError.ServerError(APIError.CODIGO_LIMITE_DIARIO_IA, "-", 429))

        cenario.sync()

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        esperarFalhaComum()
    }

    /** Um erro solto que fala em 429 mas não é o `ServerError` da API (o `NSError` do iOS) segue a falha comum, sem frear. */
    @Test fun erroComStatusCode429ForaDaApiContinuaFalha() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO, IllegalStateException("statusCode 429"))

        cenario.sync()

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO), api.chamadas)
        esperarFalhaComum()
    }

    /** 500 continua falha com backoff. */
    @Test fun erroQuinhentosContinuaFalha() = runTest {
        cenario.criarViagemOffline()
        api.falhar(POST_GASTO)

        cenario.sync()

        esperarFalhaComum()
    }

    private suspend fun esperarFalhaComum() {
        val gasto = cenario.gastos().single()
        assertEquals(SyncStatus.FAILED, gasto.syncStatus)
        assertEquals(1, gasto.tentativas)
        assertNotNull(gasto.syncError)
        assertNotNull(gasto.proximaTentativaEm)
    }

    /** 429 no PUT da viagem: a edição fica `pending` sem tentativa e o dia novo pendente nem é enviado. */
    @Test fun edicaoDaViagemRecusadaFicaPendingSemErro() = runTest {
        subirViagem()
        val ciclo = cenario.ciclo()
        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Chapada dos Guimarães") }
        val diaNovo = cenario.inserirDia(ciclo.id, data = cenario.hoje(3))
        api.falhar(PUT_CICLO, FakeSyncApi.limitePorMinuto())
        val agora = cenario.agora

        assertEquals(2, cenario.sync(forcar = true))

        assertEquals(listOf(PUT_CICLO), api.chamadas)
        val cicloFinal = cenario.ciclo()
        esperarAguardandoLimite(cicloFinal.estadoSync, agora)
        assertEquals(0, cicloFinal.tentativas)
        // O dia pendente nem foi tentado: segue `pending`, sem hora marcada.
        val dia = checkNotNull(cenario.dia(diaNovo.id))
        assertEquals(SyncStatus.PENDING, dia.syncStatus)
        assertNull(dia.proximaTentativaEm)
        assertEquals(0, dia.tentativas)
    }

    /** 429 no DELETE: a exclusão fica `pending` sem tentativa e o freio segura o segundo item; 61 s depois as duas concluem. */
    @Test fun exclusaoRecusadaFicaPendingSemErro() = runTest {
        subirViagem()
        cenario.inserirGasto(cenario.dias().single().id, valor = BigDecimal("40"), titulo = "Jantar")
        assertEquals(0, cenario.sync())
        check(api.gastos.size == 2)
        api.limparChamadas()

        val gastos = cenario.gastos()
        for (gasto in gastos) {
            cenario.somarAoTotal(cenario.ciclo().id, gasto.valor.negate())
            cenario.editarGasto(gasto.id) { it.copy(deletadoEm = cenario.agora) }
        }
        api.falhar(DELETE_GASTO, FakeSyncApi.limitePorMinuto())
        val agora = cenario.agora

        cenario.sync(forcar = true)

        // O 429 no primeiro DELETE freia o laço: o segundo nem é tentado.
        assertEquals(listOf(DELETE_GASTO), api.chamadas)
        assertEquals(2, api.gastos.size)
        val primeiro = checkNotNull(cenario.gasto(gastos[0].id))
        esperarAguardandoLimite(primeiro.estadoSync, agora)
        assertEquals(0, primeiro.tentativas)
        assertNotNull(primeiro.deletadoEm)
        val segundo = checkNotNull(cenario.gasto(gastos[1].id))
        assertEquals(SyncStatus.PENDING, segundo.syncStatus)
        assertNotNull(segundo.deletadoEm)
        assertNull(segundo.proximaTentativaEm)

        api.pararDeFalhar(DELETE_GASTO)
        api.limparChamadas()
        cenario.relogio.avancar(61)
        cenario.sync(forcar = true)
        assertEquals(listOf(DELETE_GASTO, DELETE_GASTO), api.chamadas)
        assertTrue(api.gastos.isEmpty())
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED && it.deletadoEm != null })
    }

    /** 429 no POST de recuperação do id (T7): a exclusão espera 60 s sem falha e sem tentativa nova. */
    @Test fun recuperacaoDeIdRecusadaFicaPendingSemErro() = runTest {
        subirViagem()
        val jantar = cenario.inserirGasto(cenario.dias().single().id, valor = BigDecimal("40"), titulo = "Jantar")
        api.perderResposta(POST_GASTO)
        cenario.sync()
        check(api.gastos.size == 2)

        val perdido = checkNotNull(cenario.gasto(jantar.id))
        check(perdido.backendId == null && perdido.tentativas == 1)
        cenario.somarAoTotal(cenario.ciclo().id, perdido.valor.negate())
        cenario.editarGasto(jantar.id) { it.copy(deletadoEm = cenario.agora) }

        api.falhar(POST_GASTO, FakeSyncApi.limitePorMinuto())
        api.limparChamadas()
        val agora = cenario.agora
        cenario.sync(forcar = true)

        // A recuperação do id foi recusada: nem o DELETE acontece, e a exclusão só espera 60 s.
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val final = checkNotNull(cenario.gasto(jantar.id))
        esperarAguardandoLimite(final.estadoSync, agora)
        assertEquals(1, final.tentativas) // fica a do POST perdido; nenhuma nova
        assertNull(final.backendId)
        assertNotNull(final.deletadoEm)
        assertEquals(2, api.gastos.size)
    }
}
