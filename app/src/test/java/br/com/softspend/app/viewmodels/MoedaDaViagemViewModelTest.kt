package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.scenes.rotuloMoedaDaViagem
import br.com.softspend.app.scenes.textoMoedaDaViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** "Moeda da viagem" ao criar e ao editar (padrão Real), o `campoMoeda` do `NewCicloView.swift`. */
@OptIn(ExperimentalCoroutinesApi::class)
class MoedaDaViagemViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(
            relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
            fuso = { ZoneId.of("America/Sao_Paulo") },
        )
    }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun nova(salvo: SavedStateHandle = SavedStateHandle()) =
        NovaViagemViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }

    @Test fun novaViagemComecaEmReais() {
        assertEquals("BRL", nova().estado.value.formulario!!.moeda)
    }

    @Test fun criarViagemLevaAMoedaEscolhida() {
        val vm = nova()
        vm.mudarDestino("Lisboa")
        vm.editarDiaria("450")
        vm.escolherMoeda("EUR")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals("EUR", repo.viagensGravadas.single().moeda)
    }

    @Test fun moedaForaDaListaViraReal() {
        val vm = nova()
        vm.escolherMoeda("XYZ")
        assertEquals("BRL", vm.estado.value.formulario!!.moeda)
    }

    @Test fun editarAbreComAMoedaDaViagemESalvaATrocada() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10)).copy(backendId = 10L, moeda = "USD")
        repo.viagens.value = listOf(viagem)
        val salvo = SavedStateHandle().also { it[NovaViagemViewModel.ARG_CICLO_ID] = viagem.id.toString() }
        val vm = NovaViagemViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        assertEquals("USD", vm.estado.value.formulario!!.moeda)

        vm.escolherMoeda("EUR")
        vm.salvar()
        scheduler.advanceUntilIdle()
        val gravada = repo.viagensGravadas.single()
        assertEquals(viagem.id, gravada.cicloId)
        assertEquals("EUR", gravada.moeda)
    }

    @Test fun moedaVoltaDepoisDoProcessoMorto() {
        val salvo = SavedStateHandle()
        nova(salvo).escolherMoeda("ARS")
        assertEquals("ARS", nova(salvo).estado.value.formulario!!.moeda)
    }

    @Test fun textosDoCampo() {
        assertEquals("Euro (€)", textoMoedaDaViagem("EUR"))
        assertEquals("Real (R$)", textoMoedaDaViagem("BRL"))
        assertEquals("Moeda da viagem, Euro", rotuloMoedaDaViagem("EUR"))
        assertEquals("Moeda da viagem, Real", rotuloMoedaDaViagem("BRL"))
    }
}
