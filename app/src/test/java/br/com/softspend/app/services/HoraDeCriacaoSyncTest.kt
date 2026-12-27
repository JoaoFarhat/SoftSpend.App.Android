package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.intervaloDoPeriodo
import br.com.softspend.app.network.FakeSyncApi.PedidoDeGasto
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A leitura do servidor grava a hora de criação do gasto e da viagem (o
 * `criado_em`), não a hora da leitura: `criadoEm = menor(criadoEm, servidor)`
 * ([HoraDoServidor]), inclusive na cópia com alteração local, sem mexer em
 * estado de envio, título ou valor. Os casos do iOS, com `local` 14:05.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HoraDeCriacaoSyncTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api
    private val listas = ListasDoServidorFalso(api)
    private val repo = RepositorioViagens(
        banco = cenario.banco,
        api = listas,
        usuarioAtual = { cenario.usuario.id },
        estaConectado = { true },
        semEspaco = { false },
        relogio = cenario.relogio,
    )

    private val as1342 = Instant.parse("2026-09-01T13:42:00Z")
    private val as1405 = Instant.parse("2026-09-01T14:05:00Z")
    private val as1430 = Instant.parse("2026-09-01T14:30:00Z")

    @After fun fechar() = cenario.close()

    private class Local(val cicloId: UUID, val gastoId: UUID, val gastoNoServidor: Long)

    /**
     * Viagem com um gasto já no servidor; a cópia do aparelho está com
     * `criadoEm` 14:05 (a hora de uma leitura antiga) e o servidor com [noServidor].
     */
    private suspend fun gastoSincronizadoAs1405(noServidor: Instant?): Local {
        val ciclo = cenario.inserirCiclo()
        val dia = cenario.inserirDia(ciclo.id)
        val gasto = cenario.inserirGasto(dia.id, valor = BigDecimal("25"), titulo = "Almoço")
        assertEquals(0, cenario.sync(forcar = true))
        cenario.alterarGasto(gasto.id) { it.copy(criadoEm = as1405) }
        val remoto = api.gastos.single()
        api.mudarCriadoEmNoServidor(remoto.id, noServidor)
        return Local(ciclo.id, gasto.id, remoto.id)
    }

    private suspend fun lerDoServidor(cicloId: UUID) {
        repo.atualizar(forcar = true)
        repo.abrirViagem(cicloId)
    }

    // region Gasto

    @Test fun copiaSincronizadaLidaAs1405DeGastoLancadoAs1342FicaCom1342() = runTest {
        val local = gastoSincronizadoAs1405(noServidor = as1342)

        lerDoServidor(local.cicloId)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals(as1342, gasto.criadoEm)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals("Almoço", gasto.titulo)
        assertValor("25", gasto.valor)
        assertEquals(1, cenario.gastos().size)
    }

    @Test fun servidorMaisTardeNaoMudaAHora() = runTest {
        val local = gastoSincronizadoAs1405(noServidor = as1430)

        lerDoServidor(local.cicloId)

        assertEquals(as1405, cenario.gasto(local.gastoId)?.criadoEm)
    }

    /** Servidor antigo, sem o `criado_em`: a hora do aparelho fica e a leitura segue normal. */
    @Test fun servidorSemOCampoMantemAHoraDoAparelho() = runTest {
        val local = gastoSincronizadoAs1405(noServidor = null)

        lerDoServidor(local.cicloId)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals(as1405, gasto.criadoEm)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
    }

    @Test fun copiaPendenteEditadaGanhaAHoraEOrestoFicaIntacto() = runTest {
        val local = gastoSincronizadoAs1405(noServidor = as1342)
        cenario.editarGasto(local.gastoId) { it.copy(titulo = "Jantar", valor = BigDecimal("40")) }
        val antes = checkNotNull(cenario.gasto(local.gastoId))

        lerDoServidor(local.cicloId)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals(as1342, gasto.criadoEm)
        // Só a hora mudou: a edição local segue pendente, com título e valor dela.
        assertEquals(antes.copy(criadoEm = as1342), gasto)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        assertEquals("Jantar", gasto.titulo)
        assertValor("40", gasto.valor)
        // E a edição sobe por PUT, sem o `criado_em`.
        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.pedidosGasto.single() is PedidoDeGasto.Editar)
        assertFalse(api.corposPutGasto.single().toString(), "criado_em" in api.corposPutGasto.single())
        assertEquals(as1342, cenario.gasto(local.gastoId)?.criadoEm)
    }

    /** Gasto lançado às 13:42 em outro aparelho, que chega a este pela leitura: nasce com 13:42. */
    @Test fun gastoNovoDaLeituraNasceComAHoraDoServidor() = runTest {
        val viagem = api.semearViagem()
        val dia = api.semearDia(viagem.id, LocalDate.parse("2026-09-01"))
        api.semearGasto(dia.id, BigDecimal("30"), "Táxi", criadoEm = as1342)

        repo.atualizar(forcar = true)
        val ciclo = cenario.ciclos().single()
        repo.abrirViagem(ciclo.id)

        val gasto = cenario.gastos().single()
        assertEquals(as1342, gasto.criadoEm)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
    }

    // endregion

    // region Envio

    @Test fun postDoGastoEDaViagemLevaCriadoEm() = runTest {
        val ciclo = cenario.inserirCiclo()
        val dia = cenario.inserirDia(ciclo.id)
        val gasto = cenario.inserirGasto(dia.id)
        cenario.alterarGasto(gasto.id) { it.copy(criadoEm = as1342.plusMillis(250)) }

        assertEquals(0, cenario.sync(forcar = true))

        val pedido = (api.pedidosGasto.single() as PedidoDeGasto.Criar).pedido
        assertEquals(as1342, pedido.criadoEm)
        assertEquals(as1342, api.gastos.single().criadoEm)
        assertEquals(ciclo.criadoEm.truncatedTo(ChronoUnit.SECONDS), api.ciclos.single().criadoEm)
        // O servidor devolve o segundo inteiro: a leitura não corta os milissegundos do aparelho.
        lerDoServidor(ciclo.id)
        assertEquals(as1342.plusMillis(250), cenario.gasto(gasto.id)?.criadoEm)
    }

    // endregion

    // region Viagem

    /**
     * Viagem sem dias, criada em 20/01/2025 em outro aparelho, que chega pela
     * leitura em 01/09/2026: o ano do período sai da hora do servidor (2025),
     * não da hora da leitura (que daria 2027).
     */
    @Test fun viagemSemDiasAchaOAnoPelaHoraDoServidor() = runTest {
        val criadaEm = Instant.parse("2025-01-20T12:00:00Z")
        api.semearViagem(periodo = "01/02 - 05/02", criadoEm = criadaEm)

        repo.atualizar(forcar = true)

        val ciclo = cenario.ciclos().single()
        assertEquals(criadaEm, ciclo.criadoEm)
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertEquals(
            LocalDate.parse("2025-02-01") to LocalDate.parse("2025-02-05"),
            intervaloDoPeriodo(ciclo.periodo, ciclo.criadoEm, ZoneOffset.UTC),
        )
        // Pela hora da leitura, o ano seria outro.
        assertEquals(
            LocalDate.parse("2027-02-01") to LocalDate.parse("2027-02-05"),
            intervaloDoPeriodo(ciclo.periodo, cenario.agora, ZoneOffset.UTC),
        )
    }

    @Test fun viagemPendenteGanhaAHoraSemPerderAEdicao() = runTest {
        val ciclo = cenario.inserirCiclo(titulo = "Recife")
        assertEquals(0, cenario.sync(forcar = true))
        cenario.alterarCiclo(ciclo.id) { it.copy(criadoEm = as1405) }
        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Recife e Olinda") }
        val viagemNoServidor = api.ciclos.single()
        // O servidor guarda 13:42 (outro aparelho criou a viagem antes).
        val antes = checkNotNull(cenario.ciclo(ciclo.id))
        servidorComCriadoEm(viagemNoServidor.id, as1342)

        repo.atualizar(forcar = true)

        val lida = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals(antes.copy(criadoEm = as1342), lida)
        assertEquals(SyncStatus.PENDING, lida.syncStatus)
        assertEquals("Recife e Olinda", lida.titulo)
    }

    // endregion

    private fun servidorComCriadoEm(cicloId: Long, criadoEm: Instant) {
        listas.ajustarCiclo = { if (it.id == cicloId) it.copy(criadoEm = criadoEm) else it }
    }
}
