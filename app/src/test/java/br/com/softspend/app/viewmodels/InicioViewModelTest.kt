package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import android.os.Looper
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.FilaDeComprasAguardandoViagem
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.ViagemDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.1 de `docs/telas-android.md`: os estados da tela do Início, a virada do
 * dia recalculando, o puxar para atualizar chamando `sync(forcar = true)` e o
 * apagar com falha mostrando o diálogo.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class InicioViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val repo = FakeRepositorioViagens()
    private var agora = Instant.parse("2026-07-05T12:00:00Z")
    private val relogio by lazy {
        RelogioDoDia(relogio = object : Clock() {
            override fun getZone() = fuso
            override fun withZone(zone: ZoneId) = this
            override fun instant() = agora
        }, fuso = { fuso })
    }
    private var chamadasSync = 0

    @Before fun preparar() {
        Dispatchers.setMain(dispatcher)
        repo.viagens.value = emptyList()
        chamadasSync = 0
        agora = Instant.parse("2026-07-05T12:00:00Z")
    }

    @After fun limpar() = Dispatchers.resetMain()

    private fun vm(): InicioViewModel {
        val vm = InicioViewModel(repo, relogio, despachanteIO = dispatcher) { chamadasSync++ }
        scheduler.advanceUntilIdle()
        return vm
    }

    private fun dia(n: Int) = LocalDate.of(2026, 7, n)

    private fun compraDaFila(
        recebidaEm: Instant = Instant.parse("2026-07-05T15:00:00Z"),
    ) = CompraAguardandoViagem(
        id = UUID.randomUUID(), userId = "u1", valor = BigDecimal("43.10"),
        estabelecimento = "Padaria", cartao = "Nubank", categoria = Categoria.ALIMENTACAO,
        recebidaEm = recebidaEm,
    )

    private data class ChamadaDaFila(val metodo: String, val naPrincipal: Boolean)

    /** Fila em memória que anota se cada método foi chamado na thread principal. */
    private class FilaFalsa(comprasIniciais: List<CompraAguardandoViagem>) : FilaDeComprasAguardandoViagem {
        private val compras = comprasIniciais.toMutableList()
        private val trava = Any()
        private val chamadas = Collections.synchronizedList(mutableListOf<ChamadaDaFila>())

        @Volatile var resultadoDaRemocao = true
        @Volatile var erroAoLer: Exception? = null
        @Volatile var erroAoRemover: Exception? = null
        @Volatile var erroAoContem: Exception? = null

        private fun registrar(metodo: String) {
            chamadas.add(ChamadaDaFila(metodo, Looper.myLooper() == Looper.getMainLooper()))
        }

        override fun ler(userId: String): List<CompraAguardandoViagem> {
            registrar("ler")
            erroAoLer?.let { throw it }
            return synchronized(trava) { compras.filter { it.userId == userId } }
        }

        override fun contem(id: UUID): Boolean {
            registrar("contem")
            erroAoContem?.let { throw it }
            return synchronized(trava) { compras.any { it.id == id } }
        }

        override fun adicionar(compra: CompraAguardandoViagem) {
            registrar("adicionar")
            synchronized(trava) { compras += compra }
        }

        override fun remover(id: UUID): Boolean {
            registrar("remover")
            erroAoRemover?.let { throw it }
            if (!resultadoDaRemocao) return false
            return synchronized(trava) { compras.removeAll { item -> item.id == id } }
        }

        fun quantas(metodo: String): Int = synchronized(chamadas) { chamadas.count { it.metodo == metodo } }

        fun algumaNaPrincipal(): Boolean = synchronized(chamadas) { chamadas.any { it.naPrincipal } }

        fun quantidade(): Int = synchronized(trava) { compras.size }
    }

    /** Repassa tudo ao fake, menos o `destinoNoDia` — que o teste controla. */
    private class RepositorioComDestinosControlados(
        base: Repositorio,
        private val leitura: suspend (LocalDate, ZoneId) -> ViagemDoDia.Destino?,
    ) : Repositorio by base {
        override suspend fun destinoNoDia(data: LocalDate, fuso: ZoneId): ViagemDoDia.Destino? = leitura(data, fuso)
    }

    /** A primeira leitura do Início quebra como o SQLite; na seguinte o repositório volta ao normal. */
    private class RepositorioComInicioQuebrado(
        private val base: Repositorio,
        private val viagem: Viagem,
        private val emitirAntesDeQuebrar: Boolean,
    ) : Repositorio by base {
        var chamadasObservarInicio = 0

        override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> {
            chamadasObservarInicio++
            if (chamadasObservarInicio > 1) return base.observarViagemDoInicio(hoje)
            return flow {
                if (emitirAntesDeQuebrar) emit(viagem)
                throw SQLiteException("página corrompida")
            }
        }
    }

    /** Roda o trecho e garante que nenhuma exceção escapou do `viewModelScope`. */
    private fun semExcecaoEscapada(acao: () -> Unit) {
        val escapadas = CopyOnWriteArrayList<Throwable>()
        val anterior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, erro -> escapadas += erro }
        try {
            acao()
            scheduler.advanceUntilIdle()
            assertTrue(
                "exceção escapou do viewModelScope: " + escapadas.joinToString { it::class.simpleName.orEmpty() },
                escapadas.isEmpty(),
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(anterior)
        }
    }

    /** IO de verdade numa thread de fundo; o `StandardTestDispatcher` da tela rodaria na própria thread do teste. */
    private fun despachanteDeFundo() = Executors.newSingleThreadExecutor { tarefa ->
        Thread(tarefa, "fila-teste").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    /** Bombeia o escalonador da tela enquanto o IO de verdade termina. */
    private fun esperarAte(descricao: String, condicao: () -> Boolean) {
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condicao() && System.nanoTime() < limite) {
            scheduler.runCurrent()
            Thread.sleep(5)
        }
        scheduler.runCurrent()
        assertTrue(descricao, condicao())
    }

    private fun montarVmComFilaFalsa(
        fila: FilaFalsa,
        io: CoroutineDispatcher,
        repositorio: Repositorio = repo,
    ): InicioViewModel = InicioViewModel(
        repositorio,
        relogio,
        fila = fila,
        usuarioId = { "u1" },
        despachanteIO = io,
        sincronizar = {},
    )

    private fun vmComFilaFalsa(
        fila: FilaFalsa,
        io: CoroutineDispatcher,
        repositorio: Repositorio = repo,
    ): InicioViewModel {
        val vm = montarVmComFilaFalsa(fila, io, repositorio)
        esperarAte("a leitura inicial da fila não terminou") { vm.estado.value.comprasFila.isNotEmpty() }
        return vm
    }

    @Test fun semViagemMostraVazio() {
        val vm = vm()
        assertNull(vm.estado.value.viagem)
    }

    @Test fun dentroDoPeriodoEstadoDurante() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val estado = vm.estado.value
        assertEquals(EstadoViagem.Durante(dia = 5, de = 10), estado.resumo?.estado)
        // livreHoje = diária - gasto de hoje (0): 450
        assertEquals(0, BigDecimal("450").compareTo(estado.resumo!!.livreHoje))
    }

    @Test fun antesDaViagemEstadoAntes() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(10), volta = dia(15)))
        val vm = vm()
        assertEquals(EstadoViagem.Antes(5), vm.estado.value.resumo?.estado)
    }

    @Test fun depoisDaViagemEstadoEncerrada() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(3)))
        val vm = vm()
        assertEquals(EstadoViagem.Encerrada, vm.estado.value.resumo?.estado)
    }

    @Test fun virarODiaRecalcula() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(5), volta = dia(6)))
        val vm = vm()
        assertTrue(vm.estado.value.resumo?.estado is EstadoViagem.Durante)
        // Dia vira: a viagem acabou ontem.
        agora = Instant.parse("2026-07-07T12:00:00Z")
        relogio.atualizar()
        scheduler.advanceUntilIdle()
        assertEquals(EstadoViagem.Encerrada, vm.estado.value.resumo?.estado)
    }

    @Test fun gastoLancadoEntraNaListaDeHoje() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        val hoje = viagem.dias.first { it.data == dia(5) }
        repo.viagens.value = listOf(viagem)
        val vm = vm()
        assertTrue(vm.estado.value.gastosDeHoje.isEmpty())
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id))) else it
            }),
        )
        scheduler.advanceUntilIdle()
        assertEquals(1, vm.estado.value.gastosDeHoje.size)
    }

    @Test fun puxarParaAtualizarChamaSyncForcadoSemErro() {
        val vm = vm()
        vm.puxarParaAtualizar()
        scheduler.advanceUntilIdle()
        assertEquals(1, chamadasSync)
        // O puxar também relê o servidor (init + a relida forçada).
        assertEquals(2, repo.chamadasAtualizar)
        assertEquals(1, repo.chamadasAtualizarForcado)
        assertNull(vm.estado.value.erro)
    }

    // region Os dias da viagem do Início vêm junto com a lista (o `loadCiclos` do iOS, PR #343)

    @Test fun abrirOInicioLeAListaEOsDiasDaViagemDoInicioAoMesmoTempo() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        val portao = CompletableDeferred<Unit>()
        repo.portaoDaLeitura = portao

        val vm = vm()

        // As duas começaram e nenhuma terminou: correm juntas, não uma depois da outra.
        assertEquals(setOf("atualizar", "abrirViagem"), repo.leiturasIniciadas.toSet())
        assertTrue(repo.leiturasTerminadas.isEmpty())

        portao.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.chamadasAtualizar)
        assertEquals(0, repo.chamadasAtualizarForcado)
        assertEquals(listOf(viagem.id), repo.viagensAbertas)
        assertNull(vm.estado.value.erro)
    }

    @Test fun puxarLeAListaEOsDiasDaViagemDoInicioAoMesmoTempo() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        val vm = vm()
        repo.leiturasIniciadas.clear()
        repo.leiturasTerminadas.clear()
        val portao = CompletableDeferred<Unit>()
        repo.portaoDaLeitura = portao

        vm.puxarParaAtualizar()
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadasSync)
        assertEquals(setOf("atualizar", "abrirViagem"), repo.leiturasIniciadas.toSet())
        assertTrue(repo.leiturasTerminadas.isEmpty())

        portao.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.chamadasAtualizarForcado)
        assertEquals(listOf(viagem.id, viagem.id), repo.viagensAbertas)
        assertNull(vm.estado.value.erro)
    }

    @Test fun semViagemDoInicioSoLeALista() {
        val vm = vm()
        vm.puxarParaAtualizar()
        scheduler.advanceUntilIdle()
        assertEquals(2, repo.chamadasAtualizar)
        assertEquals(listOf("atualizar", "atualizar"), repo.leiturasIniciadas)
        assertTrue(repo.viagensAbertas.isEmpty())
    }

    @Test fun falhaNosDiasDaViagemDoInicioNaoAbreDialogo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            repo.erroNaAbertura = IOException("sem rede")
            val vm = vm()
            assertNull(vm.estado.value.erro)
            assertEquals(1, repo.chamadasAtualizar)

            repo.erroNaAbertura = APIError.ServerError("Servidor fora", "req-3", 500)
            vm.puxarParaAtualizar()
            scheduler.advanceUntilIdle()
            assertNull(vm.estado.value.erro)
            assertEquals(1, repo.chamadasAtualizarForcado)
            assertTrue(repo.viagensAbertas.isEmpty())
        }
    }

    @Test fun falhaDaListaAindaAbreDialogoEOsDiasSaoLidos() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        repo.erroNaProximaAtualizacao = APIError.ServerError("Servidor fora", "req-4", 500)
        val vm = vm()
        assertEquals("Servidor fora", vm.estado.value.erro?.mensagem)
        assertEquals(listOf(viagem.id), repo.viagensAbertas)
    }

    // endregion

    @Test fun erroNaLeituraInicialMostraODialogo() {
        repo.erroNaProximaAtualizacao = APIError.ServerError("Servidor fora", "req-1", 500)
        val vm = vm()
        assertEquals("Servidor fora", vm.estado.value.erro?.mensagem)
        assertEquals("req-1", vm.estado.value.erro?.requestId)
    }

    @Test fun leituraInicialComSucessoNaoMostraErro() {
        val vm = vm()
        assertNull(vm.estado.value.erro)
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComInicioQuebrado(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = InicioViewModel(quebrado, relogio, despachanteIO = dispatcher) {}
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertFalse(estado.carregando)
            assertTrue(estado.leituraFalhou)
            assertEquals(ERRO_LER_DADOS, estado.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", estado.erro?.mensagem)

            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.viagem?.id)
            assertEquals(2, quebrado.chamadasObservarInicio)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComInicioQuebrado(repo, viagem, emitirAntesDeQuebrar = true)
            val vm = InicioViewModel(quebrado, relogio, despachanteIO = dispatcher) {}
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertFalse(estado.carregando)
            assertTrue(estado.leituraFalhou)
            assertEquals(ERRO_LER_DADOS, estado.erro)
            assertEquals(viagem.id, estado.viagem?.id)

            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.viagem?.id)
            assertEquals(2, quebrado.chamadasObservarInicio)
        }
    }

    @Test fun erroNoPuxarParaAtualizarMostraODialogo() {
        val vm = vm()
        repo.erroNaProximaAtualizacao = APIError.ServerError("Não carregou", "req-2", 500)
        vm.puxarParaAtualizar()
        scheduler.advanceUntilIdle()
        assertEquals("Não carregou", vm.estado.value.erro?.mensagem)
        assertEquals("req-2", vm.estado.value.erro?.requestId)
    }

    @Test fun puxarParaAtualizarComLeituraFalhaTentaLerDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComInicioQuebrado(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = InicioViewModel(quebrado, relogio, despachanteIO = dispatcher) { chamadasSync++ }
            scheduler.advanceUntilIdle()
            assertTrue(vm.estado.value.leituraFalhou)

            vm.puxarParaAtualizar()
            scheduler.advanceUntilIdle()

            assertFalse(vm.estado.value.leituraFalhou)
            assertEquals(viagem.id, vm.estado.value.viagem?.id)
            assertEquals(2, quebrado.chamadasObservarInicio)
            assertEquals(1, chamadasSync)
        }
    }

    @Test fun apagarGastoComFalhaMostraODialogo() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        val hoje = viagem.dias.first { it.data == dia(5) }
        val gasto = gastoDeTeste(diaId = hoje.id)
        repo.viagens.value = listOf(viagem.copy(dias = viagem.dias.map {
            if (it.id == hoje.id) it.copy(gastos = listOf(gasto)) else it
        }))
        val vm = vm()
        repo.erroNaProximaEscrita = APIError.ServerError("Não deu certo", "req-1", 500)
        vm.apagarGasto(gasto.id)
        scheduler.advanceUntilIdle()
        assertNotNull(vm.estado.value.erro)
        assertEquals("Não deu certo", vm.estado.value.erro?.mensagem)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun tocarDiaMostraTotalEscondeAposQuatroSegundos() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val dia = vm.estado.value.resumo!!.dias.first()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        assertEquals(dia.data, vm.estado.value.diaTocado?.data)
        scheduler.advanceTimeBy(4_001)
        scheduler.runCurrent()
        assertNull(vm.estado.value.diaTocado)
    }

    /**
     * O fuso da fila é lido na hora (docs/fuso-horario.md §4.2): a compra de
     * 21/07 01:30Z é do dia 20 em São Paulo e do dia 21 em Paris — trocar o
     * fuso e abrir a folha de novo muda o destino, sem recriar o ViewModel.
     */
    @Test fun abrirFilaLeOFusoNaHora() {
        val pasta = Files.createTempDirectory("fila-fuso").toFile()
        try {
            val fila = ComprasAguardandoViagem(File(pasta, ComprasAguardandoViagem.NOME_ARQUIVO), registrar = {})
            val compra = CompraAguardandoViagem(
                id = UUID.randomUUID(), userId = "u1", valor = BigDecimal("43.10"),
                estabelecimento = "Padaria", cartao = "Nubank", categoria = Categoria.ALIMENTACAO,
                recebidaEm = Instant.parse("2026-07-21T01:30:00Z"),
            )
            fila.adicionar(compra)
            repo.viagens.value = listOf(viagemDeTeste(ida = dia(20), volta = dia(21)))
            var fusoAgora: ZoneId = ZoneId.of("America/Sao_Paulo")
            // O ViewModel lê o fuso do mesmo RelogioDoDia que dá o "hoje".
            val relogioComFuso = RelogioDoDia(relogio = Clock.fixed(agora, ZoneOffset.UTC), fuso = { fusoAgora })
            val vm = InicioViewModel(
                repo,
                relogioComFuso,
                fila = fila,
                usuarioId = { "u1" },
                despachanteIO = dispatcher,
            ) {}
            scheduler.advanceUntilIdle()

            vm.abrirFila()
            scheduler.advanceUntilIdle()
            assertEquals(dia(20), vm.estado.value.destinosCompras[compra.id]?.dia?.data)

            fusoAgora = ZoneId.of("Europe/Paris")
            vm.fecharFila()
            vm.abrirFila()
            scheduler.advanceUntilIdle()
            assertEquals(dia(21), vm.estado.value.destinosCompras[compra.id]?.dia?.data)
        } finally {
            pasta.deleteRecursively()
        }
    }

    /** A leitura das viagens falhou: a folha não abre com destinos errados; o diálogo avisa para tentar de novo. */
    @Test fun abrirFilaSemConseguirLerViagensNaoAbreEMostraErro() {
        val fila = FilaFalsa(listOf(compraDaFila()))
        val repositorioQuebrado = RepositorioComDestinosControlados(repo) { _, _ -> throw IOException("falha no banco") }
        val vm = vmComFilaFalsa(fila, dispatcher, repositorioQuebrado)

        vm.abrirFila()
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertFalse(estado.filaAberta)
        assertTrue(estado.destinosCompras.isEmpty())
        assertEquals(ERRO_LER_DADOS, estado.erro)
        assertEquals("Não deu certo", estado.erro?.titulo)
        assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", estado.erro?.mensagem)
    }

    /** Cancelar a leitura (sair da tela, por exemplo) não é falha do banco: não abre a folha nem vira diálogo. */
    @Test fun cancelamentoAoLerViagensNaoAbreNemViraErro() {
        val fila = FilaFalsa(listOf(compraDaFila()))
        val repositorioCancelado = RepositorioComDestinosControlados(repo) { _, _ ->
            throw CancellationException("saiu da tela")
        }
        val vm = vmComFilaFalsa(fila, dispatcher, repositorioCancelado)

        vm.abrirFila()
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertFalse(estado.filaAberta)
        assertTrue(estado.destinosCompras.isEmpty())
        assertNull(estado.erro)
    }

    /** Arquivo ilegível já na abertura: estado de falha (não fila vazia) e o "Tentar de novo" relê. */
    @Test fun erroNaLeituraInicialDaFilaViraFalhaERecarregaNoTentarDeNovo() {
        semExcecaoEscapada {
            val compra = compraDaFila()
            val fila = FilaFalsa(listOf(compra)).apply { erroAoLer = IOException("falha de leitura") }
            val vm = montarVmComFilaFalsa(fila, dispatcher)
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertTrue(estado.leituraDaFilaFalhou)
            // Nunca houve leitura boa para mostrar, mas a falha deixa claro que isto não é uma fila vazia.
            assertTrue(estado.comprasFila.isEmpty())
            assertNull(estado.erro)

            fila.erroAoLer = null
            vm.recarregarFila()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraDaFilaFalhou)
            assertEquals(listOf(compra), recuperado.comprasFila)
        }
    }

    /** A releitura falhou depois de uma leitura boa: as compras já mostradas não somem do estado. */
    @Test fun erroAoRelerFilaNaoApagaComprasJaMostradas() {
        semExcecaoEscapada {
            val compra = compraDaFila()
            val fila = FilaFalsa(listOf(compra))
            val vm = vmComFilaFalsa(fila, dispatcher)
            assertEquals(listOf(compra), vm.estado.value.comprasFila)

            fila.erroAoLer = IOException("falha de leitura")
            vm.recarregarFila()
            scheduler.advanceUntilIdle()

            val estado = vm.estado.value
            assertTrue(estado.leituraDaFilaFalhou)
            assertEquals(listOf(compra), estado.comprasFila)
            assertNull(estado.erro)
        }
    }

    /** `recarregarFila` lê no IO injetado e segue da mais recente para a mais antiga. */
    @Test fun recarregarFilaNaoLeNaThreadPrincipal() {
        val antiga = compraDaFila(Instant.parse("2026-07-05T12:00:00Z"))
        val recente = compraDaFila(Instant.parse("2026-07-05T15:00:00Z"))
        val fila = FilaFalsa(listOf(antiga, recente))
        val io = despachanteDeFundo()
        try {
            val vm = vmComFilaFalsa(fila, io)
            assertEquals(listOf(recente.id, antiga.id), vm.estado.value.comprasFila.map { it.id })

            val leiturasAntes = fila.quantas("ler")
            vm.recarregarFila()
            esperarAte("recarregarFila não releu a fila") { fila.quantas("ler") == leiturasAntes + 1 }
            assertFalse("a fila foi chamada na thread principal", fila.algumaNaPrincipal())
        } finally {
            io.close()
        }
    }

    /** `descartar` grava a remoção no IO injetado e relê fora da principal. */
    @Test fun descartarNaoGravaNaThreadPrincipal() {
        val compra = compraDaFila()
        val fila = FilaFalsa(listOf(compra))
        val io = despachanteDeFundo()
        try {
            val vm = vmComFilaFalsa(fila, io)
            val leiturasAntes = fila.quantas("ler")

            vm.descartar(compra)
            esperarAte("descartar não esvaziou a fila publicada") {
                fila.quantas("remover") == 1 &&
                    fila.quantas("ler") == leiturasAntes + 1 &&
                    fila.quantidade() == 0 &&
                    vm.estado.value.comprasFila.isEmpty()
            }
            assertNull(vm.estado.value.erro)
            assertFalse("a fila foi chamada na thread principal", fila.algumaNaPrincipal())
        } finally {
            io.close()
        }
    }

    @Test fun descartarSemConseguirRemoverMostraErroEMantemACompra() {
        val compra = compraDaFila()
        val fila = FilaFalsa(listOf(compra)).apply { resultadoDaRemocao = false }
        val vm = vmComFilaFalsa(fila, dispatcher)
        vm.abrirFila()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.filaAberta)

        vm.descartar(compra)
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals(InicioViewModel.ERRO_AO_DESCARTAR, estado.erro)
        assertEquals("Não deu certo", estado.erro?.titulo)
        assertEquals("Não foi possível descartar esta compra. Tente de novo.", estado.erro?.mensagem)
        assertEquals(listOf(compra), estado.comprasFila)
        assertTrue(estado.filaAberta)
    }

    @Test fun descartarComExcecaoAoRemoverMostraErroEMantemACompra() {
        val compra = compraDaFila()
        val fila = FilaFalsa(listOf(compra)).apply { erroAoRemover = IOException("falha na gravação") }
        val vm = vmComFilaFalsa(fila, dispatcher)
        vm.abrirFila()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.filaAberta)

        vm.descartar(compra)
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals(InicioViewModel.ERRO_AO_DESCARTAR, estado.erro)
        assertEquals("Não deu certo", estado.erro?.titulo)
        assertEquals("Não foi possível descartar esta compra. Tente de novo.", estado.erro?.mensagem)
        assertEquals(listOf(compra), estado.comprasFila)
        assertTrue(estado.filaAberta)
    }

    @Test fun cancelamentoAoDescartarNaoViraErro() {
        val compra = compraDaFila()
        val fila = FilaFalsa(listOf(compra)).apply { erroAoRemover = CancellationException("saiu da tela") }
        val vm = vmComFilaFalsa(fila, dispatcher)

        vm.descartar(compra)
        scheduler.advanceUntilIdle()

        assertNull(vm.estado.value.erro)
        assertEquals(listOf(compra), vm.estado.value.comprasFila)
    }

    /** `lancar` confere e tira da fila no IO injetado, gravando o gasto como antes. */
    @Test fun lancarNaoTocaAFilaNaThreadPrincipal() {
        val compra = compraDaFila()
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        val diaDaCompra = viagem.dias.first { it.data == dia(5) }
        repo.viagens.value = listOf(viagem)
        val gastosAntes = repo.gastosGravados.size
        val fila = FilaFalsa(listOf(compra))
        val io = despachanteDeFundo()
        try {
            val vm = vmComFilaFalsa(fila, io)
            vm.abrirFila()
            esperarAte("o destino da compra não abriu") { compra.id in vm.estado.value.destinosCompras }
            val leiturasAntes = fila.quantas("ler")

            vm.lancar(compra)
            esperarAte("lancar não gravou nem esvaziou a fila publicada") {
                repo.gastosGravados.size == gastosAntes + 1 &&
                    fila.quantas("contem") == 1 &&
                    fila.quantas("remover") == 1 &&
                    fila.quantas("ler") == leiturasAntes + 1 &&
                    fila.quantidade() == 0 &&
                    vm.estado.value.comprasFila.isEmpty()
            }

            val gravado = repo.gastosGravados.last()
            assertEquals(diaDaCompra.id, gravado.diaId)
            assertEquals(compra.recebidaEm, gravado.criadoEm)
            assertFalse("a fila foi chamada na thread principal", fila.algumaNaPrincipal())
        } finally {
            io.close()
        }
    }

    /** A fila não leu nem para conferir a compra: o gasto não nasce e o diálogo traz a frase dela. */
    @Test fun lancarComContemIlegivelMostraErroSemGravar() {
        val compra = compraDaFila()
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        val gastosAntes = repo.gastosGravados.size
        val fila = FilaFalsa(listOf(compra)).apply { erroAoContem = IOException("falha na leitura") }
        val vm = vmComFilaFalsa(fila, dispatcher)
        vm.abrirFila()
        scheduler.advanceUntilIdle()
        assertTrue(compra.id in vm.estado.value.destinosCompras)

        vm.lancar(compra)
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals("Não foi possível ler esta compra agora. Tente de novo.", estado.erro?.mensagem)
        assertEquals(gastosAntes, repo.gastosGravados.size)
        assertEquals(0, fila.quantas("remover"))
        assertEquals(listOf(compra), estado.comprasFila)
    }

    /** A fila não regravou a remoção: o gasto não nasce e a tela avisa. */
    @Test fun lancarSemConseguirTirarDaFilaMostraErroSemGravar() {
        val compra = compraDaFila()
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        val gastosAntes = repo.gastosGravados.size
        val fila = FilaFalsa(listOf(compra)).apply { resultadoDaRemocao = false }
        val vm = vmComFilaFalsa(fila, dispatcher)
        vm.abrirFila()
        scheduler.advanceUntilIdle()
        assertTrue(compra.id in vm.estado.value.destinosCompras)

        vm.lancar(compra)
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals("Não foi possível lançar esta compra agora. Tente de novo.", estado.erro?.mensagem)
        assertEquals(gastosAntes, repo.gastosGravados.size)
        assertEquals(1, fila.quantas("remover"))
        assertEquals(listOf(compra), estado.comprasFila)
    }

    /** A gravação falhou depois da remoção: a compra volta à fila que a tela relê. */
    @Test fun lancarComGravacaoFalhandoDevolveACompraParaAFila() {
        val compra = compraDaFila()
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        repo.viagens.value = listOf(viagem)
        repo.erroNaProximaEscrita = IOException("falha ao gravar")
        val fila = FilaFalsa(listOf(compra))
        val vm = vmComFilaFalsa(fila, dispatcher)
        vm.abrirFila()
        scheduler.advanceUntilIdle()
        assertTrue(compra.id in vm.estado.value.destinosCompras)

        vm.lancar(compra)
        scheduler.advanceUntilIdle()

        assertEquals(0, repo.gastosGravados.size)
        assertEquals(1, fila.quantas("adicionar"))
        assertEquals(listOf(compra), vm.estado.value.comprasFila)
    }

    @Test fun tocarNaMesmaBarraEsconde() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val dia = vm.estado.value.resumo!!.dias.first()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        assertNull(vm.estado.value.diaTocado)
    }
}
