package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ErroLeituraDaViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.viagemDeTeste
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/**
 * Detalhe da viagem (§7.7): `abrirViagem` ao abrir (sem trocar a do Início),
 * o título "Excluir {Cidade}?" e o excluir com sucesso e com falha.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetalheViagemViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val viagem = viagemDeTeste(titulo = "Cuiabá, MT", ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 3))

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun abrir(): DetalheViagemViewModel {
        repo.viagens.value = listOf(viagem)
        return DetalheViagemViewModel(repo, SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())))
            .also { scheduler.advanceUntilIdle() }
    }

    @Test fun abrirLeOsDiasDaViagemNoServidor() {
        val vm = abrir()
        assertEquals(listOf(viagem.id), repo.viagensAbertas)
        assertEquals(viagem.id, vm.estado.value.viagem?.id)
    }

    /** Falha ao ler os dias sem nada da viagem no aparelho: a frase de rede vira o diálogo (§6.3). */
    @Test fun falhaAoAbrirSemDiasLocaisMostraAErroDeRede() {
        repo.erroNaAbertura = ErroLeituraDaViagem()
        val vm = abrir()
        assertEquals(AuthService.SEM_CONEXAO, vm.estado.value.erro?.mensagem)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun tituloDoExcluirComACidade() {
        assertEquals("Excluir Cuiabá?", abrir().estado.value.tituloExcluir)
        assertEquals("Excluir viagem?", EstadoDetalheViagem().tituloExcluir)
    }

    @Test fun excluirPedeConfirmacaoEVolta() {
        val vm = abrir()
        vm.pedirExcluir()
        assertTrue(vm.estado.value.confirmandoExcluir)
        vm.confirmarExcluir()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.concluido)
        assertTrue(repo.viagens.value.isEmpty())
    }

    @Test fun cancelarNaoExclui() {
        val vm = abrir()
        vm.pedirExcluir()
        vm.cancelarExcluir()
        assertFalse(vm.estado.value.confirmandoExcluir)
        assertEquals(1, repo.viagens.value.size)
    }

    @Test fun excluirComFalhaMostraODialogoDeErro() {
        val vm = abrir()
        repo.erroNaProximaEscrita = IllegalStateException("Erro no servidor")
        vm.pedirExcluir()
        vm.confirmarExcluir()
        scheduler.advanceUntilIdle()
        assertEquals("Erro", vm.estado.value.erro?.titulo)
        assertEquals("Erro no servidor", vm.estado.value.erro?.mensagem)
        assertFalse(vm.estado.value.concluido)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    /** Viagem apagada (no sync ou em outro aparelho): o menu de ações some. */
    @Test fun viagemApagadaSomeDoEstado() {
        val vm = abrir()
        repo.viagens.value = emptyList()
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.viagem)
        vm.pedirExcluir()
        assertFalse(vm.estado.value.confirmandoExcluir)
    }
}
