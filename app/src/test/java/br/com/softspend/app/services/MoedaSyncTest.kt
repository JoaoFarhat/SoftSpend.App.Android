package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.MoedaDoGasto
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.PUT_GASTO
import br.com.softspend.app.network.FakeSyncApi.PedidoDeGasto
import br.com.softspend.app.network.jsonDaAPI
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Gasto em outra moeda (decisão de 08/12; o `MoedaSyncTests` do iOS, PR #304):
 * o app envia e lê `moeda_original`, `valor_original` e `cotacao` do gasto e
 * `moeda` da viagem. Sem tela ainda — os campos entram pelo
 * [RepositorioViagens] e sobem pelo [SyncEngine] para a `FakeSyncApi`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoedaSyncTest {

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

    @After fun fechar() = cenario.close()

    // region Apoio

    private class Local(val cicloId: UUID, val diaId: UUID, val gastoId: UUID)

    /** Viagem em euros → dia → gasto de € 10 a 5,5 (R$ 55), criados sem internet. */
    private suspend fun criarViagemEmEuro(): Local {
        val ciclo = cenario.inserirCiclo(titulo = "Lisboa", valorTotal = BigDecimal("3000"), gastoTotal = BigDecimal("55"))
        cenario.alterarCiclo(ciclo.id) { it.copy(moeda = "EUR") }
        val dia = cenario.inserirDia(ciclo.id)
        val gasto = cenario.inserirGasto(dia.id, valor = BigDecimal("55"))
        cenario.alterarGasto(gasto.id) {
            it.copy(moedaOriginal = "EUR", valorOriginal = BigDecimal("10"), cotacao = BigDecimal("5.5"))
        }
        return Local(ciclo.id, dia.id, gasto.id)
    }

    /** A leitura completa do servidor: o resumo das viagens e os dias (com os gastos) da viagem. */
    private suspend fun lerDoServidor(local: Local) {
        repo.atualizar(forcar = true)
        repo.abrirViagem(local.cicloId)
    }

    private fun ultimoPut(): GastoUpdateRequest {
        val pedido = api.pedidosGasto.last()
        check(pedido is PedidoDeGasto.Editar) { "a edição não subiu por PUT: $pedido" }
        return pedido.pedido
    }

    // endregion

    // region Sobe e volta igual

    @Test fun gastoEmEuroSobeComOsTresCamposEVoltaIgual() = runTest {
        val local = criarViagemEmEuro()

        assertEquals(0, cenario.sync(forcar = true))

        // O POST levou os três campos, e a viagem, a moeda.
        val pedido = (api.pedidosGasto.first() as PedidoDeGasto.Criar).pedido
        assertEquals("EUR", pedido.moedaOriginal)
        assertValor("10", pedido.valorOriginal)
        assertValor("5.5", pedido.cotacao)
        assertEquals("EUR", api.ciclos.single().moeda)
        val remoto = api.gastos.single()
        assertEquals("EUR", remoto.moedaOriginal)
        assertValor("10", remoto.valorOriginal)
        assertValor("5.5", remoto.cotacao)

        // A leitura do servidor devolve o mesmo, e nada muda no aparelho.
        lerDoServidor(local)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertValor("55", gasto.valor)
        assertEquals("EUR", gasto.moedaOriginal)
        assertValor("10", gasto.valorOriginal)
        assertValor("5.5", gasto.cotacao)
        val ciclo = checkNotNull(cenario.ciclo(local.cicloId))
        assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
        assertEquals("EUR", ciclo.moeda)
        assertEquals(1, cenario.gastos().size)
    }

    @Test fun pedidosLevamOsCamposNoJSON() {
        val pedido = GastoCreateRequest(
            "c1", "Almoço", BigDecimal("55"), "ALIMENTACAO", 3,
            moedaOriginal = "EUR", valorOriginal = BigDecimal("10"), cotacao = BigDecimal("5.4321"),
        )
        val texto = jsonDaAPI.encodeToString(GastoCreateRequest.serializadorDaAPI, pedido)
        assertTrue(texto, texto.contains("\"moeda_original\":\"EUR\""))
        // Número JSON com as casas que tem: nada passou por `Double`.
        assertTrue(texto, texto.contains("\"valor_original\":10"))
        assertTrue(texto, texto.contains("\"cotacao\":5.4321"))

        val viagem = jsonDaAPI.encodeToString(
            CicloCreateRequest.serializer(),
            CicloCreateRequest("v1", "Lisboa", BigDecimal("3000"), BigDecimal("1000"), "01/09 - 03/09", moeda = "EUR"),
        )
        assertTrue(viagem, viagem.contains("\"moeda\":\"EUR\""))
        // Sem informar, "BRL" vai no corpo (o `jsonDaAPI` não escreve padrão: `@EncodeDefault`).
        val edicao = jsonDaAPI.encodeToString(
            CicloUpdateRequest.serializer(),
            CicloUpdateRequest("Lisboa", BigDecimal("3000"), BigDecimal("1000"), "01/09 - 03/09"),
        )
        assertTrue(edicao, edicao.contains("\"moeda\":\"BRL\""))
    }

    // endregion

    // region Editar

    @Test fun editarParaReaisMandaNuloNasTresChaves() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))
        api.limparChamadas()

        repo.editarGasto(local.gastoId, local.diaId, "Almoço", BigDecimal("60"), Categoria.ALIMENTACAO, MoedaDoGasto.Reais)
        val editado = checkNotNull(cenario.gasto(local.gastoId))
        assertNull(editado.moedaOriginal)
        assertNull(editado.valorOriginal)
        assertNull(editado.cotacao)

        assertEquals(0, cenario.sync(forcar = true))

        val pedido = ultimoPut()
        assertNull(pedido.moedaOriginal)
        assertNull(pedido.valorOriginal)
        assertNull(pedido.cotacao)
        // No corpo, as três chaves vão com `null` (chave ausente manteria a
        // cotação antiga no servidor) — o mesmo serializador do NetworkManager.
        val corpo = jsonDaAPI.parseToJsonElement(
            jsonDaAPI.encodeToString(GastoUpdateRequest.serializadorDaAPI, pedido),
        ).jsonObject
        for (chave in listOf("moeda_original", "valor_original", "cotacao")) {
            assertTrue("falta a chave $chave", chave in corpo)
            assertEquals("$chave não foi null", JsonNull, corpo[chave])
        }
        val remoto = api.gastos.single()
        assertValor("60", remoto.valor)
        assertNull(remoto.moedaOriginal)
        assertNull(remoto.valorOriginal)
        assertNull(remoto.cotacao)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(local.gastoId)?.syncStatus)
    }

    /** A tela de edição de hoje não passa moeda: o gasto em euros continua em euros, e o PUT reenvia os três. */
    @Test fun editarSemInformarMoedaMantemOsTresCamposNoPut() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))
        api.limparChamadas()

        repo.editarGasto(local.gastoId, local.diaId, "Almoço e café", BigDecimal("55"), Categoria.ALIMENTACAO)
        val editado = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals("EUR", editado.moedaOriginal)
        assertValor("10", editado.valorOriginal)
        assertValor("5.5", editado.cotacao)

        assertEquals(0, cenario.sync(forcar = true))

        val pedido = ultimoPut()
        assertEquals("Almoço e café", pedido.titulo)
        assertEquals("EUR", pedido.moedaOriginal)
        assertValor("10", pedido.valorOriginal)
        assertValor("5.5", pedido.cotacao)
        val remoto = api.gastos.single()
        assertEquals("EUR", remoto.moedaOriginal)
        assertValor("10", remoto.valorOriginal)
        assertValor("5.5", remoto.cotacao)
    }

    @Test fun editarDefinindoOutraMoedaSobeOsCamposNovos() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        repo.editarGasto(
            local.gastoId, local.diaId, "Almoço", BigDecimal("50"), Categoria.ALIMENTACAO,
            MoedaDoGasto.Definir("USD", BigDecimal("10"), BigDecimal("5")),
        )

        assertEquals(0, cenario.sync(forcar = true))

        val remoto = api.gastos.single()
        assertEquals("USD", remoto.moedaOriginal)
        assertValor("10", remoto.valorOriginal)
        assertValor("5", remoto.cotacao)
    }

    // endregion

    // region Mudança durante o envio

    @Test fun trocarACotacaoDuranteOEnvioDeixaPendente() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        // Edição que sobe por PUT; só a cotação muda no meio dele.
        cenario.editarGasto(local.gastoId) { it.copy(cotacao = BigDecimal("5.55"), valor = BigDecimal("55.5")) }
        val put1 = api.segurar(PUT_GASTO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        put1.aguardarChegada()

        cenario.editarGasto(local.gastoId) { it.copy(cotacao = BigDecimal("5.6")) }
        val put2 = api.segurar(PUT_GASTO)
        put1.liberar()
        assertTrue("a cotação trocada durante o PUT não foi enviada", put2.chegouAntes(tarefa))

        val meio = checkNotNull(cenario.gasto(local.gastoId))
        esperarPendenteSemBackoff(meio.estadoSync)
        assertValor("5.6", meio.cotacao)
        assertValor("5.55", api.gastos.single().cotacao)

        put2.liberar()
        assertEquals(0, tarefa.await())
        assertValor("5.6", api.gastos.single().cotacao)
        assertEquals(SyncStatus.SYNCED, cenario.gasto(local.gastoId)?.syncStatus)
    }

    @Test fun trocarAMoedaDaViagemDuranteOEnvioDeixaPendente() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        cenario.editarCiclo(local.cicloId) { it.copy(titulo = "Lisboa e Porto") }
        val put1 = api.segurar(PUT_CICLO)
        val tarefa = with(cenario) { iniciarSync(forcar = true) }
        put1.aguardarChegada()

        cenario.editarCiclo(local.cicloId) { it.copy(moeda = "USD") }
        val put2 = api.segurar(PUT_CICLO)
        put1.liberar()
        assertTrue("a moeda trocada durante o PUT não foi enviada", put2.chegouAntes(tarefa))

        val meio = checkNotNull(cenario.ciclo(local.cicloId))
        esperarPendenteSemBackoff(meio.estadoSync)
        assertEquals("USD", meio.moeda)
        assertEquals("EUR", api.ciclos.single().moeda)

        put2.liberar()
        assertEquals(0, tarefa.await())
        assertEquals("USD", api.ciclos.single().moeda)
        assertEquals(SyncStatus.SYNCED, cenario.ciclo(local.cicloId)?.syncStatus)
    }

    // endregion

    // region Leitura do servidor

    @Test fun leituraDoServidorNaoTrocaACotacaoComAlteracaoLocal() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true)) // o servidor fica a 5,5 e em euros

        cenario.editarGasto(local.gastoId) { it.copy(cotacao = BigDecimal("5.6")) }
        cenario.editarCiclo(local.cicloId) { it.copy(moeda = "USD") }

        lerDoServidor(local)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertValor("5.6", gasto.cotacao)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        val ciclo = checkNotNull(cenario.ciclo(local.cicloId))
        assertEquals("USD", ciclo.moeda)
        assertEquals(SyncStatus.PENDING, ciclo.syncStatus)
    }

    /** Sem alteração local, a cotação e a moeda do servidor (editadas em outro aparelho) entram. */
    @Test fun leituraDoServidorTrocaACotacaoSemAlteracaoLocal() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        listas.ajustarGasto = { it.copy(cotacao = BigDecimal("5.7")) }
        listas.ajustarCiclo = { it.copy(moeda = "USD") }
        lerDoServidor(local)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertValor("5.7", gasto.cotacao)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals("USD", cenario.ciclo(local.cicloId)?.moeda)
    }

    // endregion

    // region Entrada pelo repositório

    @Test fun criarGastoEViagemRecebemOsCamposPorParametro() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        repo.criarGasto(
            local.diaId, "Museu", BigDecimal("110"), Categoria.LAZER,
            moedaOriginal = "EUR", valorOriginal = BigDecimal("20"), cotacao = BigDecimal("5.5"),
        )
        repo.criarGasto(local.diaId, "Café", BigDecimal("8"), Categoria.ALIMENTACAO)

        val gastos = cenario.gastos()
        val museu = gastos.single { it.titulo == "Museu" }
        assertEquals("EUR", museu.moedaOriginal)
        assertValor("20", museu.valorOriginal)
        assertValor("5.5", museu.cotacao)
        val cafe = gastos.single { it.titulo == "Café" }
        assertNull(cafe.moedaOriginal)
        assertNull(cafe.valorOriginal)
        assertNull(cafe.cotacao)

        val hoje = cenario.hoje()
        repo.criarViagem("Nova York", hoje, hoje.plusDays(2), BigDecimal("900"), moeda = "USD")
        repo.criarViagem("Recife", hoje, hoje.plusDays(2), BigDecimal("300"))
        val ciclos = cenario.ciclos()
        assertEquals("USD", ciclos.single { it.titulo == "Nova York" }.moeda)
        assertEquals("BRL", ciclos.single { it.titulo == "Recife" }.moeda)

        // Os gastos novos sobem com os campos (ou com os três nulos).
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals("EUR", api.gastos.single { it.titulo == "Museu" }.moedaOriginal)
        assertNull(api.gastos.single { it.titulo == "Café" }.cotacao)
        assertEquals("USD", api.ciclos.single { it.titulo == "Nova York" }.moeda)
    }

    /** A tela de edição de hoje não conhece moeda: sem o parâmetro, a moeda da viagem fica como está. */
    @Test fun editarViagemSemMoedaMantemAMoeda() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))
        val hoje = cenario.hoje()

        repo.editarViagem(local.cicloId, "Lisboa e Porto", hoje, hoje, BigDecimal("3000"))
        assertEquals("EUR", cenario.ciclo(local.cicloId)?.moeda)

        repo.editarViagem(local.cicloId, "Lisboa e Porto", hoje, hoje, BigDecimal("3000"), moeda = "USD")
        assertEquals("USD", cenario.ciclo(local.cicloId)?.moeda)
        assertEquals(0, cenario.sync(forcar = true))
        assertEquals("USD", api.ciclos.single().moeda)
    }

    // endregion

    // region Servidor sem os campos

    @Test fun respostaSemOsCamposNaoQuebra() {
        val gasto = jsonDaAPI.decodeFromString(
            GastosDiaResponse.serializer(),
            """{"id": 1, "client_id": "c1", "dia_id": 3, "valor": 25.5, "titulo": "Almoço",
               "categoria": "ALIMENTACAO", "comprovante_url": null}""",
        )
        assertValor("25.5", gasto.valor)
        assertNull(gasto.moedaOriginal)
        assertNull(gasto.valorOriginal)
        assertNull(gasto.cotacao)

        val ciclo = jsonDaAPI.decodeFromString(
            CicloResponse.serializer(),
            """{"id": 7, "client_id": "v1", "valor_total": 300, "gasto_total": 0,
               "periodo": "01/09 - 03/09", "diaria": 100, "titulo": "Recife"}""",
        )
        assertNull(ciclo.moeda)
        assertEquals("BRL", ciclo.moedaOuPadrao)
    }

    /**
     * A cotação vem como texto (o `Decimal` do servidor); o valor original,
     * como número ou texto. Texto ilegível ou tipo errado vira `null`, sem
     * derrubar a lista.
     */
    @Test fun cotacaoEmTextoELidaEIlegivelViraNulo() {
        val emTexto = jsonDaAPI.decodeFromString(
            GastosDiaResponse.serializer(),
            """{"id": 1, "client_id": "c1", "dia_id": 3, "valor": 55.0, "titulo": "Almoço",
               "categoria": "ALIMENTACAO", "comprovante_url": null,
               "moeda_original": "EUR", "valor_original": "10.00", "cotacao": "5.432100"}""",
        )
        assertEquals("EUR", emTexto.moedaOriginal)
        assertEquals(BigDecimal("10.00"), emTexto.valorOriginal) // mesma escala: nada passou por Double
        assertEquals(BigDecimal("5.432100"), emTexto.cotacao)

        val lista = jsonDaAPI.decodeFromString(
            ListSerializer(GastosDiaResponse.serializer()),
            """[
              {"id": 1, "valor": 55, "titulo": "Almoço", "categoria": "ALIMENTACAO",
               "moeda_original": null, "valor_original": 10, "cotacao": "x"},
              {"id": 2, "valor": 8, "titulo": "Café", "categoria": "ALIMENTACAO",
               "moeda_original": 978, "valor_original": {"a": 1}, "cotacao": [1]},
              {"id": 3, "valor": 9, "titulo": "Água", "categoria": "ALIMENTACAO",
               "moeda_original": "USD", "valor_original": null, "cotacao": 5.1}
            ]""",
        )
        assertEquals(3, lista.size)
        assertValor("10", lista[0].valorOriginal)
        assertNull(lista[0].cotacao)
        assertNull(lista[0].moedaOriginal)
        assertNull(lista[1].moedaOriginal)
        assertNull(lista[1].valorOriginal)
        assertNull(lista[1].cotacao)
        assertEquals("USD", lista[2].moedaOriginal)
        assertNull(lista[2].valorOriginal)
        assertEquals(BigDecimal("5.1"), lista[2].cotacao)

        val viagem = jsonDaAPI.decodeFromString(
            CicloResponse.serializer(),
            """{"id": 7, "valor_total": 1, "gasto_total": 0, "periodo": "p", "diaria": 1, "titulo": "t", "moeda": 986}""",
        )
        assertEquals("BRL", viagem.moedaOuPadrao)
    }

    /**
     * Servidor antigo, que não manda os campos: a lista lê normalmente, o
     * gasto sem alteração local volta a reais e a viagem a "BRL" (como o iOS).
     */
    @Test fun leituraSemOsCamposNaoQuebraAListaEVoltaAReais() = runTest {
        val local = criarViagemEmEuro()
        assertEquals(0, cenario.sync(forcar = true))

        listas.ajustarGasto = { it.copy(moedaOriginal = null, valorOriginal = null, cotacao = null) }
        listas.ajustarCiclo = { it.copy(moeda = null) }
        lerDoServidor(local)

        val gasto = checkNotNull(cenario.gasto(local.gastoId))
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertNull(gasto.moedaOriginal)
        assertNull(gasto.valorOriginal)
        assertNull(gasto.cotacao)
        assertEquals("BRL", cenario.ciclo(local.cicloId)?.moeda)
        assertEquals(1, cenario.gastos().size)
    }

    // endregion
}
