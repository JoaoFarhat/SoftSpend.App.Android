package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.File
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Banco corrompido/defeituoso durante o uso: o fluxo quebra **depois** de já
 * ter mostrado dados; a tela avisa e preserva o que estava nela. Se a exceção
 * escapar do `viewModelScope`, o teste falha.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ErroDeLeituraDosViewModelsTest {

    @get:Rule val tmp = TemporaryFolder()

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }
    private val escapadas = CopyOnWriteArrayList<Throwable>()
    private var tratadorAnterior: Thread.UncaughtExceptionHandler? = null

    @Before fun preparar() {
        Dispatchers.setMain(dispatcher)
        tratadorAnterior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, erro -> escapadas += erro }
    }

    @After fun limpar() {
        Thread.setDefaultUncaughtExceptionHandler(tratadorAnterior)
        Dispatchers.resetMain()
    }

    /** Fluxo que primeiro entrega [valorInicial] e, no [quebrar], lança como o SQLite quebrado faria. */
    private class FluxoQuebravel<T>(valorInicial: T) {
        private val quebra = CompletableDeferred<Unit>()

        val flow: Flow<T> = flow {
            emit(valorInicial)
            quebra.await()
            throw SQLiteException("página corrompida")
        }

        fun quebrar() {
            quebra.complete(Unit)
        }
    }

    /** Repassa o resto ao fake em memória; só os fluxos do teste são trocados. */
    private class RepositorioComFluxos(
        private val base: Repositorio,
        private val viagens: Flow<List<Viagem>>? = null,
        private val viagem: Flow<Viagem?>? = null,
        private val inicio: Flow<Viagem?>? = null,
        private val gasto: Flow<GastoComViagem?>? = null,
    ) : Repositorio by base {
        override fun observarViagens(): Flow<List<Viagem>> = viagens ?: base.observarViagens()
        override fun observarViagem(cicloId: UUID): Flow<Viagem?> = viagem ?: base.observarViagem(cicloId)
        override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> = inicio ?: base.observarViagemDoInicio(hoje)
        override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> = gasto ?: base.observarGasto(gastoId)
    }

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun viagem() = viagemDeTeste(ida = d(1), volta = d(10))

    private fun gastoComViagem(): GastoComViagem {
        val base = viagem()
        val diaSemGasto = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(diaId = diaSemGasto.id)
        val dia = diaSemGasto.copy(gastos = listOf(gasto))
        val comGasto = base.copy(dias = base.dias.map { if (it.id == dia.id) dia else it })
        return GastoComViagem(gasto, dia, comGasto)
    }

    private fun afirmarErroDeLeitura(erro: () -> MensagemDeErro?) {
        scheduler.advanceUntilIdle()
        assertTrue(
            "exceção escapou do viewModelScope: " + escapadas.joinToString { it::class.simpleName.orEmpty() },
            escapadas.isEmpty(),
        )
        val atual = erro()
        assertEquals(ERRO_LER_DADOS, atual)
        assertEquals("Não deu certo", atual?.titulo)
        assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", atual?.mensagem)
    }

    @Test fun inicioPreservaAViagemEMostraErro() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), inicio = fluxo.flow)
        val vm = InicioViewModel(repo, relogio) {}
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.viagem?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.viagem?.id)
    }

    @Test fun viagensPreservaAsListasEMostraErro() {
        val v = viagem()
        val fluxo = FluxoQuebravel(listOf(v))
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), viagens = fluxo.flow)
        val vm = ViagensViewModel(repo, relogio)
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.agora?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.agora?.id)
    }

    @Test fun detalheViagemPreservaAViagemENaoConclui() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), viagem = fluxo.flow)
        val vm = DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to v.id.toString())),
        )
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.viagem?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.viagem?.id)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun detalheGastoPreservaOGastoENaoConclui() {
        val item = gastoComViagem()
        val fluxo = FluxoQuebravel<GastoComViagem?>(item)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), gasto = fluxo.flow)
        val vm = DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to item.gasto.id.toString())),
            trabalho = dispatcher,
            relogio = relogio,
        )
        scheduler.advanceUntilIdle()
        assertEquals(item.gasto.id, vm.estado.value.gasto?.gasto?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(item.gasto.id, vm.estado.value.gasto?.gasto?.id)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun todosGastosPreservaAViagemEMostraErro() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), inicio = fluxo.flow)
        val vm = TodosGastosViewModel(repo, relogio, SavedStateHandle())
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.viagem?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.viagem?.id)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun novaViagemPreservaOFormularioENaoConclui() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), viagem = fluxo.flow)
        val vm = NovaViagemViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(NovaViagemViewModel.ARG_CICLO_ID to v.id.toString())),
        )
        scheduler.advanceUntilIdle()
        assertNotNull(vm.estado.value.formulario)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertNotNull(vm.estado.value.formulario)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun lancarGastoPreservaAViagemENaoMarcaGastoApagadoOuConcluido() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), viagem = fluxo.flow)
        val vm = LancarGastoViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to v.id.toString())),
        )
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.viagem?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.viagem?.id)
        assertFalse(vm.estado.value.gastoNaoEncontrado)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun fecharViagemPreservaAViagemEMostraErro() {
        val v = viagem()
        val fluxo = FluxoQuebravel<Viagem?>(v)
        val repo = RepositorioComFluxos(FakeRepositorioViagens(), viagem = fluxo.flow)
        val hoje: StateFlow<LocalDate> = MutableStateFlow(d(5))
        val apiSemUso = object : ExportarAPI {
            override suspend fun exportarCiclo(
                cicloId: Long,
                formato: FormatoExportacao,
                gravar: suspend (InputStream, Long) -> File,
            ): File = throw UnsupportedOperationException()
        }
        val vm = FecharViagemViewModel(
            repositorio = repo,
            hoje = hoje,
            api = apiSemUso,
            sincronizar = { Job() },
            pastaCache = tmp.root,
            salvo = SavedStateHandle(mapOf(FecharViagemViewModel.ARG_CICLO_ID to v.id.toString())),
            tetoSync = 1.seconds,
            despachoDeArquivo = dispatcher,
        )
        scheduler.advanceUntilIdle()
        assertEquals(v.id, vm.estado.value.viagem?.id)

        fluxo.quebrar()

        afirmarErroDeLeitura { vm.estado.value.erro }
        assertEquals(v.id, vm.estado.value.viagem?.id)
        assertTrue(vm.estado.value.podeGerar)
    }
}
