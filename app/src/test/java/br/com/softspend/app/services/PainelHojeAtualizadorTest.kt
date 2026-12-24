package br.com.softspend.app.services

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.FakeListasAPI
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O [PainelHojeAtualizador] (D4 e §7.2 de docs/paridade-android.md) sobre o
 * [RepositorioViagens] real, com Room em memória e a [FakeListasAPI]: o
 * resumo acompanha o `observarViagemDoInicio()` — lançar, ler do servidor —
 * e a troca de conta.
 *
 * Os testes do Room rodam num escopo de verdade (o Room emite das threads dele)
 * e esperam a condição com prazo; os da repetição depois de erro usam tempo virtual.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class PainelHojeAtualizadorTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco: SoftSpendDatabase = bancoEmMemoria(contexto)
    private val arquivo = File(contexto.cacheDir, "painel-${UUID.randomUUID()}.json")
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val usuario = MutableStateFlow<String?>("u1")
    private val hoje = MutableStateFlow(LocalDate.of(2026, 7, 11))
    private val api = FakeListasAPI()
    private val avisos = AtomicInteger()
    private val emissoes = AtomicInteger()

    private val repo = RepositorioViagens(
        banco = banco,
        api = api,
        usuarioAtual = { usuario.value },
        estaConectado = { true },
        semEspaco = { false },
    )

    @After fun fechar() {
        escopo.cancel()
        banco.close()
        arquivo.delete()
    }

    private fun iniciar() {
        PainelHojeAtualizador(
            usuario = usuario,
            viagensDoPainel = { _ -> repo.observarViagensDoPainel(hoje).onEach { emissoes.incrementAndGet() } },
            hoje = hoje,
            arquivo = arquivo,
            avisador = avisadorContando(),
            usuarioAtual = { usuario.value },
            espera = ESPERA,
            registrar = {},
        ).iniciar(escopo)
    }

    private fun iniciarNoTempoVirtual(
        scheduler: TestCoroutineScheduler,
        viagensDoPainel: (String) -> Flow<ViagensDoPainel>,
        falhasDoEscopo: MutableList<Throwable>,
        registrar: (String) -> Unit = {},
        avisador: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
        soEmMemoria: () -> Boolean = { false },
        aoLer: (userId: String?, viagem: Viagem?) -> Unit = { _, _ -> },
    ): CoroutineScope {
        val escopoVirtual = CoroutineScope(
            SupervisorJob() + StandardTestDispatcher(scheduler) +
                CoroutineExceptionHandler { _, erro -> falhasDoEscopo.add(erro) },
        )
        PainelHojeAtualizador(
            usuario = usuario,
            viagensDoPainel = viagensDoPainel,
            hoje = hoje,
            arquivo = arquivo,
            avisador = avisador,
            usuarioAtual = { usuario.value },
            espera = ESPERA_VIRTUAL,
            io = StandardTestDispatcher(scheduler),
            agoraMs = { scheduler.currentTime },
            registrar = registrar,
            soEmMemoria = soEmMemoria,
            aoLer = aoLer,
        ).iniciar(escopoVirtual)
        return escopoVirtual
    }

    /** Repositório que denuncia qualquer volta ao caminho da lista inteira. */
    private class RepositorioSemObservarViagens(
        base: FakeRepositorioViagens,
    ) : Repositorio by base {
        override fun observarViagens(): Flow<List<Viagem>> {
            throw AssertionError("observarViagens() não pode ser chamado")
        }
    }

    /** Viagem de 3 dias (10–12/07/2026), diária 180, do [dono]; devolve o dia 11. */
    private suspend fun viagem(dono: String = "u1"): Pair<CicloSoftex, DiaSoftex> {
        val c = CicloSoftex(
            userId = dono,
            valorTotal = BigDecimal("540"),
            gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("180"),
            periodo = "10/07 - 12/07",
            titulo = "Cuiabá, MT",
        )
        check(banco.cicloDao().inserir(c, dono))
        var onze: DiaSoftex? = null
        for (n in 10..12) {
            val dia = DiaSoftex(cicloId = c.id, data = LocalDate.of(2026, 7, n), saldo = BigDecimal("180"))
            check(banco.diaDao().inserir(dia, dono))
            if (n == 11) onze = dia
        }
        return c to onze!!
    }

    private fun lido(): PainelHoje? = PainelHoje.ler(arquivo)

    private fun gravarResumoExistente(): PainelHoje {
        val painel = PainelHojeApp.montar(
            viagemDeTeste(
                titulo = "Cuiabá, MT",
                ida = LocalDate.of(2026, 7, 10),
                volta = LocalDate.of(2026, 7, 12),
            ),
            userId = "u1",
            hoje = hoje.value,
        )!!
        check(PainelHoje.gravar(painel, arquivo))
        return painel
    }

    private fun avisadorContando(): AvisadorDoWidget = object : AvisadorDoWidget {
        override suspend fun avisar() {
            avisos.incrementAndGet()
        }
    }

    private fun gastoDoDia11(): BigDecimal? = lido()?.dias?.firstOrNull { it.data == LocalDate.of(2026, 7, 11) }?.gasto

    /** Espera [condicao] valer, com prazo (o Room e o atualizador rodam em outras threads). */
    private fun esperarAte(descricao: String, condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + PRAZO_MS
        while (!condicao()) {
            if (System.currentTimeMillis() > limite) fail("não aconteceu: $descricao")
            Thread.sleep(10)
        }
    }

    /** O painel sai pelo caminho da viagem do início sem passar pela lista inteira. */
    @Test fun atualizadorNaoObservaTodasAsViagens() = runBlocking {
        val base = FakeRepositorioViagens()
        val repositorio = RepositorioSemObservarViagens(base)
        val esperada = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 7, 10),
            volta = LocalDate.of(2026, 7, 12),
        )
        base.viagens.value = listOf(esperada)

        PainelHojeAtualizador(
            usuario = usuario,
            viagensDoPainel = { _ -> repositorio.observarViagensDoPainel(hoje) },
            hoje = hoje,
            arquivo = arquivo,
            avisador = AvisadorDoWidget.Nenhum,
            usuarioAtual = { usuario.value },
            espera = ESPERA,
            registrar = {},
        ).iniciar(escopo)

        esperarAte("resumo gravado sem observarViagens") { lido()?.cicloId == esperada.id }
    }

    @Test fun erroDoFluxoRepeteDepoisDeUmSegundoEGrava() = runTest {
        val viagem = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 7, 10),
            volta = LocalDate.of(2026, 7, 12),
        )
        var tentativas = 0
        val registros = mutableListOf<String>()
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = {
                flow {
                    tentativas++
                    if (tentativas == 1) throw IOException("detalhe interno que não vai ao log")
                    emit(ViagensDoPainel(viagem, null))
                }
            },
            falhasDoEscopo = falhasDoEscopo,
            registrar = { registros.add(it) },
        )
        try {
            runCurrent()
            assertEquals(1, tentativas)
            assertFalse(arquivo.exists())

            testScheduler.advanceTimeBy(999)
            runCurrent()
            assertEquals(1, tentativas)
            assertFalse(arquivo.exists())

            testScheduler.advanceTimeBy(1)
            runCurrent()
            assertEquals(2, tentativas)

            testScheduler.advanceTimeBy(ESPERA_VIRTUAL)
            runCurrent()
            assertEquals(viagem.id, lido()?.cicloId)
            assertTrue(falhasDoEscopo.isEmpty())
            assertEquals(1, registros.size)
            assertTrue(registros.first().endsWith("IOException"))
            assertFalse(registros.first().contains("detalhe interno"))
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun errosSeguidosNuncaEsperamMaisDeUmMinuto() = runTest {
        val instantes = mutableListOf<Long>()
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = {
                flow<ViagensDoPainel> {
                    instantes.add(testScheduler.currentTime)
                    throw IOException("detalhe interno")
                }
            },
            falhasDoEscopo = falhasDoEscopo,
        )
        try {
            runCurrent()
            testScheduler.advanceTimeBy(200_000)
            runCurrent()

            val intervalos = instantes.zipWithNext().map { (antes, depois) -> depois - antes }
            assertEquals(
                listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L),
                intervalos,
            )
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun viagemSeguidaDeErroNaoFicaPresaEmUmSegundo() = runTest {
        val viagem = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 7, 10),
            volta = LocalDate.of(2026, 7, 12),
        )
        var assinaturas = 0
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = {
                flow {
                    assinaturas++
                    emit(ViagensDoPainel(viagem, null))
                    delay(ESPERA_VIRTUAL + 1)
                    throw SQLiteException("página corrompida")
                }
            },
            falhasDoEscopo = falhasDoEscopo,
        )
        try {
            runCurrent()
            assertEquals(1, assinaturas)

            testScheduler.advanceTimeBy(600_000)
            runCurrent()

            assertTrue("assinaturas demais em 10 minutos: $assinaturas", assinaturas <= 15)
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun falhaDepoisDeUmMinutoSemErrarVoltaAEsperarUmSegundo() = runTest {
        val viagem = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 7, 10),
            volta = LocalDate.of(2026, 7, 12),
        )
        var assinaturas = 0
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = {
                flow {
                    assinaturas++
                    when (assinaturas) {
                        1 -> throw SQLiteException("página corrompida")
                        2 -> {
                            emit(ViagensDoPainel(viagem, null))
                            delay(60_000)
                            throw SQLiteException("página corrompida")
                        }
                        else -> emit(ViagensDoPainel(viagem, null))
                    }
                }
            },
            falhasDoEscopo = falhasDoEscopo,
        )
        try {
            runCurrent()
            assertEquals(1, assinaturas)

            testScheduler.advanceTimeBy(1_000)
            runCurrent()
            assertEquals(2, assinaturas)

            testScheduler.advanceTimeBy(60_000)
            runCurrent()
            assertEquals(2, assinaturas)

            testScheduler.advanceTimeBy(999)
            runCurrent()
            assertEquals(2, assinaturas)

            testScheduler.advanceTimeBy(1)
            runCurrent()
            assertEquals(3, assinaturas)
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun sairDaContaDuranteAEsperaApagaOPainel() = runTest {
        val viagem = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 7, 10),
            volta = LocalDate.of(2026, 7, 12),
        )
        var tentativas = 0
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = {
                flow {
                    tentativas++
                    emit(ViagensDoPainel(viagem, null))
                    if (tentativas == 1) {
                        delay(100)
                        throw IOException("detalhe interno")
                    }
                }
            },
            falhasDoEscopo = falhasDoEscopo,
        )
        try {
            runCurrent()
            testScheduler.advanceTimeBy(ESPERA_VIRTUAL)
            runCurrent()
            assertEquals(viagem.id, lido()?.cicloId)

            testScheduler.advanceTimeBy(90)
            runCurrent()
            assertEquals(1, tentativas)

            testScheduler.advanceTimeBy(400)
            runCurrent()
            usuario.value = null
            runCurrent()
            assertFalse(arquivo.exists())

            testScheduler.advanceTimeBy(2_000)
            runCurrent()
            assertFalse(arquivo.exists())
            assertEquals(1, tentativas)
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun bancoSoEmMemoriaNaoApagaResumoNemAvisaWidget() = runTest {
        gravarResumoExistente()
        val bytesAntes = arquivo.readBytes()
        val falhasDoEscopo = mutableListOf<Throwable>()
        val leituras = mutableListOf<Pair<String?, Viagem?>>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = { flowOf(ViagensDoPainel(null, null)) },
            falhasDoEscopo = falhasDoEscopo,
            avisador = avisadorContando(),
            soEmMemoria = { true },
            aoLer = { userId, viagem -> leituras.add(userId to viagem) },
        )
        try {
            runCurrent()
            testScheduler.advanceTimeBy(ESPERA_VIRTUAL)
            runCurrent()

            assertTrue(bytesAntes.contentEquals(arquivo.readBytes()))
            assertEquals(0, avisos.get())
            assertEquals(listOf<Pair<String?, Viagem?>>("u1" to null), leituras)
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun semUsuarioApagaResumoMesmoComBancoSoEmMemoria() = runTest {
        gravarResumoExistente()
        usuario.value = null
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = { flowOf(ViagensDoPainel(null, null)) },
            falhasDoEscopo = falhasDoEscopo,
            soEmMemoria = { true },
        )
        try {
            runCurrent()

            assertFalse(arquivo.exists())
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun bancoNoDiscoLeituraSemViagemApagaResumoEAvisaWidget() = runTest {
        gravarResumoExistente()
        val falhasDoEscopo = mutableListOf<Throwable>()
        val escopoVirtual = iniciarNoTempoVirtual(
            scheduler = testScheduler,
            viagensDoPainel = { flowOf(ViagensDoPainel(null, null)) },
            falhasDoEscopo = falhasDoEscopo,
            avisador = avisadorContando(),
            soEmMemoria = { false },
        )
        try {
            runCurrent()
            testScheduler.advanceTimeBy(ESPERA_VIRTUAL)
            runCurrent()

            assertFalse(arquivo.exists())
            assertEquals(1, avisos.get())
            assertTrue(falhasDoEscopo.isEmpty())
        } finally {
            escopoVirtual.cancel()
        }
    }

    @Test fun lancarUmGastoRegravaOResumoComOGastoDoDia() = runBlocking {
        val (ciclo, onze) = viagem()
        iniciar()
        esperarAte("resumo da viagem gravado") { lido()?.cicloId == ciclo.id }
        assertEquals(0, gastoDoDia11()!!.compareTo(BigDecimal.ZERO))

        repo.criarGasto(onze.id, "Almoço", BigDecimal("96"), Categoria.ALIMENTACAO)

        esperarAte("gasto de 96 no dia 11") { gastoDoDia11()?.compareTo(BigDecimal("96")) == 0 }
        esperarAte("widget avisado duas vezes") { avisos.get() == 2 }
    }

    @Test fun duasEmissoesIguaisGravamUmaVezSo() = runBlocking {
        val (ciclo, _) = viagem()
        iniciar()
        esperarAte("resumo gravado") { lido()?.cicloId == ciclo.id }
        esperarAte("widget avisado") { avisos.get() == 1 }
        val antes = emissoes.get()

        // Mudanças que não entram no resumo: a lista emite de novo, o resumo é o mesmo.
        check(banco.cicloDao().atualizar(ciclo.copy(syncError = "falhou"), "u1"))
        esperarAte("primeira emissão nova") { emissoes.get() > antes }
        Thread.sleep(ESPERA * 3)
        check(banco.cicloDao().atualizar(ciclo.copy(syncError = null), "u1"))
        esperarAte("segunda emissão nova") { emissoes.get() > antes + 1 }
        Thread.sleep(ESPERA * 3)

        assertEquals(1, avisos.get())
        assertEquals(ciclo.id, lido()?.cicloId)
    }

    @Test fun trocarDeContaApagaOResumo() = runBlocking {
        val (ciclo, _) = viagem("u1")
        iniciar()
        esperarAte("resumo da u1 gravado") { lido()?.userId == "u1" && lido()?.cicloId == ciclo.id }

        // A outra conta não tem viagem: o resumo da primeira não pode ficar.
        usuario.value = "u2"
        esperarAte("resumo apagado") { !arquivo.exists() }

        // Volta para a primeira e sai: sem usuário, o arquivo sai na hora.
        usuario.value = "u1"
        esperarAte("resumo da u1 de novo") { lido()?.userId == "u1" }
        usuario.value = null
        esperarAte("resumo apagado ao sair") { !arquivo.exists() }
        Thread.sleep(ESPERA * 3)
        assertFalse(arquivo.exists())
    }

    /** A troca de conta grava o resumo da conta nova, nunca o da anterior. */
    @Test fun trocarDeContaGravaOResumoDaContaNova() = runBlocking {
        viagem("u1")
        val (daOutra, _) = viagem("u2")
        iniciar()
        esperarAte("resumo da u1") { lido()?.userId == "u1" }

        usuario.value = "u2"

        esperarAte("resumo da u2") { lido()?.userId == "u2" }
        assertEquals(daOutra.id, lido()?.cicloId)
    }

    /**
     * A leitura do servidor traz uma viagem que contém hoje: ela passa a ser a
     * do início e o resumo troca de `cicloId`. A viagem do servidor chega só
     * com o período (sem dias), que vale no ano em que ela foi criada — o ano
     * de agora; por isso "hoje" aqui é 11/07 do ano corrente.
     */
    @Test fun leituraDoServidorComViagemMaisRecenteTrocaOCicloId() = runBlocking {
        val ano = LocalDate.now(fuso).year
        hoje.value = LocalDate.of(ano, 7, 11)
        // A viagem local é antiga (encerrada): sem outra, é a do início.
        val antiga = CicloSoftex(
            userId = "u1", valorTotal = BigDecimal("300"), gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("100"), periodo = "01/07 - 03/07", titulo = "Antiga",
        )
        check(banco.cicloDao().inserir(antiga, "u1"))
        check(
            banco.diaDao().inserir(
                DiaSoftex(cicloId = antiga.id, data = LocalDate.of(ano - 1, 7, 1), saldo = BigDecimal("100")),
                "u1",
            ),
        )
        iniciar()
        esperarAte("resumo da viagem antiga") { lido()?.cicloId == antiga.id }

        api.paginasDeResumo = listOf(
            listOf(
                CicloResponse(
                    id = 77, clientId = "c-77", valorTotal = BigDecimal("540"), gastoTotal = BigDecimal.ZERO,
                    periodo = "10/07 - 12/07", diaria = BigDecimal("180"), titulo = "Cuiabá, MT",
                ),
            ),
        )
        repo.atualizar(forcar = true)

        esperarAte("resumo trocou para a viagem do servidor") {
            val p = lido()
            p != null && p.cicloId != antiga.id && p.cidade == "Cuiabá, MT"
        }
    }

    private companion object {
        /** Espera curta nos testes: o comportamento é o mesmo dos 300 ms do app. */
        const val ESPERA = 50L
        const val ESPERA_VIRTUAL = 10L
        const val PRAZO_MS = 5_000L
    }
}
