package br.com.softspend.app.services

import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_DIA
import br.com.softspend.app.network.FakeSyncApi.Endpoint.GET_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Viagem compartilhada no aparelho (docs/viagem-compartilhada-android.md):
 * a leitura traz `papel`, `membros` e `lancadoPor`; o motor nunca manda o que
 * só o dono faz quando a conta é convidada; o 403 "só o dono" desfaz a edição
 * sem backoff; o 404 de convidado (confirmado) tira a viagem do aparelho com a
 * frase e a contagem; o mesmo 404 na viagem do dono segue como sempre.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViagemCompartilhadaSyncTest {

    private val cenario = CenarioDeSync()
    private val api = cenario.api
    private val listas = ListasDoServidorFalso(api)
    private val avisos = AvisosDaViagem()
    private val repo = RepositorioViagens(
        banco = cenario.banco,
        api = listas,
        usuarioAtual = { cenario.usuario.id },
        estaConectado = { true },
        semEspaco = { false },
        relogio = cenario.relogio,
        avisos = avisos,
    )
    private val engine = SyncEngine(
        banco = cenario.banco,
        api = api,
        relogio = cenario.relogio,
        usuarioAtual = { cenario.usuario.id },
        sorteio = semSorteio,
        registrar = { cenario.registros.add(it) },
        avisos = avisos,
        relerViagem = { repo.relerViagem(it) },
    )
    private val eu = cenario.userId

    @After fun fechar() = cenario.close()

    private suspend fun sync(): Int = engine.sync(eu, forcar = true)

    private val membrosDoServidor = listOf(
        MembroResponse("dono-1", "ana", PapelNaViagem.DONO),
        MembroResponse(eu, "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z")),
    )

    /** Viagem da conta "dono-1" em que a do teste é convidada: dois dias, um gasto de cada conta no primeiro. */
    private fun viagemCompartilhadaNoServidor(): FakeSyncApi.CicloRemoto {
        val ciclo = api.semearViagem(titulo = "Lisboa", papel = PapelNaViagem.CONVIDADO, membros = membrosDoServidor)
        val dia1 = api.semearDia(ciclo.id, LocalDate.of(2026, 9, 1))
        api.semearDia(ciclo.id, LocalDate.of(2026, 9, 2))
        api.semearGasto(dia1.id, BigDecimal("40"), "Jantar", lancadoPor = "dono-1")
        api.semearGasto(dia1.id, BigDecimal("15"), "Café", lancadoPor = eu)
        return ciclo
    }

    /** O aparelho leu o resumo e abriu a viagem compartilhada (a viagem local). */
    private suspend fun lerViagemCompartilhada(): CicloSoftex {
        val remoto = viagemCompartilhadaNoServidor()
        repo.atualizar(forcar = true)
        val local = checkNotNull(cenario.banco.cicloDao().buscarPorBackendId(remoto.id, eu))
        repo.abrirViagem(local.id)
        api.limparChamadas()
        return checkNotNull(cenario.ciclo(local.id))
    }

    private suspend fun gastoLocal(titulo: String): GastosDia = cenario.gastos().single { it.titulo == titulo }

    // region Leitura

    @Test fun viagemDeConvidadoEntraComOsGastosDosDoisEQuemLancou() = runTest {
        val ciclo = lerViagemCompartilhada()

        assertEquals(PapelNaViagem.CONVIDADO, ciclo.papel)
        assertTrue(ciclo.ehConvidado)
        assertEquals(
            listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO, null),
                MembroDaViagem(eu, "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z")),
            ),
            ciclo.membros,
        )
        assertEquals("dono-1", gastoLocal("Jantar").lancadoPor)
        assertEquals(eu, gastoLocal("Café").lancadoPor)
        assertTrue(cenario.gastos().all { it.syncStatus == SyncStatus.SYNCED })

        // A tela recebe o mesmo pela `Viagem`.
        val viagem = checkNotNull(repo.observarViagem(ciclo.id).first())
        assertTrue(viagem.ehConvidado)
        assertEquals(2, viagem.membros.size)
        assertEquals(setOf("dono-1", eu), viagem.dias.flatMap { it.gastos }.map { it.lancadoPor }.toSet())
        assertValor("55", viagem.gastoTotal)
    }

    @Test fun respostaSemPapelViraDonoESemMembros() = runTest {
        val remoto = api.semearViagem(titulo = "Recife") // servidor antigo: sem `papel` nem `membros`
        repo.atualizar(forcar = true)

        val local = checkNotNull(cenario.banco.cicloDao().buscarPorBackendId(remoto.id, eu))
        assertEquals(PapelNaViagem.DONO, local.papel)
        assertFalse(local.ehConvidado)
        assertTrue(local.membros.isEmpty())
    }

    @Test fun respostaSemMembrosNaoApagaOsQueOAparelhoJaSabe() = runTest {
        val ciclo = lerViagemCompartilhada()
        listas.ajustarCiclo = { it.copy(membros = null) }

        repo.atualizar(forcar = true)

        assertEquals(2, checkNotNull(cenario.ciclo(ciclo.id)).membros.size)
    }

    @Test fun gastoLancadoPeloConvidadoGuardaQuemLancou() = runTest {
        val ciclo = lerViagemCompartilhada()
        val dia = cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).first { it.data == LocalDate.of(2026, 9, 2) }
        api.contaQueLanca = eu
        val novo = cenario.inserirGasto(dia.id, valor = BigDecimal("8"), titulo = "Metrô")

        assertEquals(0, sync())

        assertEquals(eu, checkNotNull(cenario.gasto(novo.id)).lancadoPor)
        assertTrue(POST_GASTO in api.chamadas)
    }

    // endregion

    // region O que só o dono faz nunca sai do convidado

    @Test fun putDaViagemEDiasNuncaSaemParaConvidado() = runTest {
        val ciclo = lerViagemCompartilhada()
        val dias = cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).sortedBy { it.data }
        // Alterações que a tela não deixa fazer, gravadas direto no banco.
        cenario.editarCiclo(ciclo.id) { it.copy(titulo = "Porto") }
        val diaNovo = cenario.inserirDia(ciclo.id, data = LocalDate.of(2026, 9, 3))
        cenario.apagarDiaComGastos(dias[1].id)

        assertEquals(0, sync())

        for (rota in listOf(PUT_CICLO, DELETE_CICLO, POST_DIAS_LOTE, DELETE_DIA)) {
            assertFalse("$rota não pode sair do convidado", rota in api.chamadas)
        }
        // Desfeito e relido: a viagem e os dias são os do servidor, sem erro nem backoff.
        val depois = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals("Lisboa", depois.titulo)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertNull(depois.proximaTentativaEm)
        assertNull(depois.syncError)
        assertNull(cenario.dia(diaNovo.id))
        val restaurado = checkNotNull(cenario.dia(dias[1].id))
        assertNull(restaurado.deletadoEm)
        assertEquals(SyncStatus.SYNCED, restaurado.syncStatus)
        assertEquals(listOf(AvisoDaViagem.SemPermissao), avisos.pendentes.value)
        assertEquals("Só quem criou a viagem pode fazer isso.", avisos.pendentes.value.single().texto)
    }

    @Test fun exclusaoDaViagemDeConvidadoNaoSobeEVolta() = runTest {
        val ciclo = lerViagemCompartilhada()
        cenario.alterarCiclo(ciclo.id) { it.copy(deletadoEm = cenario.agora, syncStatusRaw = SyncStatus.PENDING.valor) }

        sync()

        assertFalse(DELETE_CICLO in api.chamadas)
        val depois = checkNotNull(cenario.ciclo(ciclo.id))
        assertNull(depois.deletadoEm)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(1, api.ciclos.size)
    }

    @Test fun repositorioRecusaEditarOuApagarViagemDeConvidado() = runTest {
        val ciclo = lerViagemCompartilhada()

        try {
            repo.editarViagem(ciclo.id, "Porto", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 5), BigDecimal("500"))
            fail("devia recusar")
        } catch (e: SemPermissaoNaViagem) {
            assertEquals("Só quem criou a viagem pode fazer isso.", e.message)
        }
        try {
            repo.apagarViagem(ciclo.id)
            fail("devia recusar")
        } catch (e: SemPermissaoNaViagem) {
            // nada gravado
        }

        val depois = checkNotNull(cenario.ciclo(ciclo.id))
        assertEquals("Lisboa", depois.titulo)
        assertNull(depois.deletadoEm)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(2, cenario.dias().size)
    }

    // endregion

    // region 403 "só o dono"

    @Test fun semPermissaoDesfazAEdicaoSemBackoff() = runTest {
        val ciclo = lerViagemCompartilhada()
        val jantar = gastoLocal("Jantar")
        cenario.editarGasto(jantar.id) { it.copy(titulo = "Jantar caro", valor = BigDecimal("90")) }
        api.falhar(PUT_GASTO, FakeSyncApi.soODono())

        assertEquals(0, sync())

        val depois = checkNotNull(cenario.gasto(jantar.id))
        // Desfeito e relido do servidor, sem falha e sem backoff.
        assertEquals("Jantar", depois.titulo)
        assertValor("40", depois.valor)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertNull(depois.proximaTentativaEm)
        assertNull(depois.syncError)
        assertEquals(listOf(AvisoDaViagem.SemPermissao), avisos.pendentes.value)
        assertTrue(checkNotNull(cenario.ciclo(ciclo.id)).ehConvidado)

        // A próxima rodada não repete o PUT.
        api.limparChamadas()
        sync()
        assertFalse(PUT_GASTO in api.chamadas)
    }

    @Test fun semPermissaoNaExclusaoDoGastoTrazOGastoDeVolta() = runTest {
        val ciclo = lerViagemCompartilhada()
        val jantar = gastoLocal("Jantar")
        cenario.editarGasto(jantar.id) { it.copy(deletadoEm = cenario.agora) }
        cenario.somarAoTotal(ciclo.id, BigDecimal("-40"))
        api.falhar(FakeSyncApi.Endpoint.DELETE_GASTO, FakeSyncApi.soODono())

        sync()

        val depois = checkNotNull(cenario.gasto(jantar.id))
        assertNull(depois.deletadoEm)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(0, depois.tentativas)
        assertValor("55", checkNotNull(cenario.ciclo(ciclo.id)).gastoTotal)
        assertEquals(listOf(AvisoDaViagem.SemPermissao), avisos.pendentes.value)
    }

    @Test fun mesmo403NaViagemDoDonoSegueComoFalha() = runTest {
        cenario.criarViagemOffline()
        assertEquals(0, sync())
        val gasto = cenario.gastos().single()
        cenario.editarGasto(gasto.id) { it.copy(titulo = "Outro") }
        api.falhar(PUT_GASTO, FakeSyncApi.soODono())

        sync()

        val depois = checkNotNull(cenario.gasto(gasto.id))
        assertEquals("Outro", depois.titulo)
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(1, depois.tentativas)
        assertNotNull(depois.proximaTentativaEm)
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    // endregion

    // region 404: a conta não participa mais

    @Test fun naoEncontradoDeConvidadoDescartaAViagemComAFraseEAContagem() = runTest {
        val ciclo = lerViagemCompartilhada()
        val dia = cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).first()
        cenario.inserirGasto(dia.id, valor = BigDecimal("12"), titulo = "Táxi")
        cenario.inserirGasto(dia.id, valor = BigDecimal("7"), titulo = "Água")
        api.tirarAcesso(api.ciclos.single().id)

        assertEquals(0, sync())

        assertNull(cenario.ciclo(ciclo.id))
        assertTrue(cenario.dias().isEmpty())
        assertTrue(cenario.gastos().isEmpty())
        // Um POST só: o segundo gasto saiu junto com a viagem.
        assertEquals(1, api.chamadas.count { it == POST_GASTO })
        assertEquals(1, api.chamadas.count { it == GET_CICLO })
        val aviso = avisos.pendentes.value.single() as AvisoDaViagem.SaiuDaViagem
        assertEquals(ciclo.id, aviso.cicloId)
        assertEquals(2, aviso.gastosNaoEnviados)
        assertEquals(
            "Você não participa mais desta viagem. 2 gastos que ainda não tinham sido enviados foram descartados.",
            aviso.texto,
        )

        // Mostrado uma vez: sai da fila.
        avisos.mostrado(aviso)
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    /**
     * A conferência do 404 falhou (rede ou 5xx): não dá para saber se a conta
     * saiu. Nada é descartado; o gasto entra no backoff como falha comum e a
     * próxima rodada confere de novo.
     */
    @Test fun conferenciaQueFalhaNaoDescartaETentaDeNovoDepois() = runTest {
        for (erro in listOf(FakeSyncApi.erroSimulado(), java.io.IOException("sem rede"))) {
            val ciclo = lerViagemCompartilhada()
            val dia = cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).first()
            val taxi = cenario.inserirGasto(dia.id, valor = BigDecimal("12"), titulo = "Táxi")
            val remoto = checkNotNull(ciclo.backendId)
            api.tirarAcesso(remoto)
            api.falhar(GET_CICLO, erro)

            sync()

            // Nada saiu: a viagem, os dias e o gasto novo continuam no aparelho.
            assertNotNull(cenario.ciclo(ciclo.id))
            assertEquals(2, cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).size)
            val depois = checkNotNull(cenario.gasto(taxi.id))
            assertEquals(SyncStatus.FAILED, depois.syncStatus)
            assertEquals(1, depois.tentativas)
            assertNotNull(depois.proximaTentativaEm)
            assertEquals(PoliticaDeReenvio.mensagem(erro), depois.syncError)
            assertTrue(avisos.pendentes.value.isEmpty())

            // A conferência volta a responder (404): agora sim a viagem sai, com o aviso.
            api.pararDeFalhar(GET_CICLO)
            sync()
            assertNull(cenario.ciclo(ciclo.id))
            val aviso = avisos.pendentes.value.single() as AvisoDaViagem.SaiuDaViagem
            assertEquals(1, aviso.gastosNaoEnviados)
            avisos.mostrado(aviso)
            api.limparChamadas()
        }
    }

    @Test fun naoEncontradoDoGastoComAContaAindaNaViagemSegueComoODono() = runTest {
        val ciclo = lerViagemCompartilhada()
        val jantar = gastoLocal("Jantar")
        // A dona apagou o gasto no servidor; a convidada o editou no aparelho.
        api.deleteGasto(checkNotNull(jantar.backendId))
        api.limparChamadas()
        cenario.editarGasto(jantar.id) { it.copy(titulo = "Jantar caro") }

        sync()

        assertNotNull(cenario.ciclo(ciclo.id))
        assertEquals(1, api.chamadas.count { it == GET_CICLO })
        val depois = checkNotNull(cenario.gasto(jantar.id))
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(SyncEngine.ERRO_GASTO_NAO_ENCONTRADO, depois.syncError)
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    @Test fun mesmoNaoEncontradoNaViagemDoDonoNaoMuda() = runTest {
        val ciclo = cenario.criarViagemOffline(comGasto = false)
        assertEquals(0, sync())
        val dia = cenario.dias().single()
        val gasto = cenario.inserirGasto(dia.id)
        api.falhar(POST_GASTO, FakeSyncApi.naoEncontrado())

        sync()

        // A regra de sempre: o 404 do POST descarta só o gasto; a viagem fica e ninguém confere nada.
        assertNotNull(cenario.ciclo(ciclo.id))
        assertNotNull(cenario.dia(dia.id))
        assertNull(cenario.gasto(gasto.id))
        assertFalse(GET_CICLO in api.chamadas)
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    @Test fun releituraDeViagemDeConvidadoQueSumiuTiraDoAparelho() = runTest {
        val ciclo = lerViagemCompartilhada()
        val dia = cenario.banco.diaDao().listarDaViagem(ciclo.id, eu).first()
        cenario.inserirGasto(dia.id, titulo = "Táxi")
        api.tirarAcesso(api.ciclos.single().id)

        repo.relerViagem(ciclo.id)

        assertNull(cenario.ciclo(ciclo.id))
        assertEquals(
            listOf(AvisoDaViagem.SaiuDaViagem(ciclo.id, "Lisboa", 1)),
            avisos.pendentes.value,
        )
        assertEquals(
            "Você não participa mais desta viagem. 1 gasto que ainda não tinha sido enviado foi descartado.",
            avisos.pendentes.value.single().texto,
        )
    }

    @Test fun releituraDeViagemDoDonoQueONaoAchaNaoApagaNada() = runTest {
        val ciclo = cenario.criarViagemOffline()
        assertEquals(0, sync())
        // A viagem sumiu do servidor (outro aparelho): a leitura não a tira daqui.
        api.tirarAcesso(checkNotNull(cenario.ciclo(ciclo.id)).backendId!!)

        repo.relerViagem(ciclo.id)

        assertNotNull(cenario.ciclo(ciclo.id))
        assertEquals(1, cenario.gastos().size)
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    // endregion

    @Test fun avisoIgualNaoEntraDuasVezes() {
        val fila = AvisosDaViagem()
        fila.publicar(AvisoDaViagem.SemPermissao)
        fila.publicar(AvisoDaViagem.SemPermissao)
        val saida = AvisoDaViagem.SaiuDaViagem(UUID.randomUUID(), "Lisboa", 0)
        fila.publicar(saida)

        assertEquals(listOf(AvisoDaViagem.SemPermissao, saida), fila.pendentes.value)
        assertEquals("Você não participa mais desta viagem.", saida.texto)
        fila.mostrado(AvisoDaViagem.SemPermissao)
        assertEquals(listOf(saida), fila.pendentes.value)
    }
}
