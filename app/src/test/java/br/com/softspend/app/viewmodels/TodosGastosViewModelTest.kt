package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FiltroGastos
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.7 de `docs/telas-android.md` (ViewModel): a viagem do Início na raiz da
 * aba e a do `cicloId` quando vem de outra tela, o filtro da rota, a busca,
 * "Sem foto (N)" e os dois vazios.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class TodosGastosViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    /** A viagem de agora (1 a 10/07) com "Café" sem foto no dia 2 e "Táxi" no dia 3. */
    private fun agora(): Viagem {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(10))
        return base.copy(
            dias = base.dias.map { dia ->
                when (dia.data) {
                    d(2) -> dia.copy(gastos = listOf(gastoDeTeste(titulo = "Café", valor = BigDecimal("12"), diaId = dia.id, comComprovante = false)))
                    d(3) -> dia.copy(gastos = listOf(gastoDeTeste(titulo = "Táxi", diaId = dia.id).copy(categoria = Categoria.TRANSPORTE)))
                    else -> dia
                }
            },
        )
    }

    private val outra = viagemDeTeste(titulo = "Recife, PE", ida = d(20), volta = d(22))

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

    /** A primeira leitura da viagem do `cicloId` quebra como o SQLite; na seguinte volta ao normal. */
    private class RepositorioComViagemQuebrada(
        private val base: Repositorio,
        private val viagem: Viagem,
    ) : Repositorio by base {
        var chamadasObservarViagem = 0

        override fun observarViagem(cicloId: UUID): Flow<Viagem?> {
            chamadasObservarViagem++
            if (chamadasObservarViagem > 1) return base.observarViagem(cicloId)
            return flow {
                emit(viagem)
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

    private fun abrir(vararg args: Pair<String, String?>): TodosGastosViewModel {
        repo.viagens.value = listOf(outra, agora())
        return TodosGastosViewModel(repo, relogio, SavedStateHandle(mapOf(*args))).also { scheduler.advanceUntilIdle() }
    }

    @Test fun raizDaAbaMostraAViagemDoInicio() {
        val e = abrir().estado.value
        assertEquals("Cuiabá, MT", e.viagem?.titulo)
        assertEquals("Cuiabá · 1 a 10 de julho", e.subtitulo)
        assertEquals(listOf(d(3), d(2)), e.secoes.map { it.data })
        assertEquals(1, e.semFoto)
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = agora()
            repo.viagens.value = listOf(outra, viagem)
            val quebrado = RepositorioComInicioQuebrado(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = TodosGastosViewModel(quebrado, relogio, SavedStateHandle())
            scheduler.advanceUntilIdle()

            val falha = vm.estado.value
            assertFalse(falha.carregando)
            assertTrue(falha.leituraFalhou)
            assertNull(falha.viagem)
            assertEquals(ERRO_LER_DADOS, falha.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", falha.erro?.mensagem)

            vm.erroLido()
            assertNull(vm.estado.value.erro)
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.carregando)
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.viagem?.id)
            assertEquals(listOf("Táxi", "Café"), recuperado.secoes.flatMap { it.gastos }.map { it.titulo })
            assertEquals(2, quebrado.chamadasObservarInicio)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoPreservaAViagemETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = agora()
            repo.viagens.value = listOf(outra, viagem)
            val quebrado = RepositorioComInicioQuebrado(repo, viagem, emitirAntesDeQuebrar = true)
            val vm = TodosGastosViewModel(quebrado, relogio, SavedStateHandle())
            scheduler.advanceUntilIdle()

            val falha = vm.estado.value
            assertFalse(falha.carregando)
            assertTrue(falha.leituraFalhou)
            assertEquals(viagem.id, falha.viagem?.id)
            assertEquals(2, falha.secoes.size)
            assertEquals(ERRO_LER_DADOS, falha.erro)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.viagem?.id)
            assertEquals(2, recuperado.secoes.size)
            assertEquals(2, quebrado.chamadasObservarInicio)
        }
    }

    /** A lista embutida no Detalhe lê por `observarViagem`; o "Tentar de novo" recomeça esse fluxo. */
    @Test fun erroDoBancoComCicloIdTentaDeNovo() {
        semExcecaoEscapada {
            repo.viagens.value = listOf(outra)
            val quebrado = RepositorioComViagemQuebrada(repo, outra)
            val vm = TodosGastosViewModel(
                quebrado,
                relogio,
                SavedStateHandle(mapOf(TodosGastosViewModel.ARG_CICLO_ID to outra.id.toString())),
            )
            scheduler.advanceUntilIdle()

            assertTrue(vm.estado.value.leituraFalhou)
            assertEquals(ERRO_LER_DADOS, vm.estado.value.erro)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            assertFalse(vm.estado.value.leituraFalhou)
            assertEquals(outra.id, vm.estado.value.viagem?.id)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    @Test fun comCicloIdMostraAquelaViagem() {
        val e = abrir(TodosGastosViewModel.ARG_CICLO_ID to outra.id.toString()).estado.value
        assertEquals("Recife, PE", e.viagem?.titulo)
        assertTrue(e.secoes.isEmpty())
        assertEquals("Nenhum gasto aqui", e.textoVazio)
    }

    @Test fun filtroDaRotaSemComprovante() {
        val e = abrir(TodosGastosViewModel.ARG_FILTRO to "sem_comprovante").estado.value
        assertEquals(FiltroGastos.SemComprovante, e.filtro)
        assertEquals(listOf("Café"), e.secoes.flatMap { it.gastos }.map { it.titulo })
    }

    @Test fun semFotoAlternaComTodos() {
        val vm = abrir()
        vm.alternarSemFoto()
        assertEquals(FiltroGastos.SemComprovante, vm.estado.value.filtro)
        vm.alternarSemFoto()
        assertEquals(FiltroGastos.Todos, vm.estado.value.filtro)
    }

    @Test fun categoriaEscolhidaEMostrarTodos() {
        val vm = abrir()
        vm.escolherCategoria(Categoria.TRANSPORTE)
        assertEquals(Categoria.TRANSPORTE, vm.estado.value.categoriaEscolhida)
        assertEquals(listOf("Táxi"), vm.estado.value.secoes.flatMap { it.gastos }.map { it.titulo })
        vm.mostrarTodos()
        assertNull(vm.estado.value.categoriaEscolhida)
        assertEquals(2, vm.estado.value.secoes.size)
    }

    @Test fun filtroSemResultadoMostraNenhumGastoAqui() {
        val vm = abrir()
        vm.escolherCategoria(Categoria.COMPRAS)
        assertTrue(vm.estado.value.secoes.isEmpty())
        assertEquals("Nenhum gasto aqui", vm.estado.value.textoVazio)
    }

    @Test fun buscaSemResultadoMostraNenhumGastoEncontrado() {
        val vm = abrir()
        vm.mudarBusca("cafe")
        assertEquals(listOf("Café"), vm.estado.value.secoes.flatMap { it.gastos }.map { it.titulo })
        vm.mudarBusca("hotel")
        assertTrue(vm.estado.value.secoes.isEmpty())
        assertEquals("Nenhum gasto encontrado", vm.estado.value.textoVazio)
        vm.limparBusca()
        assertEquals("", vm.estado.value.busca)
        assertEquals(2, vm.estado.value.secoes.size)
    }

    /** O "Sem foto (N)" conta a viagem inteira, sem a busca nem o filtro. */
    @Test fun contagemSemFotoNaoDependeDoFiltro() {
        val vm = abrir()
        vm.mudarBusca("táxi")
        vm.escolherCategoria(Categoria.TRANSPORTE)
        assertEquals(1, vm.estado.value.semFoto)
    }

    @Test fun gastoLancadoEntraNaLista() {
        val vm = abrir()
        val v = agora()
        val dia5 = v.dias.first { it.data == d(5) }
        repo.viagens.value = listOf(
            outra,
            v.copy(dias = v.dias.map { if (it.id == dia5.id) it.copy(gastos = listOf(gastoDeTeste(titulo = "Jantar", diaId = dia5.id))) else it }),
        )
        scheduler.advanceUntilIdle()
        assertEquals(d(5), vm.estado.value.secoes.first().data)
    }

    @Test fun filtroEBuscaSobrevivemARecriacao() {
        repo.viagens.value = listOf(agora())
        val salvo = SavedStateHandle()
        val vm = TodosGastosViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        vm.alternarSemFoto()
        vm.mudarBusca("caf")
        val recriado = TodosGastosViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        assertEquals(FiltroGastos.SemComprovante, recriado.estado.value.filtro)
        assertEquals("caf", recriado.estado.value.busca)
    }
}
