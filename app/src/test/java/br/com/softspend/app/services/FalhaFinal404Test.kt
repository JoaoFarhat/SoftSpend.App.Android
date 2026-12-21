package br.com.softspend.app.services

import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.contar
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.GET_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Apagado em outro aparelho (docs/sync-android.md §4.5 e §8.6,
 * `FalhaFinal404Tests` do iOS; decisão do usuário de 12/11: descartar). 404
 * **da API** no PUT de viagem, no POST de gasto ou no POST de dia: o item
 * sai do aparelho (a viagem leva dias e gastos; no dia ou no gasto o valor sai
 * do `gastoTotal`), sem requisição a mais. No PUT de gasto um GET
 * confirma se o próprio gasto sumiu (descarta) ou se só o dia de destino sumiu
 * (falha comum). 404 sem `request_id` (rota inexistente) é falha comum com
 * backoff. Os syncs são forçados de propósito: nem o forçado reenvia um item
 * descartado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FalhaFinal404Test {

    private val cenario = CenarioDeSync()
    private val api = cenario.api

    @After fun fechar() = cenario.close()

    /** Viagem → dia → gasto (R$ 25) já no servidor, com total local 25; log de chamadas zerado. */
    private suspend fun subirViagem() {
        cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        assertEquals(0, cenario.sync(forcar = true))
        check(api.gastos.size == 1)
        api.limparChamadas()
    }

    /** Como o lançamento faz: o gasto entra pendente e o valor soma no total. */
    private suspend fun novoGasto(titulo: String, valor: String, diaId: UUID) =
        cenario.inserirGasto(diaId, valor = BigDecimal(valor), titulo = titulo).also {
            cenario.somarAoTotal(cenario.ciclo().id, BigDecimal(valor))
        }

    /** POST de gasto cujo dia foi apagado em outro aparelho: 404 e o gasto é descartado, com uma chamada só. */
    @Test fun postGasto404DescartaGasto() = runTest {
        subirViagem()
        api.deleteDia(api.dias.single().id) // outro aparelho apagou o dia (leva o "Almoço" junto)
        api.limparChamadas()

        novoGasto("Táxi", "30", cenario.dias().single().id)
        assertValor("55", cenario.ciclo().gastoTotal)

        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(POST_GASTO), api.chamadas)

        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())

        assertEquals(listOf("Almoço"), cenario.gastos().map { it.titulo })
        assertValor("25", cenario.ciclo().gastoTotal)
    }

    @Test fun putParaDiaApagadoNoServidorNaoDescartaOGasto() = runTest {
        val ciclo = cenario.criarViagemOffline(gastoTotal = BigDecimal("25"))
        val diaDestino = cenario.inserirDia(ciclo.id, data = cenario.hoje(1))
        assertEquals(0, cenario.sync())
        val gasto = cenario.gastos().single()
        val diaAntigoBackendId = checkNotNull(cenario.dia(gasto.diaId)?.backendId)
        val diaDestinoBackendId = checkNotNull(cenario.dia(diaDestino.id)?.backendId)
        api.deleteDia(diaDestinoBackendId)
        api.limparChamadas()
        cenario.editarGasto(gasto.id) { it.copy(diaId = diaDestino.id) }

        assertEquals(1, cenario.sync())

        assertEquals(listOf(PUT_GASTO, GET_GASTO), api.chamadas)
        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(1, depois.tentativas)
        assertNotNull(depois.proximaTentativaEm)
        assertValor("25", cenario.ciclo(ciclo.id)?.gastoTotal)
        assertEquals(diaAntigoBackendId, api.gastos.single().diaId)
    }

    /** PUT de gasto que já não existe no servidor: o GET confirma a ausência e o gasto é descartado. */
    @Test fun putGasto404ComGastoApagadoDescarta() = runTest {
        subirViagem()
        api.deleteGasto(api.gastos.single().id)
        api.limparChamadas()

        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço caro", valor = BigDecimal("50")) }
        cenario.somarAoTotal(cenario.ciclo().id, BigDecimal("25"))

        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(PUT_GASTO, GET_GASTO), api.chamadas)

        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())

        assertTrue(cenario.gastos().isEmpty())
        assertEquals(1, cenario.dias().size)
        assertValor("0", cenario.ciclo().gastoTotal)
    }

    /** O GET de confirmação falhou na rede: não dá para descartar; falha comum e valor intacto. */
    @Test fun putGasto404SemConfirmacaoFalhaENaoDescarta() = runTest {
        subirViagem()
        api.deleteGasto(api.gastos.single().id)
        api.falhar(GET_GASTO, FakeSyncApi.respostaPerdida())
        api.limparChamadas()

        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Almoço caro", valor = BigDecimal("50")) }
        cenario.somarAoTotal(cenario.ciclo().id, BigDecimal("25"))

        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(listOf(PUT_GASTO, GET_GASTO), api.chamadas)
        val falho = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertEquals(1, falho.tentativas)
        assertNotNull(falho.proximaTentativaEm)
        assertValor("50", cenario.ciclo().gastoTotal)
    }

    /** Editar com o PUT em voo e o PUT responder 404: o GET confirma o gasto e a última edição fica no gasto falho. */
    @Test fun editarDuranteOEnvio404MantemAUltimaEdicao() = runTest {
        subirViagem()
        api.falhar(PUT_GASTO, FakeSyncApi.naoEncontrado())
        api.limparChamadas()

        val put = api.segurar(PUT_GASTO)
        val gasto = cenario.gastos().single()
        val cicloId = cenario.ciclo().id
        cenario.editarGasto(gasto.id) { it.copy(valor = BigDecimal("40")) }
        cenario.alterarCiclo(cicloId) { it.copy(gastoTotal = BigDecimal("40")) }

        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        put.aguardarChegada()

        // Outra edição com o PUT em voo (também ajusta o total uma vez).
        cenario.alterarGasto(gasto.id) { it.copy(titulo = "Almoço caro", valor = BigDecimal("50")) }
        cenario.somarAoTotal(cicloId, BigDecimal("10"))

        put.liberar()
        assertEquals(1, tarefa.await())
        assertEquals(listOf(PUT_GASTO, GET_GASTO), api.chamadas)

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals("Almoço caro", depois.titulo)
        assertValor("50", depois.valor)
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertValor("50", cenario.ciclo().gastoTotal)
    }

    /** POST de dia cuja viagem foi apagada em outro aparelho: o dia sai com os gastos; os vivos saem do total. */
    @Test fun postDia404DescartaDiaEGastos() = runTest {
        subirViagem()
        api.deleteCiclo(api.ciclos.single().id)
        api.limparChamadas()

        // Dia novo, com um gasto vivo (R$ 40) e um já apagado (R$ 10, fora do total).
        val diaNovo = cenario.inserirDia(cenario.ciclo().id, data = cenario.hoje(1))
        novoGasto("Hotel", "40", diaNovo.id)
        val cafe = novoGasto("Café", "10", diaNovo.id)
        cenario.alterarGasto(cafe.id) { it.copy(deletadoEm = cenario.agora) }
        cenario.somarAoTotal(cenario.ciclo().id, BigDecimal("-10"))
        assertValor("65", cenario.ciclo().gastoTotal)

        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(POST_DIAS_LOTE), api.chamadas)

        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())

        val dias = cenario.dias()
        assertEquals(1, dias.size)
        assertNotNull(dias.single().backendId)
        assertEquals(listOf("Almoço"), cenario.gastos().map { it.titulo })
        assertValor("25", cenario.ciclo().gastoTotal)
    }

    /** Itens de versões anteriores com o texto de "apagado em outro aparelho" saem no começo do sync, sem requisição. */
    @Test fun itensAntigosComFalhaFinalSaoDescartados() = runTest {
        subirViagem()
        val marcar = { gasto: GastosDia ->
            gasto.copy(syncStatusRaw = SyncStatus.FAILED.valor, syncError = SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO)
        }
        // Gasto antigo num dia que continua valendo.
        val taxi = novoGasto("Táxi", "30", cenario.dias().single().id)
        cenario.alterarGasto(taxi.id, marcar)
        // Dia antigo com um gasto comum (R$ 40) e um gasto também antigo (R$ 15).
        val diaAntigo = cenario.inserirDia(cenario.ciclo().id, data = cenario.hoje(1))
        cenario.alterarDia(diaAntigo.id) {
            it.copy(syncStatusRaw = SyncStatus.FAILED.valor, syncError = SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO)
        }
        novoGasto("Hotel", "40", diaAntigo.id)
        val cafe = novoGasto("Café", "15", diaAntigo.id)
        cenario.alterarGasto(cafe.id, marcar)
        assertValor("110", cenario.ciclo().gastoTotal)

        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())

        assertEquals(1, cenario.dias().size)
        assertEquals(listOf("Almoço"), cenario.gastos().map { it.titulo })
        assertValor("25", cenario.ciclo().gastoTotal)
    }

    /** PUT da viagem apagada em outro aparelho: ela sai do aparelho com os dias e os gastos, sem reenvio. */
    @Test fun putCiclo404DescartaViagemDiasEGastos() = runTest {
        subirViagem()
        api.deleteCiclo(api.ciclos.single().id) // outro aparelho apagou a viagem
        api.limparChamadas()
        cenario.registros.clear()

        cenario.editarCiclo(cenario.ciclo().id) { it.copy(titulo = "Goiânia, GO") }

        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(PUT_CICLO), api.chamadas)
        assertTrue(cenario.registros.none { it.contains("Goiânia") })

        assertTrue(cenario.ciclos().isEmpty())
        assertEquals(0, cenario.banco.contar("ciclo"))
        assertEquals(0, cenario.banco.contar("dia"))
        assertEquals(0, cenario.banco.contar("gasto"))

        api.limparChamadas()
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.chamadas.isEmpty())
    }

    /** 404 sem `request_id` no PUT da viagem: nada é descartado (falha comum) e a edição sobe depois. */
    @Test fun putCicloRotaInexistenteNaoDescarta() = runTest {
        subirViagem()
        api.falhar(PUT_CICLO, FakeSyncApi.rotaInexistente())
        val cicloId = cenario.ciclo().id
        cenario.editarCiclo(cicloId) { it.copy(titulo = "Goiânia, GO") }

        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(listOf(PUT_CICLO), api.chamadas)
        val falha = checkNotNull(cenario.ciclo(cicloId))
        assertEquals(SyncStatus.FAILED, falha.syncStatus)
        assertEquals(1, falha.tentativas)
        assertNotNull(falha.proximaTentativaEm)
        assertEquals(1, cenario.banco.contar("ciclo"))
        assertEquals(1, cenario.banco.contar("dia"))
        assertEquals(1, cenario.banco.contar("gasto"))

        api.pararDeFalhar(PUT_CICLO)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(SyncStatus.SYNCED, checkNotNull(cenario.ciclo(cicloId)).syncStatus)
        assertEquals("Goiânia, GO", api.ciclos.single().titulo)
    }

    /** 500 não é terminal: backoff, conta como pendente e sobe quando o servidor volta. */
    @Test fun erro500SegueComBackoff() = runTest {
        subirViagem()
        api.falhar(POST_GASTO)
        val taxi = cenario.inserirGasto(cenario.dias().single().id, valor = BigDecimal("30"), titulo = "Táxi")

        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val falho = checkNotNull(cenario.gasto(taxi.id))
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertNotEquals(SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO, falho.syncError)
        assertEquals(1, falho.tentativas)
        assertNotNull(falho.proximaTentativaEm)

        api.pararDeFalhar(POST_GASTO)
        assertEquals(0, cenario.sync(forcar = true))
        val subiu = checkNotNull(cenario.gasto(taxi.id))
        assertEquals(SyncStatus.SYNCED, subiu.syncStatus)
        assertEquals(api.gastos.last().id, subiu.backendId)
    }

    /** 404 sem `request_id` no POST do gasto: nada é descartado (falha comum, valor intacto) e sobe depois. */
    @Test fun postGastoRotaInexistenteNaoDescarta() = runTest {
        subirViagem()
        api.falhar(POST_GASTO, FakeSyncApi.rotaInexistente())
        val taxi = novoGasto("Táxi", "30", cenario.dias().single().id)
        assertValor("55", cenario.ciclo().gastoTotal)

        assertEquals(1, cenario.sync(forcar = true))
        assertEquals(listOf(POST_GASTO), api.chamadas)
        val falho = checkNotNull(cenario.gasto(taxi.id))
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertEquals(1, falho.tentativas)
        assertNull(falho.backendId)
        assertValor("55", cenario.ciclo().gastoTotal)

        api.pararDeFalhar(POST_GASTO)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(2, api.gastos.size)
    }

    /** O mesmo no `POST .../dias/lote`: os dias ficam `failed`, os gastos deles continuam e nada sai do total. */
    @Test fun postDiasLoteRotaInexistenteNaoDescarta() = runTest {
        subirViagem()
        api.falhar(POST_DIAS_LOTE, FakeSyncApi.rotaInexistente())
        val diaNovo = cenario.inserirDia(cenario.ciclo().id, data = cenario.hoje(1))
        novoGasto("Hotel", "40", diaNovo.id)
        assertValor("65", cenario.ciclo().gastoTotal)

        // O gasto novo espera o backendId do dia: também conta como pendente.
        assertEquals(2, cenario.sync(forcar = true))
        assertEquals(listOf(POST_DIAS_LOTE), api.chamadas)
        val dias = cenario.dias()
        assertEquals(2, dias.size)
        val falho = dias.single { it.backendId == null }
        assertEquals(SyncStatus.FAILED, falho.syncStatus)
        assertEquals(1, falho.tentativas)
        assertEquals(setOf("Almoço", "Hotel"), cenario.gastos().map { it.titulo }.toSet())
        assertValor("65", cenario.ciclo().gastoTotal)

        api.pararDeFalhar(POST_DIAS_LOTE)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(2, api.dias.size)
    }

    /** `DELETE` de gasto com a rota inexistente: falha comum; o gasto fica marcado e o DELETE é tentado de novo. */
    @Test fun deleteGastoRotaInexistenteNaoApaga() = runTest {
        subirViagem()
        api.falhar(DELETE_GASTO, FakeSyncApi.rotaInexistente())
        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(deletadoEm = cenario.agora) }
        cenario.alterarCiclo(cenario.ciclo().id) { it.copy(gastoTotal = BigDecimal.ZERO) }

        // Item com deletadoEm não conta nos pendentes, mas também não some.
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals(listOf(DELETE_GASTO), api.chamadas)
        assertEquals(1, api.gastos.size)
        val local = checkNotNull(cenario.gasto(gasto.id))
        assertNotNull(local.deletadoEm)
        assertEquals(SyncStatus.FAILED, local.syncStatus)
        assertEquals(1, local.tentativas)

        api.pararDeFalhar(DELETE_GASTO)
        assertEquals(0, cenario.sync(forcar = true))
        assertTrue(api.gastos.isEmpty())
        val final = checkNotNull(cenario.gasto(gasto.id))
        assertEquals(SyncStatus.SYNCED, final.syncStatus)
        assertNotNull(final.deletadoEm)
    }
}
