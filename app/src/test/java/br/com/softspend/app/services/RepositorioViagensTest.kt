package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.contar
import br.com.softspend.app.models.gruposViagens
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeListasAPI
import java.math.BigDecimal
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
 * Os §8.11–8.13 de `docs/sync-android.md` (`RefreshTests`, `GastoDuplicadoTests`,
 * `ExclusaoNoServidorTests` e os totais/escritas do iOS) sobre o
 * [RepositorioViagens] real com Room em memória e a [FakeListasAPI].
 *
 * Nomes equivalentes aos testes do iOS: a alteração local vence o que veio do
 * servidor; o que sumiu do servidor só é apagado com a lista completa; e as
 * escritas locais mexem primeiro no banco e pedem o envio depois.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class RepositorioViagensTest {

    /** Banco em memória + API falsa + repositório real, como o `CenarioDeSync` dos testes do motor. */
    private class Cenario(comNotas: Boolean = false) : AutoCloseable {
        val s = CenarioDeSync()
        val api = FakeListasAPI()
        var conectado = true
        var semEspaco = false
        var bancoPassageiro = false
        var envios = 0

        /** Pasta temporária de notas (só nos testes que conferem a limpeza do comprovante). */
        val raizNotas = if (comNotas) Files.createTempDirectory("notas-test").toFile() else null
        val notas = raizNotas?.let {
            NotasCifradas(it, ComprovanteCrypto(ArmazemDeChaveEmMemoria(), registrar = {}), registrar = {})
        }

        /** Cada `Viagem` montada (id + a thread): mede a releitura e onde o mapeamento roda. */
        val viagensMapeadas = Collections.synchronizedList(mutableListOf<UUID>())
        val threadsDoMapeamento = Collections.synchronizedList(mutableListOf<Thread>())
        val diaDao = DiaDaoContador(s.banco.diaDao())
        val gastoDao = GastoDaoContador(s.banco.gastoDao())
        val repo = RepositorioViagens(
            banco = s.banco,
            api = api,
            notas = notas,
            usuarioAtual = { s.usuario.id },
            estaConectado = { conectado },
            semEspaco = { semEspaco },
            bancoPassageiro = { bancoPassageiro },
            relogio = s.relogio,
            pedirEnvio = { envios++ },
            aoMapearViagem = { id ->
                viagensMapeadas += id
                threadsDoMapeamento += Thread.currentThread()
            },
            diaDaoParaTeste = diaDao,
            gastoDaoParaTeste = gastoDao,
        )

        fun arquivosDeNota(): List<String> {
            val pasta = notas?.pasta(s.userId) ?: return emptyList()
            return pasta.list().orEmpty().toList()
        }

        override fun close() {
            s.close()
            raizNotas?.deleteRecursively()
        }
    }

    private lateinit var c: Cenario
    @After fun fechar() { if (::c.isInitialized) c.close() }

    // region Montagem: entidades locais já sincronizadas (com backendId) e respostas do servidor

    private suspend fun cicloServidor(s: CenarioDeSync, backendId: Long, clientId: String = "c-$backendId", titulo: String = "Cuiabá, MT"): CicloSoftex =
        s.inserirCiclo(titulo = titulo).also {
            s.alterarCiclo(it.id) { x -> x.copy(backendId = backendId, clientId = clientId, syncStatusRaw = SyncStatus.SYNCED.valor) }
        }

    private suspend fun diaServidor(s: CenarioDeSync, cicloId: UUID, backendId: Long, clientId: String = "d-$backendId", data: LocalDate = s.hoje()): DiaSoftex =
        s.inserirDia(cicloId, data = data).also {
            s.alterarDia(it.id) { x -> x.copy(backendId = backendId, clientId = clientId, syncStatusRaw = SyncStatus.SYNCED.valor) }
        }

    private suspend fun gastoServidor(
        s: CenarioDeSync, diaId: UUID, backendId: Long, clientId: String = "g-$backendId",
        valor: BigDecimal = BigDecimal("25"), titulo: String = "Almoço",
    ): GastosDia =
        s.inserirGasto(diaId, valor = valor, titulo = titulo).also {
            s.alterarGasto(it.id) { x -> x.copy(backendId = backendId, clientId = clientId, syncStatusRaw = SyncStatus.SYNCED.valor) }
        }

    private fun cicloResp(
        id: Long, clientId: String? = null, titulo: String = "Do servidor", gastoTotal: String = "0",
        periodo: String = "01/09 - 03/09", dias: List<DiaSoftexResponse>? = null,
    ): CicloResponse =
        CicloResponse(
            id = id, clientId = clientId, valorTotal = BigDecimal("300"), gastoTotal = BigDecimal(gastoTotal),
            periodo = periodo, diaria = BigDecimal("100"), titulo = titulo, dias = dias,
        )

    /** Resposta de servidor antigo (sem `data_local`): o `data` é a meia-noite UTC do dia. */
    private fun diaResp(id: Long, clientId: String? = null, data: LocalDate, saldo: String = "100", gastos: List<GastosDiaResponse>? = null): DiaSoftexResponse =
        DiaSoftexResponse(id = id, clientId = clientId, data = DiaDoCalendario.instanteNoFio(data), saldo = BigDecimal(saldo), gastos = gastos)

    private fun gastoResp(id: Long?, clientId: String? = null, valor: String = "25", titulo: String = "Do servidor", diaId: Long? = null): GastosDiaResponse =
        GastosDiaResponse(id = id, clientId = clientId, diaId = diaId, valor = BigDecimal(valor), titulo = titulo, categoria = "ALIMENTACAO")

    // endregion

    // region Leitura e reconexão

    @Test fun offlineNaoMarcaComoLidoETentaDeNovo() = runTest {
        c = Cenario().apply { conectado = false }
        c.repo.atualizar()
        assertTrue(c.api.chamadasResumo.isEmpty())
        assertFalse(c.repo.estadoDaLeitura.value.carregando)
        c.conectado = true
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50)))
        c.repo.atualizar()
        assertEquals(1, c.api.chamadasResumo.size)
        assertEquals(1, c.s.ciclos().size)
    }

    @Test fun leituraComErroPropagaNaoMarcaComoLidoETentaDeNovo() = runTest {
        c = Cenario()
        c.api.erroNaChamadaResumo = 1
        try {
            c.repo.atualizar()
            fail("esperava APIError.ServerError")
        } catch (e: APIError.ServerError) {
            assertEquals(500, e.statusCode)
        }
        assertFalse(c.repo.estadoDaLeitura.value.carregando)
        assertEquals(1, c.api.chamadasResumo.size)
        c.api.erroNaChamadaResumo = null
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50)))
        c.repo.atualizar()
        assertEquals(2, c.api.chamadasResumo.size)
        assertEquals(1, c.s.ciclos().size)
        assertFalse(c.repo.estadoDaLeitura.value.carregando)
    }

    @Test fun puxarParaAtualizarReleOServidor() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50)))
        c.repo.atualizar()
        c.repo.atualizar()
        assertEquals(1, c.api.chamadasResumo.size) // já lida nesta sessão não relê
        c.repo.atualizar(forcar = true)
        assertEquals(2, c.api.chamadasResumo.size)
    }

    @Test fun offlineNoCarregarMaisGuardaOTemMaisPaginas() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(
            (10L until 15L).map { cicloResp(it) },
            listOf(cicloResp(60)),
        )
        c.repo.atualizar()
        assertTrue(c.repo.estadoDaLeitura.value.temMaisPaginas)
        c.conectado = false
        c.repo.carregarMaisViagens()
        assertEquals(1, c.api.chamadasResumo.size) // sem rede não pede nada
        assertTrue(c.repo.estadoDaLeitura.value.temMaisPaginas) // e o cursor não se perde
        c.conectado = true
        c.repo.carregarMaisViagens()
        assertEquals(2, c.api.chamadasResumo.size)
        assertEquals(10L, c.api.chamadasResumo[1].first) // a página seguinte, de onde parou
    }

    @Test fun duasChamadasJuntasDeAtualizarLeemUmaVezSo() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50)))
        val portao = CompletableDeferred<Unit>()
        c.api.duranteResumo = { portao.await() }
        val primeira = async { c.repo.atualizar() }
        val segunda = async { c.repo.atualizar() }
        runCurrent() // a primeira entra na trava e para no portão; a segunda espera a trava
        portao.complete(Unit)
        primeira.await()
        segunda.await()
        assertEquals(1, c.api.chamadasResumo.size) // a segunda viu a leitura da primeira
    }

    // endregion

    // region Dias que já vêm na lista de viagens (o `CicloSoftex(from:)` do iOS)

    private val fusoDoTeste: ZoneId = ZoneId.of("America/Sao_Paulo")

    /** "10/03 - 12/03" de 2026: 3 dias e 2 gastos, como o `GET /usuario/ciclos/resumo` manda. */
    private fun viagemDeMarcoResp(): CicloResponse = cicloResp(
        70, clientId = "c-70", titulo = "Recife, PE", gastoTotal = "60", periodo = "10/03 - 12/03",
        dias = listOf(
            diaResp(700, clientId = "d-700", data = LocalDate.of(2026, 3, 10), gastos = listOf(
                gastoResp(7000, clientId = "g-7000", valor = "25", diaId = 700),
                gastoResp(7001, clientId = "g-7001", valor = "35", diaId = 700),
            )),
            diaResp(701, clientId = "d-701", data = LocalDate.of(2026, 3, 11), gastos = emptyList()),
            diaResp(702, clientId = "d-702", data = LocalDate.of(2026, 3, 12)),
        ),
    )

    @Test fun viagemNovaDaListaGravaDiasEGastosSemAbrir() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(listOf(viagemDeMarcoResp()))
        c.repo.atualizar()

        val ciclo = c.s.ciclos().single()
        val dias = c.s.dias()
        assertEquals(3, dias.size)
        assertTrue(dias.all { it.cicloId == ciclo.id && it.syncStatus == SyncStatus.SYNCED })
        assertEquals(
            listOf(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 11), LocalDate.of(2026, 3, 12)),
            dias.map { it.data }.sorted(),
        )
        val gastos = c.s.gastos()
        assertEquals(setOf(7000L, 7001L), gastos.mapNotNull { it.backendId }.toSet())
        assertTrue(gastos.all { it.syncStatus == SyncStatus.SYNCED })
        assertTrue(c.api.chamadasDias.isEmpty()) // não precisou do getDias

        // Instalado em janeiro de 2027: o `criadoEm` da viagem é dessa data, mas
        // com os dias no aparelho ela é de março de 2026 — "Anteriores".
        c.s.alterarCiclo(ciclo.id) { it.copy(criadoEm = LocalDate.of(2027, 1, 10).atStartOfDay(fusoDoTeste).toInstant()) }
        val viagem = c.repo.observarViagens().first().single()
        val grupos = gruposViagens(listOf(viagem), agora = null, hoje = LocalDate.of(2027, 1, 15), fuso = fusoDoTeste)
        assertEquals(listOf(viagem.id), grupos.anteriores.map { it.id })
        assertTrue(grupos.proximas.isEmpty())
    }

    @Test fun viagemComDiaLocalPendenteNaoMudaPelaLista() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 70)
        val local = c.s.inserirDia(ciclo.id, data = LocalDate.of(2026, 3, 10))
        c.api.paginasDeResumo = listOf(listOf(viagemDeMarcoResp()))
        c.repo.atualizar()

        assertEquals(listOf(local.id), c.s.dias().map { it.id })
        val atual = c.s.dia(local.id)!!
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
        assertNull(atual.backendId)
        assertEquals(local.clientId, atual.clientId)
        assertTrue(c.s.gastos().isEmpty())
        assertTrue(c.api.chamadasDias.isEmpty())
    }

    @Test fun listaSemDiasSegueComoHoje() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(listOf(viagemDeMarcoResp().copy(dias = null)))
        c.repo.atualizar()

        assertEquals(1, c.s.ciclos().size)
        assertTrue(c.s.dias().isEmpty())
        assertTrue(c.s.gastos().isEmpty())
    }

    @Test fun lerAListaDuasVezesNaoDuplicaDiaNemGasto() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(listOf(viagemDeMarcoResp()))
        c.repo.atualizar()
        c.repo.atualizar(forcar = true)

        assertEquals(2, c.api.chamadasResumo.size)
        assertEquals(1, c.s.ciclos().size)
        assertEquals(3, c.s.dias().size)
        assertEquals(2, c.s.gastos().size)
    }

    // endregion

    // region Abrir viagem sem dias locais: o erro não é engolido

    @Test fun abrirViagemSemRedeESemDiasLocaisPropagaErro() = runTest {
        c = Cenario().apply { conectado = false }
        val ciclo = cicloServidor(c.s, 10)
        try {
            c.repo.abrirViagem(ciclo.id)
            fail("esperava ErroLeituraDaViagem")
        } catch (e: ErroLeituraDaViagem) {
            assertEquals(AuthService.SEM_CONEXAO, e.message)
        }
    }

    @Test fun abrirViagemSemRedeComDiasLocaisFicaQuieta() = runTest {
        c = Cenario().apply { conectado = false }
        val ciclo = cicloServidor(c.s, 10)
        diaServidor(c.s, ciclo.id, 100)
        c.repo.abrirViagem(ciclo.id) // sem erro: a tela mostra o que há no aparelho
        assertTrue(c.api.chamadasDias.isEmpty())
    }

    @Test fun falhaNaLeituraDosDiasSemDiaLocalPropagaErro() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        c.api.erroNaChamadaDias = 1
        try {
            c.repo.abrirViagem(ciclo.id)
            fail("esperava ErroLeituraDaViagem")
        } catch (e: ErroLeituraDaViagem) {
            assertEquals(AuthService.SEM_CONEXAO, e.message)
        }
    }

    @Test fun falhaNaLeituraDosDiasComDiaLocalFicaQuieta() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        diaServidor(c.s, ciclo.id, 100)
        c.api.erroNaChamadaDias = 1
        c.repo.abrirViagem(ciclo.id) // offline-first: com dias na tela, a falha não interrompe
        assertNotNull(c.s.dia(c.s.dias().single().id))
    }

    @Test fun falhaNaSegundaPaginaComDiasDaPrimeiraFicaQuieta() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        // A primeira página cheia (100 dias) já salvou; a segunda falha: há o que mostrar.
        c.api.diasPorCiclo = mapOf(10L to listOf(
            (0 until 100).map { diaResp(500L + it, data = c.s.hoje(it.toLong())) },
        ))
        c.api.erroNaChamadaDias = 2
        c.repo.abrirViagem(ciclo.id)
        assertEquals(100, c.s.dias().size)
    }

    @Test fun abrirViagemSincronizadaFazConsultasEmNumeroFixo() = runTest {
        val grande = contarChamadasDaAbertura(qtdDias = 30, gastosPorDia = 5)
        val pequena = contarChamadasDaAbertura(qtdDias = 3, gastosPorDia = 2)
        assertEquals(11, grande)
        assertEquals(grande, pequena)
    }

    private suspend fun contarChamadasDaAbertura(qtdDias: Int, gastosPorDia: Int): Int {
        val cenario = Cenario()
        try {
            val ciclo = cicloServidor(cenario.s, 10)
            val respostas = (0 until qtdDias).map { i ->
                val data = cenario.s.hoje(i.toLong())
                val diaBackendId = 100L + i
                val dia = diaServidor(cenario.s, ciclo.id, diaBackendId, clientId = "d-$diaBackendId", data = data)
                val gastos = (0 until gastosPorDia).map { j ->
                    val gastoBackendId = 1_000L + i * 1_000L + j
                    gastoServidor(cenario.s, dia.id, gastoBackendId, clientId = "g-$gastoBackendId")
                    gastoResp(gastoBackendId, clientId = "g-$gastoBackendId", valor = "25", titulo = "Almoço")
                }
                diaResp(diaBackendId, clientId = "d-$diaBackendId", data = data, gastos = gastos)
            }
            cenario.api.diasPorCiclo = mapOf(10L to listOf(respostas))
            cenario.diaDao.zerar()
            cenario.gastoDao.zerar()

            cenario.repo.abrirViagem(ciclo.id)

            assertEquals(qtdDias, cenario.s.dias().size)
            assertEquals(qtdDias * gastosPorDia, cenario.s.gastos().size)
            return cenario.diaDao.totalChamadas + cenario.gastoDao.totalChamadas
        } finally {
            cenario.close()
        }
    }

    // endregion

    // region §8.11: a alteração local vence o servidor

    @Test fun edicaoDeViagemPendenteSobreviveAoRefresh() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 50)
        c.s.editarCiclo(ciclo.id) { it.copy(titulo = "Local") }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50, titulo = "Servidor")))
        c.repo.atualizar()
        val atual = c.s.ciclo(ciclo.id)!!
        assertEquals("Local", atual.titulo)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun viagemPendenteSemBackendIdSoRecebeOId() = runTest {
        c = Cenario()
        val ciclo = c.s.inserirCiclo(titulo = "Local")
        c.s.alterarCiclo(ciclo.id) { it.copy(clientId = "x1") }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50, clientId = "x1", titulo = "Servidor")))
        c.repo.atualizar()
        val atual = c.s.ciclo(ciclo.id)!!
        assertEquals(50L, atual.backendId)
        assertEquals("Local", atual.titulo)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
        assertEquals(1, c.s.banco.contar("ciclo"))
    }

    @Test fun exclusaoPendenteDeViagemNaoRevive() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 50)
        c.s.editarCiclo(ciclo.id) { it.copy(deletadoEm = c.s.agora) }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50, titulo = "Servidor")))
        c.repo.atualizar()
        val atual = c.s.ciclo(ciclo.id)!!
        assertNotNull(atual.deletadoEm)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun edicaoDeGastoPendenteSobreviveAoRefresh() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(gasto.id) { it.copy(titulo = "Local", valor = BigDecimal("30")) }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000, valor = "25", titulo = "Servidor"))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.gasto(gasto.id)!!
        assertEquals("Local", atual.titulo)
        assertValor("30", atual.valor)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun exclusaoPendenteDeGastoNaoRevive() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(gasto.id) { it.copy(deletadoEm = c.s.agora) }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000, titulo = "Servidor"))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.gasto(gasto.id)!!
        assertNotNull(atual.deletadoEm)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun gastoPendenteGravaLancadoPorSemTrocarOResto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(gasto.id) {
            it.copy(
                titulo = "Local", valor = BigDecimal("30"),
                pagoPor = QuemPagou.PROPRIO.valorServidor, pagoPorMexido = true,
            )
        }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(
                gastoResp(1000, valor = "99", titulo = "Servidor").copy(
                    pagoPor = QuemPagou.EMPRESA.valorServidor, lancadoPor = "dono-1",
                ),
            )),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.gasto(gasto.id)!!
        assertEquals("dono-1", atual.lancadoPor)
        assertEquals("Local", atual.titulo)
        assertValor("30", atual.valor)
        assertEquals(QuemPagou.PROPRIO.valorServidor, atual.pagoPor)
        assertTrue(atual.pagoPorMexido)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun gastoComExclusaoPendenteGravaLancadoPorSemTrocarOResto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(gasto.id) {
            it.copy(
                deletadoEm = c.s.agora,
                pagoPor = QuemPagou.PROPRIO.valorServidor, pagoPorMexido = true,
            )
        }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(
                gastoResp(1000, valor = "99", titulo = "Servidor").copy(
                    pagoPor = QuemPagou.EMPRESA.valorServidor, lancadoPor = "dono-1",
                ),
            )),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.gasto(gasto.id)!!
        assertEquals("dono-1", atual.lancadoPor)
        assertEquals("Almoço", atual.titulo)
        assertValor("25", atual.valor)
        assertEquals(QuemPagou.PROPRIO.valorServidor, atual.pagoPor)
        assertTrue(atual.pagoPorMexido)
        assertNotNull(atual.deletadoEm)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
    }

    @Test fun refreshComPostEmVooNaoDuplicaGasto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        // POST em voo: gasto pendente sem backendId, clientId igual ao que o servidor devolve.
        val gasto = c.s.inserirGasto(dia.id, titulo = "Local")
        c.s.alterarGasto(gasto.id) { it.copy(clientId = "g1") }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000, clientId = "g1", titulo = "Servidor"))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val unicos = c.s.gastos()
        assertEquals(1, unicos.size)
        assertEquals(1000L, unicos[0].backendId)
        assertEquals("Local", unicos[0].titulo)
        assertEquals(SyncStatus.PENDING, unicos[0].syncStatus)
    }

    @Test fun diaApagadoPendenteNaoReviveESoRecebeOId() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = c.s.inserirDia(ciclo.id)
        c.s.alterarDia(dia.id) { it.copy(clientId = "d1", deletadoEm = c.s.agora, syncStatusRaw = SyncStatus.PENDING.valor) }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, clientId = "d1", data = dia.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.dia(dia.id)!!
        assertEquals(100L, atual.backendId)
        assertNotNull(atual.deletadoEm)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
        // Nada do servidor entra num dia com exclusão pendente — nem o gasto dele.
        assertTrue(c.s.gastos().isEmpty())
    }

    @Test fun registroSincronizadoEAtualizadoPeloServidor() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, saldo = "77", gastos = listOf(gastoResp(1000, valor = "40", titulo = "Servidor"))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val atual = c.s.gasto(gasto.id)!!
        assertEquals("Servidor", atual.titulo)
        assertValor("40", atual.valor)
        assertEquals(SyncStatus.SYNCED, atual.syncStatus)
        assertValor("77", c.s.dia(dia.id)!!.saldo)
    }

    // endregion

    // region §8.11: duplicatas absorvidas

    @Test fun duplicataExistenteEhAbsorvidaESobraUmSo() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        gastoServidor(c.s, dia.id, 1000, clientId = "g-outra")
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        assertEquals(1, c.s.gastos().size)
    }

    @Test fun duplicataComEdicaoPendenteFicaAEditada() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        val editada = gastoServidor(c.s, dia.id, 1000, clientId = "g-outra")
        c.s.editarGasto(editada.id) { it.copy(titulo = "Editada") }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val unicas = c.s.gastos()
        assertEquals(listOf(editada.id), unicas.map { it.id })
        assertEquals("Editada", unicas[0].titulo)
        assertEquals(SyncStatus.PENDING, unicas[0].syncStatus)
    }

    @Test fun duplicataComExclusaoPendenteFicaAApagada() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        val apagada = gastoServidor(c.s, dia.id, 1000, clientId = "g-outra")
        c.s.editarGasto(apagada.id) { it.copy(deletadoEm = c.s.agora) }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        val unicas = c.s.gastos()
        assertEquals(listOf(apagada.id), unicas.map { it.id })
        assertNotNull(unicas[0].deletadoEm)
    }

    @Test fun duplicataSemComprovanteFicaAMaisAntiga() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val antiga = gastoServidor(c.s, dia.id, 1000) // inserir* sobe o criadoEm de 1s em 1s
        gastoServidor(c.s, dia.id, 1000, clientId = "g-outra")
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        assertEquals(listOf(antiga.id), c.s.gastos().map { it.id })
    }

    // endregion

    // region §8.12: o que sumiu do servidor só sai com a lista completa

    @Test fun gastoApagadoNoServidorSome() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = emptyList()),
        )))
        c.repo.abrirViagem(ciclo.id)
        assertTrue(c.s.gastos().isEmpty())
        assertNotNull(c.s.dia(dia.id))
    }

    @Test fun gastoComAlteracaoLocalEhPreservadoMesmoSumido() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(gasto.id) { it.copy(titulo = "Local") }
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = emptyList()),
        )))
        c.repo.abrirViagem(ciclo.id)
        assertNotNull(c.s.gasto(gasto.id))
    }

    /** Monta o gasto sincronizado, edita o valor para 40 e o deixa `failed` com o marcador do 404 do PUT. */
    private suspend fun gastoComFalhaDeNaoEncontrado(
        backendIdDia: Long = 100,
        backendIdGasto: Long = 1000,
    ): Triple<CicloSoftex, DiaSoftex, GastosDia> {
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, backendIdDia)
        val gasto = gastoServidor(c.s, dia.id, backendIdGasto)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        c.s.alterarGasto(gasto.id) {
            it.copy(
                valor = BigDecimal("40"), syncStatusRaw = SyncStatus.FAILED.valor,
                syncError = SyncEngine.ERRO_GASTO_NAO_ENCONTRADO,
            )
        }
        c.s.somarAoTotal(ciclo.id, BigDecimal("15"))
        return Triple(checkNotNull(c.s.ciclo(ciclo.id)), checkNotNull(c.s.dia(dia.id)), checkNotNull(c.s.gasto(gasto.id)))
    }

    private fun umDiaSemGastos(dia: DiaSoftex, backendIdDia: Long = 100) {
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(backendIdDia, data = dia.data, gastos = emptyList()),
        )))
    }

    @Test fun gastoComFalhaDeNaoEncontradoAusenteSaiEDescontaDoTotal() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = gastoComFalhaDeNaoEncontrado()
        umDiaSemGastos(dia)

        c.repo.abrirViagem(ciclo.id)

        assertNull(c.s.gasto(gasto.id))
        assertValor("0", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoComFalhaDeNaoEncontradoQueVeioNaListaFica() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = gastoComFalhaDeNaoEncontrado()
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia.data, gastos = listOf(gastoResp(1000))),
        )))

        c.repo.abrirViagem(ciclo.id)

        assertNotNull(c.s.gasto(gasto.id))
        assertValor("40", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoComOutraFalhaAusenteFica() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = gastoComFalhaDeNaoEncontrado()
        c.s.alterarGasto(gasto.id) { it.copy(syncError = "Outra falha") }
        umDiaSemGastos(dia)

        c.repo.abrirViagem(ciclo.id)

        assertNotNull(c.s.gasto(gasto.id))
        assertValor("40", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoEditadoDeNovoDuranteALeituraFica() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = gastoComFalhaDeNaoEncontrado()
        umDiaSemGastos(dia)
        c.api.duranteDias = {
            c.repo.editarGasto(gasto.id, dia.id, "Editado de novo", BigDecimal("60"), Categoria.ALIMENTACAO)
        }

        c.repo.abrirViagem(ciclo.id)

        val atual = c.s.gasto(gasto.id)!!
        assertEquals("Editado de novo", atual.titulo)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
        assertNull(atual.syncError)
        assertValor("60", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoComFalhaDeNaoEncontradoNaoSaiComListaIncompleta() = runTest {
        c = Cenario()
        val (ciclo, _, gasto) = gastoComFalhaDeNaoEncontrado()
        // Página cheia de 100 dias (sem o dia local) e a segunda falha: a lista não chegou inteira.
        c.api.diasPorCiclo = mapOf(10L to listOf(
            (0 until 100).map { diaResp(500L + it, data = c.s.hoje(it.toLong())) },
        ))
        c.api.erroNaChamadaDias = 2

        c.repo.abrirViagem(ciclo.id)

        assertNotNull(c.s.gasto(gasto.id))
        assertValor("40", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoMovidoDeDiaFica() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia1 = diaServidor(c.s, ciclo.id, 100)
        val dia2 = diaServidor(c.s, ciclo.id, 101, data = c.s.hoje(1))
        val gasto = gastoServidor(c.s, dia1.id, 1000)
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, data = dia1.data, gastos = emptyList()),
            diaResp(101, data = dia2.data, gastos = listOf(gastoResp(1000))),
        )))
        c.repo.abrirViagem(ciclo.id)
        assertEquals(dia2.id, c.s.gasto(gasto.id)!!.diaId)
    }

    @Test fun diaApagadoNoServidorSaiComOsGastos() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        c.api.diasPorCiclo = mapOf(10L to listOf(emptyList()))
        c.repo.abrirViagem(ciclo.id)
        assertTrue(c.s.dias().isEmpty())
        assertTrue(c.s.gastos().isEmpty()) // FK cascade
    }

    @Test fun falhaNaBuscaNaoApaga() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        c.api.erroNaChamadaDias = 1
        c.repo.abrirViagem(ciclo.id)
        assertNotNull(c.s.dia(dia.id))
        assertEquals(1, c.s.gastos().size)
    }

    @Test fun listaDeDiasIncompletaNaoApaga() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        // Página cheia de 100 dias (sem o dia local) e a segunda falha: a lista não chegou inteira.
        c.api.diasPorCiclo = mapOf(10L to listOf(
            (0 until 100).map { diaResp(500L + it, data = c.s.hoje(it.toLong())) },
        ))
        c.api.erroNaChamadaDias = 2
        c.repo.abrirViagem(ciclo.id)
        assertNotNull(c.s.dia(dia.id))
        assertEquals(1, c.s.gastos().size)
    }

    // endregion

    // region Início relê os dias da viagem dele (o `loadCiclos` do iOS, PR #343)

    /** O que o puxar do `InicioViewModel` faz: a viagem do Início já no aparelho e, juntos, a lista e os dias dela. */
    private suspend fun puxarComoOInicio() = coroutineScope {
        val viagem = c.repo.observarViagemDoInicio(flowOf(c.s.hoje())).first()
        val lista = async { c.repo.atualizar(forcar = true) }
        val dias = async { viagem?.let { c.repo.abrirViagem(it.id) } }
        lista.await()
        dias.await()
    }

    @Test fun gastoLancadoEmOutroAparelhoChegaAoInicioNoPuxar() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.api.paginasDeResumo = listOf(listOf(cicloResp(10, clientId = "c-10")))
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, clientId = "d-100", data = dia.data, gastos = listOf(gastoResp(1000, diaId = 100))),
        )))

        puxarComoOInicio()

        val viagem = c.repo.observarViagemDoInicio(flowOf(c.s.hoje())).first()
        assertEquals(ciclo.id, viagem?.id)
        assertEquals(listOf(1000L), viagem!!.dias.flatMap { it.gastos }.mapNotNull { it.backendId })
        assertEquals(1, c.api.chamadasDias.size)
    }

    @Test fun gastoApagadoEmOutroAparelhoSaiDoInicioNoPuxar() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.api.paginasDeResumo = listOf(listOf(cicloResp(10, clientId = "c-10")))
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, clientId = "d-100", data = dia.data, gastos = emptyList()),
        )))

        puxarComoOInicio()

        assertNull(c.s.gasto(gasto.id))
        val viagem = c.repo.observarViagemDoInicio(flowOf(c.s.hoje())).first()
        assertTrue(viagem!!.dias.flatMap { it.gastos }.isEmpty())
    }

    @Test fun viagemTiradaPelaListaDuranteALeituraDosDiasNaoGanhaDiaNemGasto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, clientId = "d-100", data = dia.data, gastos = listOf(gastoResp(1000, diaId = 100))),
            diaResp(101, clientId = "d-101", data = c.s.hoje(1)),
        )))
        // A página de dias chega; antes de gravar, a leitura da lista tira a viagem.
        c.api.duranteDias = { c.s.banco.cicloDao().apagar(ciclo.id, c.s.userId) }

        c.repo.abrirViagem(ciclo.id) // sem erro: não há o que mostrar de uma viagem que saiu

        assertNull(c.s.ciclo(ciclo.id))
        assertNull(c.s.dia(dia.id))
        assertTrue(c.s.banco.diaDao().listarDaViagem(ciclo.id, c.s.userId).isEmpty())
        assertTrue(c.s.banco.gastoDao().listarPorBackendIds(listOf(1000L), c.s.userId).isEmpty())
    }

    @Test fun viagemApagadaNoAparelhoDuranteALeituraDosDiasNaoGanhaDiaNemGasto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.api.diasPorCiclo = mapOf(10L to listOf(listOf(
            diaResp(100, clientId = "d-100", data = dia.data, gastos = listOf(gastoResp(1000, diaId = 100))),
            diaResp(101, clientId = "d-101", data = c.s.hoje(1)),
        )))
        c.api.duranteDias = { c.repo.apagarViagem(ciclo.id) }

        c.repo.abrirViagem(ciclo.id)

        assertNotNull(c.s.ciclo(ciclo.id)?.deletadoEm)
        assertEquals(listOf(dia.id), c.s.banco.diaDao().listarDaViagem(ciclo.id, c.s.userId).map { it.id })
        assertTrue(c.s.banco.gastoDao().listarPorBackendIds(listOf(1000L), c.s.userId).isEmpty())
    }

    // endregion

    // region §8.12 (continuação): viagens que sumiram da lista

    @Test fun viagemApagadaNoServidorSome() = runTest {
        c = Cenario()
        cicloServidor(c.s, 50)
        c.api.paginasDeResumo = listOf(listOf(cicloResp(51), cicloResp(52)))
        c.repo.atualizar()
        assertEquals(listOf(51L, 52L), c.s.ciclos().mapNotNull { it.backendId }.sorted())
    }

    @Test fun viagemComAlteracaoLocalEhPreservadaMesmoSumida() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 50)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        c.s.editarGasto(c.s.gastos().single().id) { it.copy(titulo = "Local") } // alteração de filho conta
        c.api.paginasDeResumo = listOf(listOf(cicloResp(51)))
        c.repo.atualizar()
        assertNotNull(c.s.ciclo(ciclo.id))
    }

    @Test fun viagemSomeDepoisDeVariasPaginas() = runTest {
        c = Cenario()
        cicloServidor(c.s, 50)
        c.api.paginasDeResumo = listOf(
            (10L until 15L).map { cicloResp(it) }, // página cheia de 5
            listOf(cicloResp(60)),                  // última, curta: a lista veio completa
        )
        c.repo.atualizar()
        c.repo.carregarMaisViagens()
        assertTrue(c.s.ciclos().none { it.backendId == 50L })
        assertEquals(6, c.s.ciclos().size)
    }

    @Test fun aProximaPaginaUsaOMenorIdDaAnterior() = runTest {
        c = Cenario()
        c.api.paginasDeResumo = listOf(
            (10L until 15L).map { cicloResp(it) },
            listOf(cicloResp(9)),
        )
        c.repo.atualizar()
        c.repo.carregarMaisViagens()
        assertEquals(2, c.api.chamadasResumo.size)
        assertEquals(10L, c.api.chamadasResumo[1].first)
    }

    @Test fun paginaSemLeituraIniciadaNaoApaga() = runTest {
        c = Cenario()
        cicloServidor(c.s, 50)
        c.api.paginasDeResumo = listOf(
            (10L until 15L).map { cicloResp(it) }, // página cheia: a leitura continua
            listOf(cicloResp(60)),
        )
        c.repo.atualizar()
        // A segunda página falha: a leitura morre no meio e o `antes_de` fica velho.
        c.api.erroNaChamadaResumo = 2
        try {
            c.repo.carregarMaisViagens()
            fail("esperava APIError.ServerError")
        } catch (e: APIError.ServerError) {
            assertEquals(500, e.statusCode)
        }
        assertFalse(c.repo.estadoDaLeitura.value.carregando)
        c.api.erroNaChamadaResumo = null
        // A página que chega depois não é de uma leitura íntegra: só atualiza, não apaga.
        c.repo.carregarMaisViagens()
        assertTrue(c.s.ciclos().any { it.backendId == 50L })
        assertTrue(c.s.ciclos().any { it.backendId == 60L })
    }

    @Test fun viagemSincronizadaDuranteALeituraFica() = runTest {
        c = Cenario()
        // Pendente com backendId não é candidata ao varredura; ganha o synced no meio da leitura.
        val ciclo = cicloServidor(c.s, 50)
        c.s.alterarCiclo(ciclo.id) { it.copy(syncStatusRaw = SyncStatus.PENDING.valor) }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(51)))
        c.api.duranteResumo = {
            c.s.alterarCiclo(ciclo.id) { it.copy(syncStatusRaw = SyncStatus.SYNCED.valor) }
        }
        c.repo.atualizar()
        assertNotNull(c.s.ciclo(ciclo.id))
    }

    // endregion

    // region Resposta atrasada: o GET saiu antes de uma edição que já subiu

    /** Viagem de 1 dia e 1 gasto já enviada ao servidor falso do envio; devolve os três como ficaram. */
    private suspend fun viagemEnviada(): Triple<CicloSoftex, DiaSoftex, GastosDia> {
        val ciclo = c.s.criarViagem(qtdDias = 1, gastosPorDia = 1)
        c.s.sync()
        return Triple(checkNotNull(c.s.ciclo(ciclo.id)), c.s.dias().single(), c.s.gastos().single())
    }

    /** O que o `GET /dias` respondeu antes da edição: o gasto como "A", o dia com saldo 100. */
    private fun respostaVelhaDosDias(ciclo: CicloSoftex, dia: DiaSoftex, gasto: GastosDia) {
        c.api.diasPorCiclo = mapOf(
            ciclo.backendId!! to listOf(
                listOf(
                    diaResp(
                        dia.backendId!!, clientId = dia.clientId, data = dia.data, saldo = "100",
                        gastos = listOf(gastoResp(gasto.backendId, clientId = gasto.clientId, valor = "10", titulo = "A")),
                    ),
                ),
            ),
        )
    }

    @Test fun respostaAtrasadaNaoSobrescreveGastoEditadoQueJaSubiu() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = viagemEnviada()
        respostaVelhaDosDias(ciclo, dia, gasto)
        // Durante o GET: a pessoa edita o gasto para "B" e o envio termina o PUT.
        c.api.duranteDias = {
            c.repo.editarGasto(gasto.id, dia.id, "B", BigDecimal("10"), Categoria.ALIMENTACAO)
            c.s.sync()
            assertEquals(SyncStatus.SYNCED, c.s.gasto(gasto.id)!!.syncStatus)
        }

        c.repo.abrirViagem(ciclo.id)

        val depois = c.s.gasto(gasto.id)!!
        assertEquals("B", depois.titulo)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals("B", c.s.api.gastos.single().titulo) // aparelho e servidor iguais
    }

    @Test fun respostaAtrasadaNaoSobrescreveDiaEditadoQueJaSubiu() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = viagemEnviada()
        respostaVelhaDosDias(ciclo, dia, gasto)
        c.api.duranteDias = {
            c.s.editarDia(dia.id) { it.copy(saldo = BigDecimal("77")) }
            c.s.sync()
            assertEquals(SyncStatus.SYNCED, c.s.dia(dia.id)!!.syncStatus)
        }

        c.repo.abrirViagem(ciclo.id)

        val depois = c.s.dia(dia.id)!!
        assertValor("77", depois.saldo)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        // O gasto, que não mudou no meio, recebe a resposta como sempre.
        assertEquals("A", c.s.gasto(gasto.id)!!.titulo)
    }

    @Test fun respostaAtrasadaNaoSobrescreveViagemEditadaQueJaSubiu() = runTest {
        c = Cenario()
        val (ciclo, _, _) = viagemEnviada()
        c.api.paginasDeResumo = listOf(listOf(cicloResp(ciclo.backendId!!, clientId = ciclo.clientId, titulo = "A")))
        c.api.duranteResumo = {
            c.s.editarCiclo(ciclo.id) { it.copy(titulo = "B") }
            c.s.sync()
            assertEquals(SyncStatus.SYNCED, c.s.ciclo(ciclo.id)!!.syncStatus)
        }

        c.repo.atualizar()

        val depois = c.s.ciclo(ciclo.id)!!
        assertEquals("B", depois.titulo)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals("B", c.s.api.ciclos.single().titulo)
    }

    @Test fun semEdicaoNoMeioARespostaDaRedeGravaComoSempre() = runTest {
        c = Cenario()
        val (ciclo, dia, gasto) = viagemEnviada()
        respostaVelhaDosDias(ciclo, dia, gasto)
        c.api.paginasDeResumo = listOf(listOf(cicloResp(ciclo.backendId!!, clientId = ciclo.clientId, titulo = "A")))

        c.repo.atualizar()
        c.repo.abrirViagem(ciclo.id)

        assertEquals("A", c.s.ciclo(ciclo.id)!!.titulo)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertEquals("A", c.s.gasto(gasto.id)!!.titulo)
    }

    // endregion

    // region §8.13: totais e escritas locais

    @Test fun gastoTotalDoServidorEntraSemAlteracaoLocalNaViagem() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 50)
        c.s.alterarCiclo(ciclo.id) { it.copy(gastoTotal = BigDecimal("10")) }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50, gastoTotal = "999")))
        c.repo.atualizar()
        assertValor("999", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun gastoTotalLocalVenceComAlteracaoPendenteNaViagem() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 50)
        val dia = diaServidor(c.s, ciclo.id, 100)
        gastoServidor(c.s, dia.id, 1000)
        c.s.somarAoTotal(ciclo.id, BigDecimal("10"))
        c.s.editarGasto(c.s.gastos().single().id) { it.copy(titulo = "Local") }
        c.api.paginasDeResumo = listOf(listOf(cicloResp(50, gastoTotal = "999")))
        c.repo.atualizar()
        assertValor("10", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun lancarGastoAtualizaTotalDaViagemAtomicamente() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.repo.criarGasto(dia.id, "Café", BigDecimal("12.50"), Categoria.ALIMENTACAO)
        assertValor("12.50", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertEquals(1, c.s.gastos().size)
        assertEquals(1, c.envios)
    }

    @Test fun criarEmDiaApagadoLancaDiaApagadoSemGastoTotalOuNota() = runTest {
        c = Cenario(comNotas = true)
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("7"))
        c.s.apagarDiaComGastos(dia.id)

        val erro = esperarDiaApagado {
            c.repo.criarGasto(
                dia.id,
                "Café",
                BigDecimal("12.50"),
                Categoria.ALIMENTACAO,
                comprovante = ComprovanteParaGravar(byteArrayOf(1, 2, 3)),
            )
        }

        assertEquals(DiaApagado.MENSAGEM, erro.message)
        assertTrue(c.s.gastos().isEmpty())
        assertValor("7", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertTrue(c.arquivosDeNota().isEmpty())
        assertEquals(0, c.envios)
    }

    @Test fun criarEmViagemApagadaLancaDiaApagadoSemGastoTotalOuNota() = runTest {
        c = Cenario(comNotas = true)
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("7"))
        c.s.editarCiclo(ciclo.id) { it.copy(deletadoEm = c.s.agora) }

        val erro = esperarDiaApagado {
            c.repo.criarGasto(
                dia.id,
                "Café",
                BigDecimal("12.50"),
                Categoria.ALIMENTACAO,
                comprovante = ComprovanteParaGravar(byteArrayOf(1, 2, 3)),
            )
        }

        assertEquals(DiaApagado.MENSAGEM, erro.message)
        assertTrue(c.s.gastos().isEmpty())
        assertValor("7", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertTrue(c.arquivosDeNota().isEmpty())
        assertEquals(0, c.envios)
    }

    @Test fun criarEmDiaSumidoDoBancoLancaDiaApagado() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        check(c.diaDao.apagar(dia.id, c.s.userId) == 1)

        esperarDiaApagado {
            c.repo.criarGasto(dia.id, "Café", BigDecimal("12.50"), Categoria.ALIMENTACAO)
        }
    }

    @Test fun editarGastoAjustaSaldoDoDiaETotal() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.repo.editarGasto(gasto.id, dia.id, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        assertValor("85", c.s.dia(dia.id)!!.saldo) // 100 - (40 - 25)
        assertValor("40", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertEquals(SyncStatus.PENDING, c.s.gasto(gasto.id)!!.syncStatus)
    }

    @Test fun apagarGastoDuasVezesDescontaUmaVezSoDoTotal() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)

        c.repo.apagarGasto(gasto.id)
        val primeiraExclusao = c.s.gasto(gasto.id)!!.deletadoEm
        assertNotNull(primeiraExclusao)
        assertValor("0", c.s.ciclo(ciclo.id)!!.gastoTotal)
        c.s.alterarGasto(gasto.id) { it.copy(syncStatusRaw = SyncStatus.SYNCED.valor) }

        c.s.relogio.avancar(60)
        c.repo.apagarGasto(gasto.id)

        assertValor("0", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertEquals(primeiraExclusao, c.s.gasto(gasto.id)!!.deletadoEm)
        assertEquals(SyncStatus.SYNCED, c.s.gasto(gasto.id)!!.syncStatus)
    }

    @Test fun editarGastoApagadoNaoMudaTotalNemOGasto() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.repo.apagarGasto(gasto.id)
        val apagado = c.s.gasto(gasto.id)!!
        val enviosDepoisDeApagar = c.envios

        c.s.relogio.avancar(60)
        val erro = esperarGastoApagado {
            c.repo.editarGasto(gasto.id, dia.id, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        val atual = c.s.gasto(gasto.id)!!
        assertValor("0", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertEquals(apagado.deletadoEm, atual.deletadoEm)
        assertEquals(apagado.titulo, atual.titulo)
        assertValor("25", atual.valor)
        assertEquals(SyncStatus.PENDING, atual.syncStatus)
        assertEquals(enviosDepoisDeApagar, c.envios)
    }

    @Test fun editarGastoSumidoDoBancoLancaGastoApagadoSemGravar() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        check(c.gastoDao.apagar(gasto.id, c.s.userId) == 1)

        val erro = esperarGastoApagado {
            c.repo.editarGasto(gasto.id, dia.id, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        assertTrue(c.s.gastos().isEmpty())
        assertValor("25", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertEquals(0, c.envios)
    }

    @Test fun editarParaDiaApagadoLancaDiaApagadoSemMudarNada() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        val destino = diaServidor(c.s, ciclo.id, 101, data = c.s.hoje(1))
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.apagarDiaComGastos(destino.id)
        val antes = c.s.gasto(gasto.id)!!

        val erro = esperarDiaApagado {
            c.repo.editarGasto(gasto.id, destino.id, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        }

        assertEquals(DiaApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.s.gasto(gasto.id))
        assertValor("25", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertValor("100", c.s.dia(destino.id)!!.saldo)
        assertEquals(0, c.envios)
    }

    @Test fun editarParaDiaSumidoDoBancoLancaDiaApagadoSemMudarNada() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        val antes = c.s.gasto(gasto.id)!!

        val erro = esperarDiaApagado {
            c.repo.editarGasto(gasto.id, UUID.randomUUID(), "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        }

        assertEquals(DiaApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.s.gasto(gasto.id))
        assertValor("25", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertEquals(0, c.envios)
    }

    @Test fun editarComViagemDoDiaApagadaLancaDiaApagadoSemMudarNada() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.s.somarAoTotal(ciclo.id, BigDecimal("25"))
        val gasto = gastoServidor(c.s, dia.id, 1000)
        c.s.editarCiclo(ciclo.id) { it.copy(deletadoEm = c.s.agora) }
        val antes = c.s.gasto(gasto.id)!!

        val erro = esperarDiaApagado {
            c.repo.editarGasto(gasto.id, dia.id, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO)
        }

        assertEquals(DiaApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.s.gasto(gasto.id))
        assertValor("25", c.s.ciclo(ciclo.id)!!.gastoTotal)
        assertValor("100", c.s.dia(dia.id)!!.saldo)
        assertEquals(0, c.envios)
    }

    @Test fun encurtarViagemMarcaOsDiasQueSaem() = runTest {
        c = Cenario()
        c.repo.criarViagem("Cuiabá, MT", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 5), BigDecimal("500"))
        val ciclo = c.s.ciclo()
        val ultimo = c.s.dias().last()
        c.repo.criarGasto(ultimo.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO)
        c.repo.editarViagem(ciclo.id, "Cuiabá, MT", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 3), BigDecimal("300"))
        val dias = c.s.dias()
        assertEquals(3, dias.count { it.deletadoEm == null })
        val marcados = dias.filter { it.deletadoEm != null }
        assertEquals(2, marcados.size)
        assertTrue(marcados.all { it.syncStatus == SyncStatus.PENDING })
        // O gasto do dia que saiu foi marcado junto e saiu do total.
        val gasto = c.s.gastos().single()
        assertNotNull(gasto.deletadoEm)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        assertValor("0", c.s.ciclo(ciclo.id)!!.gastoTotal)
    }

    @Test fun semEspacoESemInternetRecusaEscritas() = runTest {
        c = Cenario().apply { conectado = false }
        c.semEspaco = true
        assertThrowsErroSemEspaco { c.repo.criarViagem("X", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10")) }
        val ciclo = c.s.inserirCiclo()
        val dia = c.s.inserirDia(ciclo.id)
        val gasto = c.s.inserirGasto(dia.id)
        assertThrowsErroSemEspaco { c.repo.editarViagem(ciclo.id, "X", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10")) }
        assertThrowsErroSemEspaco { c.repo.criarGasto(dia.id, "X", BigDecimal("1"), Categoria.OUTROS) }
        assertThrowsErroSemEspaco { c.repo.editarGasto(gasto.id, dia.id, "X", BigDecimal("1"), Categoria.OUTROS) }
        // Apagar fica de fora (iOS): no pior caso o item reaparece, nada se perde.
        c.repo.apagarGasto(gasto.id)
        assertNotNull(c.s.gasto(gasto.id)!!.deletadoEm)
    }

    /** Só em memória por erro passageiro e sem internet: a mesma recusa, com a frase de fechar e abrir o app. */
    @Test fun bancoPassageiroESemInternetRecusaComAFraseDeReabrir() = runTest {
        c = Cenario().apply { conectado = false }
        c.semEspaco = true
        c.bancoPassageiro = true
        try {
            c.repo.criarViagem("X", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10"))
            fail("esperava ErroSemEspaco")
        } catch (e: ErroSemEspaco) {
            assertEquals("Não foi possível abrir seus dados agora. Feche e abra o app de novo.", e.message)
        }
        assertEquals(0, c.s.ciclos().size)
    }

    @Test fun semEspacoComInternetGravaESemInternetComEspacoGrava() = runTest {
        c = Cenario() // com internet: o envio sobe o item e ele não se perde
        c.semEspaco = true
        c.repo.criarViagem("X", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10"))
        assertEquals(1, c.s.ciclos().size)

        val c2 = Cenario().apply { conectado = false } // sem internet mas com espaço: o dado fica e sobe depois
        c2.use {
            it.repo.criarViagem("X", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10"))
            assertEquals(1, it.s.ciclos().size)
        }
    }

    @Test fun limiteDeTituloDe100CaracteresNaGravacao() = runTest {
        c = Cenario()
        val ciclo = cicloServidor(c.s, 10)
        val dia = diaServidor(c.s, ciclo.id, 100)
        c.repo.criarGasto(dia.id, "A".repeat(150), BigDecimal("1"), Categoria.OUTROS)
        assertEquals(100, c.s.gastos().single().titulo.length)
        c.repo.criarViagem("B".repeat(120), LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2), BigDecimal("10"))
        assertEquals(100, c.s.ciclos().first { it.titulo.startsWith("B") }.titulo.length)
    }

    // endregion

    // region destinoNoDia

    private suspend fun viagemComDias(
        cenario: Cenario,
        titulo: String,
        comecaEm: Long,
        terminaEm: Long,
        papel: String = PapelNaViagem.DONO,
    ): CicloSoftex {
        val ciclo = cenario.s.inserirCiclo(titulo = titulo, papel = papel)
        for (deslocamento in comecaEm..terminaEm) {
            cenario.s.inserirDia(ciclo.id, data = cenario.s.hoje(deslocamento))
        }
        return ciclo
    }

    @Test fun destinoNoDiaComConvidadoAntesEscolheASua() = runTest {
        c = Cenario()
        viagemComDias(c, "Do grupo", comecaEm = -2, terminaEm = 1, papel = PapelNaViagem.CONVIDADO)
        val sua = viagemComDias(c, "Minha", comecaEm = -1, terminaEm = 1)

        val destino = c.repo.destinoNoDia(c.s.hoje(), ZoneId.systemDefault())

        assertEquals(sua.id, destino?.viagem?.id)
        assertEquals(c.s.hoje(), destino?.dia?.data)
    }

    @Test fun destinoNoDiaEntreConvidadosEscolheAQueComecouPrimeiro() = runTest {
        c = Cenario()
        val primeira = viagemComDias(c, "Primeira", comecaEm = -2, terminaEm = 1, papel = PapelNaViagem.CONVIDADO)
        viagemComDias(c, "Depois", comecaEm = -1, terminaEm = 1, papel = PapelNaViagem.CONVIDADO)

        val destino = c.repo.destinoNoDia(c.s.hoje(), ZoneId.systemDefault())

        assertEquals(primeira.id, destino?.viagem?.id)
    }

    @Test fun destinoNoDiaSoComConvidadoCobrindoEscolheEla() = runTest {
        c = Cenario()
        val convidado = viagemComDias(c, "Do grupo", comecaEm = -2, terminaEm = 1, papel = PapelNaViagem.CONVIDADO)
        viagemComDias(c, "Minha futura", comecaEm = 2, terminaEm = 3)

        val destino = c.repo.destinoNoDia(c.s.hoje(), ZoneId.systemDefault())

        assertEquals(convidado.id, destino?.viagem?.id)
        assertEquals(c.s.hoje(), destino?.dia?.data)
    }

    // endregion

    // region Leitura leve das viagens (velocidade: gasto novo não remonta o histórico)

    /**
     * A lista da aba Viagens recebe a releitura inteira do Room (ele invalida
     * por tabela), mas só a viagem cujo conteúdo mudou pode virar `Viagem` de
     * novo: as outras 49 continuam com o objeto já montado. O mapeamento roda
     * fora da thread do coletor — a principal no app.
     */
    @Test fun com50ViagensUmGastoNovoRemapaSoAViagemDeleNaLista() = runTest {
        c = Cenario()
        val comGasto = c.s.inserirCiclo(titulo = "Com gasto")
        val diaComGasto = c.s.inserirDia(comGasto.id, data = c.s.hoje())
        val outras = (1..49).map { i ->
            c.s.inserirCiclo(titulo = "Outra $i").also { ciclo -> c.s.inserirDia(ciclo.id, data = c.s.hoje(i.toLong())) }
        }

        val recebidas = Collections.synchronizedList(mutableListOf<List<Viagem>>())
        val coleta = backgroundScope.launch {
            c.repo.observarViagens().collect { recebidas += it }
        }
        esperarAte { recebidas.isNotEmpty() }
        assertEquals(50, recebidas.first().size)
        assertEquals(50, c.viagensMapeadas.size)
        assertEquals(50, c.viagensMapeadas.toSet().size)
        assertTrue(c.threadsDoMapeamento.all { it !== Thread.currentThread() })

        c.s.inserirGasto(diaComGasto.id)
        esperarAte { recebidas.size > 1 }

        assertEquals(1, recebidas.last().single { it.id == comGasto.id }.dias.single().gastos.size)
        val contagens = c.viagensMapeadas.groupingBy { it }.eachCount()
        assertEquals(2, contagens[comGasto.id])
        assertTrue(outras.all { contagens[it.id] == 1 })
        coleta.cancel()
    }

    /** Apagar uma viagem tira só ela da lista e da cache, sem remontar as que ficaram. */
    @Test fun apagarViagemTiraSoElaDaListaSemRemontarAsOutras() = runTest {
        c = Cenario()
        val apagada = c.s.inserirCiclo(titulo = "Apagada")
        val restante = c.s.inserirCiclo(titulo = "Restante")

        val recebidas = Collections.synchronizedList(mutableListOf<List<Viagem>>())
        val coleta = backgroundScope.launch {
            c.repo.observarViagens().collect { recebidas += it }
        }
        esperarAte { recebidas.isNotEmpty() }
        assertEquals(2, c.viagensMapeadas.size)
        c.viagensMapeadas.clear()

        c.s.alterarCiclo(apagada.id) { it.copy(deletadoEm = c.s.relogio.instant()) }
        esperarAte { recebidas.size > 1 }

        assertEquals(listOf(restante.id), recebidas.last().map { it.id })
        assertTrue(c.viagensMapeadas.isEmpty())
        coleta.cancel()
    }

    /**
     * Com 50 viagens, a assinatura do `observarViagemDoInicio` monta só a
     * escolhida: a escolha entre elas lê intervalos (`observarIntervalos` não
     * toca na tabela `gasto`); um gasto novo invalida a assinatura da
     * escolhida (o Room invalida por tabela) e mesmo assim nenhuma outra
     * viagem é relida. E o mapeamento (`paraViagem`) roda fora da thread do
     * coletor — a principal no app.
     */
    @Test fun com50ViagensUmGastoNovoReleSoAViagemDele() = runTest {
        c = Cenario()
        val ativa = c.s.inserirCiclo(titulo = "Ativa")
        val diaAtivo = c.s.inserirDia(ativa.id, data = c.s.hoje())
        val outras = (1..49).map { i ->
            c.s.inserirCiclo(titulo = "Outra $i").also { ciclo -> c.s.inserirDia(ciclo.id, data = c.s.hoje(i.toLong())) }
        }
        val hoje = MutableStateFlow(LocalDate.ofInstant(c.s.relogio.instant(), ZoneId.systemDefault()))

        val recebidas = Collections.synchronizedList(mutableListOf<Viagem?>())
        val coleta = backgroundScope.launch {
            c.repo.observarViagemDoInicio(hoje).collect { recebidas += it }
        }
        esperarAte { recebidas.isNotEmpty() }
        assertEquals(ativa.id, recebidas.single()?.id)
        // A escolha leu intervalos: só a escolhida virou `Viagem`, não as 50.
        assertEquals(listOf(ativa.id), c.viagensMapeadas.toList())
        assertTrue(c.threadsDoMapeamento.all { it !== Thread.currentThread() })

        // Gasto em outra viagem: só a assinatura da do início consulta de novo
        // — e a releitura igual nem desce para a tela.
        val diaDeOutra = c.s.banco.diaDao().listarDaViagem(outras.first().id, c.s.userId).single()
        val antes = c.viagensMapeadas.size
        c.s.inserirGasto(diaDeOutra.id)
        esperarAte { c.viagensMapeadas.size > antes }
        runCurrent()
        assertEquals(1, recebidas.size)
        assertTrue(c.viagensMapeadas.all { it == ativa.id })

        // Gasto na viagem do início: só ela é remontada e a emissão vem com ele.
        c.s.inserirGasto(diaAtivo.id)
        esperarAte { recebidas.size > 1 }
        assertEquals(1, recebidas.last()!!.dias.single().gastos.size)
        assertTrue(c.viagensMapeadas.all { it == ativa.id })
        coleta.cancel()
    }

    /** Espera a condição em tempo real: a releitura do Room acontece em threads dele. */
    private suspend fun esperarAte(condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + 10_000
        while (!condicao()) {
            check(System.currentTimeMillis() < limite) { "condição não atingida em 10s" }
            withContext(Dispatchers.IO) { Thread.sleep(5) }
        }
    }

    // endregion

    private suspend fun esperarGastoApagado(bloco: suspend () -> Unit): GastoApagado {
        try {
            bloco()
        } catch (e: GastoApagado) {
            return e
        }
        fail("esperava GastoApagado")
        throw IllegalStateException()
    }

    private suspend fun esperarDiaApagado(bloco: suspend () -> Unit): DiaApagado {
        try {
            bloco()
        } catch (e: DiaApagado) {
            return e
        }
        fail("esperava DiaApagado")
        throw IllegalStateException()
    }

    private suspend fun assertThrowsErroSemEspaco(bloco: suspend () -> Unit) {
        try {
            bloco()
            fail("esperava ErroSemEspaco")
        } catch (e: ErroSemEspaco) {
            // esperado
        }
    }
}
