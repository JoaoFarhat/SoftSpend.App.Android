package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ErroLeituraDaViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.viagemDeTeste
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
 * Detalhe da viagem (§7.7): `abrirViagem` ao abrir (sem trocar a do Início),
 * o título "Excluir {Cidade}?" e o excluir com sucesso e com falha.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class DetalheViagemViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val viagem = viagemDeTeste(titulo = "Cuiabá, MT", ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 3))

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    /** A primeira leitura da viagem quebra como o SQLite; na seguinte o repositório volta ao normal. */
    private class RepositorioComViagemQuebrada(
        private val base: Repositorio,
        private val viagem: Viagem,
        private val emitirAntesDeQuebrar: Boolean,
    ) : Repositorio by base {
        var chamadasObservarViagem = 0

        override fun observarViagem(cicloId: UUID): Flow<Viagem?> {
            chamadasObservarViagem++
            if (chamadasObservarViagem > 1) return base.observarViagem(cicloId)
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

    private fun abrir(repositorio: Repositorio = repo): DetalheViagemViewModel {
        repo.viagens.value = listOf(viagem)
        return DetalheViagemViewModel(repositorio, SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())))
            .also { scheduler.advanceUntilIdle() }
    }

    @Test fun abrirLeOsDiasDaViagemNoServidor() {
        val vm = abrir()
        assertEquals(listOf(viagem.id), repo.viagensAbertas)
        assertEquals(viagem.id, vm.estado.value.viagem?.id)
        assertFalse(vm.estado.value.carregando)
    }

    /** Viagem compartilhada: cada volta do app ao primeiro plano relê a viagem aberta (a regra do iPhone). */
    @Test fun voltarParaOPrimeiroPlanoReleAViagem() {
        val voltas = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        repo.viagens.value = listOf(viagem)
        DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
            voltas,
        )
        scheduler.advanceUntilIdle()
        assertEquals(listOf(viagem.id), repo.viagensAbertas)

        voltas.tryEmit(Unit)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(viagem.id, viagem.id), repo.viagensAbertas)
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val quebrado = RepositorioComViagemQuebrada(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = abrir(quebrado)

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
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoPreservaAViagemETentaDeNovo() {
        semExcecaoEscapada {
            val quebrado = RepositorioComViagemQuebrada(repo, viagem, emitirAntesDeQuebrar = true)
            val vm = abrir(quebrado)

            val falha = vm.estado.value
            assertFalse(falha.carregando)
            assertTrue(falha.leituraFalhou)
            assertEquals(viagem.id, falha.viagem?.id)
            assertEquals(ERRO_LER_DADOS, falha.erro)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.carregando)
            assertFalse(recuperado.leituraFalhou)
            assertEquals(viagem.id, recuperado.viagem?.id)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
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
        assertEquals("Erro inesperado", vm.estado.value.erro?.mensagem)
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
