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

    @Test fun erroDoBancoNaPrimeiraLeituraEncerraOCarregando() {
        val quebrado = object : Repositorio by repo {
            override fun observarViagemDoInicio(hoje: Flow<LocalDate>) = flow<Viagem?> {
                throw SQLiteException("página corrompida")
            }
        }

        val vm = TodosGastosViewModel(quebrado, relogio, SavedStateHandle())
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertFalse(e.carregando)
        assertEquals(ERRO_LER_DADOS, e.erro)
        assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", e.erro?.mensagem)

        vm.erroLido()
        assertNull(vm.estado.value.erro)
        assertFalse(vm.estado.value.carregando)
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
