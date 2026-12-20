package br.com.softspend.app.services

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeListasAPI
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A arrumação de viagens duplicadas do `deduplicarCiclosLocais` (o
 * `CiclosDuplicadosTests` do iOS): a cópia com alteração local ainda não
 * enviada fica; sem nenhuma alterada, ou com mais de uma, fica a mais antiga.
 * Room em memória pelo `BancoDeTeste` (via [CenarioDeSync]) e a [FakeListasAPI].
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ViagensDuplicadasTest {

    private class Cenario : AutoCloseable {
        val s = CenarioDeSync()
        val api = FakeListasAPI()
        val repo = RepositorioViagens(
            banco = s.banco,
            api = api,
            usuarioAtual = { s.usuario.id },
            estaConectado = { true },
            semEspaco = { false },
            relogio = s.relogio,
        )

        override fun close() = s.close()
    }

    private lateinit var c: Cenario
    @After fun fechar() { if (::c.isInitialized) c.close() }

    /** `inserirCiclo` sobe o `criadoEm` de segundo em segundo: a primeira cópia montada é a mais antiga. */
    private suspend fun ciclo(
        backendId: Long?,
        clientId: String = UUID.randomUUID().toString(),
        status: SyncStatus = SyncStatus.SYNCED,
        titulo: String = "Viagem",
        marcadaParaApagar: Boolean = false,
    ): CicloSoftex {
        val criado = c.s.inserirCiclo(titulo = titulo)
        c.s.alterarCiclo(criado.id) {
            it.copy(
                backendId = backendId,
                clientId = clientId,
                syncStatusRaw = status.valor,
                deletadoEm = if (marcadaParaApagar) c.s.agora else null,
            )
        }
        return checkNotNull(c.s.ciclo(criado.id))
    }

    private suspend fun dia(cicloId: UUID, maisDias: Long = 0): DiaSoftex =
        c.s.inserirDia(cicloId, data = c.s.hoje(maisDias))

    private fun cicloResp(id: Long): CicloResponse = CicloResponse(
        id = id,
        valorTotal = BigDecimal("300"),
        gastoTotal = BigDecimal.ZERO,
        periodo = "01/09 - 03/09",
        diaria = BigDecimal("100"),
        titulo = "Servidor",
    )

    /** Rede ligada e a primeira página do resumo; viagens sem `backendId` não entram na varredura de sumidas. */
    private suspend fun atualizarComResposta(vararg backendIds: Long) {
        c.api.paginasDeResumo = listOf(backendIds.map(::cicloResp))
        c.repo.atualizar(forcar = true)
    }

    private suspend fun assertDiasNaViagem(cicloId: UUID, vararg dias: DiaSoftex) {
        for (dia in dias) assertEquals(cicloId, c.s.dia(dia.id)?.cicloId)
    }

    // region Duas cópias com o mesmo backendId

    @Test fun mesmoBackendIdComAlteracaoSoNaMaisNovaFicaAMaisNova() = runTest {
        c = Cenario()
        val antiga = ciclo(7, titulo = "Antiga")
        val nova = ciclo(7, status = SyncStatus.PENDING, titulo = "Título editado")
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta(7)

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(nova.id, ciclos.single().id)
        assertEquals("Título editado", ciclos.single().titulo)
        assertEquals(SyncStatus.PENDING, ciclos.single().syncStatus)
        assertDiasNaViagem(nova.id, diaDaAntiga, diaDaNova)
    }

    @Test fun mesmoBackendIdSemAlteracaoEmNenhumaFicaAMaisAntiga() = runTest {
        c = Cenario()
        val antiga = ciclo(7)
        val nova = ciclo(7)
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta(7)

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(antiga.id, ciclos.single().id)
        assertDiasNaViagem(antiga.id, diaDaAntiga, diaDaNova)
    }

    @Test fun mesmoBackendIdComAlteracaoNasDuasFicaAMaisAntiga() = runTest {
        c = Cenario()
        val antiga = ciclo(7, status = SyncStatus.PENDING)
        val nova = ciclo(7, status = SyncStatus.FAILED)
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta(7)

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(antiga.id, ciclos.single().id)
        assertDiasNaViagem(antiga.id, diaDaAntiga, diaDaNova)
    }

    // endregion

    // region Duas cópias sem backendId com o mesmo clientId

    @Test fun mesmoClientIdComAlteracaoSoNaMaisNovaFicaAMaisNova() = runTest {
        c = Cenario()
        val antiga = ciclo(null, clientId = "cliente-1", titulo = "Antiga")
        val nova = ciclo(null, clientId = "cliente-1", status = SyncStatus.PENDING, titulo = "Título editado")
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta()

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(nova.id, ciclos.single().id)
        assertEquals("Título editado", ciclos.single().titulo)
        assertEquals(SyncStatus.PENDING, ciclos.single().syncStatus)
        assertDiasNaViagem(nova.id, diaDaAntiga, diaDaNova)
    }

    @Test fun mesmoClientIdSemAlteracaoEmNenhumaFicaAMaisAntiga() = runTest {
        c = Cenario()
        val antiga = ciclo(null, clientId = "cliente-1")
        val nova = ciclo(null, clientId = "cliente-1")
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta()

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(antiga.id, ciclos.single().id)
        assertDiasNaViagem(antiga.id, diaDaAntiga, diaDaNova)
    }

    @Test fun mesmoClientIdComAlteracaoNasDuasFicaAMaisAntiga() = runTest {
        c = Cenario()
        val antiga = ciclo(null, clientId = "cliente-1", status = SyncStatus.PENDING)
        val nova = ciclo(null, clientId = "cliente-1", status = SyncStatus.FAILED)
        val diaDaAntiga = dia(antiga.id)
        val diaDaNova = dia(nova.id, 1)

        atualizarComResposta()

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(antiga.id, ciclos.single().id)
        assertDiasNaViagem(antiga.id, diaDaAntiga, diaDaNova)
    }

    // endregion

    // region Ligação das duas chaves e exclusão pendente (o restante da regra do iOS)

    @Test fun copiaSemBackendIdLigadaPeloClientIdRecebeOBackendIdDaCopiaDoServidor() = runTest {
        c = Cenario()
        val local = ciclo(null, clientId = "cliente-ligado", status = SyncStatus.PENDING)
        val doServidor = ciclo(7, clientId = "cliente-ligado")
        val diaDaLocal = dia(local.id)
        val diaDoServidor = dia(doServidor.id, 1)

        atualizarComResposta(7)

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(local.id, ciclos.single().id)
        assertEquals(7L, ciclos.single().backendId)
        assertEquals(SyncStatus.PENDING, ciclos.single().syncStatus)
        assertDiasNaViagem(local.id, diaDaLocal, diaDoServidor)
    }

    @Test fun copiaComExclusaoPendenteFicaComOsDiasDasDuas() = runTest {
        c = Cenario()
        val antiga = ciclo(7)
        val apagada = ciclo(7, status = SyncStatus.PENDING, marcadaParaApagar = true)
        val diaDaAntiga = dia(antiga.id)
        val diaDaApagada = dia(apagada.id, 1)

        atualizarComResposta(7)

        val ciclos = c.s.ciclos()
        assertEquals(1, ciclos.size)
        assertEquals(apagada.id, ciclos.single().id)
        assertNotNull(ciclos.single().deletadoEm)
        assertDiasNaViagem(apagada.id, diaDaAntiga, diaDaApagada)
    }

    // endregion
}
