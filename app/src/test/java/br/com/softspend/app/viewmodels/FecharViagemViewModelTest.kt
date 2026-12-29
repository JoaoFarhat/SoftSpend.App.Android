package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
 * Fechar viagem (docs/telas-android.md §9.4): os casos de
 * `ExportarComPendenciasTests` do iOS (sem o "sem acesso", que é da fase 8),
 * mais "sem internet", "sem backendId" e "sair da tela cancela a geração".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class FecharViagemViewModelTest {

    @get:Rule val tmp = TemporaryFolder()

    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val hoje = MutableStateFlow(LocalDate.of(2026, 7, 30))

    /** O escopo do `SyncManager` (não é o da tela: cancelar a tela não cancela o sync). */
    private val escopoDoSync = CoroutineScope(StandardTestDispatcher(scheduler))
    private var chamadasSync = 0
    private var aoSincronizar: suspend () -> Unit = {}
    private var ultimoSync: Job? = null
    private val sincronizar: () -> Job = {
        chamadasSync++
        escopoDoSync.launch { aoSincronizar() }.also { ultimoSync = it }
    }

    private class ExportarFalso : ExportarAPI {
        val chamadas = mutableListOf<Pair<Long, FormatoExportacao>>()
        var resposta: suspend () -> ByteArray = { byteArrayOf(0x25, 0x50, 0x44, 0x46) }
        override suspend fun exportarCiclo(
            cicloId: Long,
            formato: FormatoExportacao,
            gravar: suspend (InputStream, Long) -> File,
        ): File {
            chamadas += cicloId to formato
            val bytes = resposta()
            return gravar(ByteArrayInputStream(bytes), bytes.size.toLong())
        }
    }

    private val api = ExportarFalso()

    private val viagem: Viagem = viagemDeTeste(
        titulo = "Cuiabá, MT",
        ida = LocalDate.of(2026, 7, 1),
        volta = LocalDate.of(2026, 7, 3),
        total = BigDecimal("1350"),
        diaria = BigDecimal("450"),
    ).copy(backendId = 42)

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun abrir(v: Viagem = viagem): FecharViagemViewModel {
        repo.viagens.value = listOf(v)
        return abrirCom(repo, v)
    }

    private fun abrirCom(repositorio: Repositorio, v: Viagem): FecharViagemViewModel =
        FecharViagemViewModel(
            repositorio = repositorio,
            hoje = hoje,
            api = api,
            sincronizar = sincronizar,
            pastaCache = tmp.root,
            salvo = SavedStateHandle(mapOf(FecharViagemViewModel.ARG_CICLO_ID to v.id.toString())),
            tetoSync = 20.seconds,
            despachoDeArquivo = StandardTestDispatcher(scheduler),
        ).also { scheduler.advanceUntilIdle() }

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

    /** A viagem do teste com um gasto de R$ 30 no primeiro dia. */
    private fun viagemComUmGasto(): Viagem {
        val dia = viagem.dias[0]
        return viagem.copy(
            dias = listOf(dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id)))) + viagem.dias.drop(1),
        )
    }

    // MARK: Resumo e checklist

    @Test fun resumoEChecklistDaViagem() {
        val dia = viagem.dias[0]
        val comGastos = viagem.copy(
            dias = listOf(
                dia.copy(
                    gastos = listOf(
                        gastoDeTeste(valor = BigDecimal("500"), diaId = dia.id, comComprovante = true),
                        gastoDeTeste(valor = BigDecimal("30"), diaId = dia.id, comComprovante = true),
                        gastoDeTeste(valor = BigDecimal("20"), diaId = dia.id, comComprovante = false),
                    ),
                ),
            ) + viagem.dias.drop(1),
        )

        val e = abrir(comGastos).estado.value

        assertEquals("Cuiabá, 1 a 3 de julho", e.cidadeEPeriodo)
        assertEquals(0, BigDecimal("550").compareTo(e.gastoTotal))
        assertEquals("Sobrou R$ 800. Um dia passou da diária.", e.frase)
        assertEquals(3, e.totalGastos)
        assertEquals(2, e.comFoto)
        assertEquals(1, e.semFoto)
        assertEquals(FormatoExportacao.PDF, e.formato)
        assertTrue(e.podeGerar)
    }

    @Test fun viagemApagadaDesligaOGerar() {
        val vm = abrir()
        repo.viagens.value = emptyList()
        scheduler.advanceUntilIdle()

        assertNull(vm.estado.value.viagem)
        assertEquals("Viagem", vm.estado.value.cidadeEPeriodo)
        assertFalse(vm.estado.value.podeGerar)
        vm.exportar()
        scheduler.advanceUntilIdle()
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val v = viagemComUmGasto()
            repo.viagens.value = listOf(v)
            val quebrado = RepositorioComViagemQuebrada(repo, v, emitirAntesDeQuebrar = false)
            val vm = abrirCom(quebrado, v)

            val falha = vm.estado.value
            assertTrue(falha.leituraFalhou)
            assertNull(falha.viagem)
            assertEquals(ERRO_LER_DADOS, falha.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", falha.erro?.mensagem)

            vm.erroLido()
            assertNull(vm.estado.value.erro)
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(v.id, recuperado.viagem?.id)
            assertEquals("Cuiabá, 1 a 3 de julho", recuperado.cidadeEPeriodo)
            assertEquals(0, BigDecimal("30").compareTo(recuperado.gastoTotal))
            assertEquals(1, recuperado.totalGastos)
            assertTrue(recuperado.podeGerar)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoPreservaResumoETentaDeNovo() {
        semExcecaoEscapada {
            val v = viagemComUmGasto()
            repo.viagens.value = listOf(v)
            val quebrado = RepositorioComViagemQuebrada(repo, v, emitirAntesDeQuebrar = true)
            val vm = abrirCom(quebrado, v)

            val falha = vm.estado.value
            assertTrue(falha.leituraFalhou)
            assertEquals(v.id, falha.viagem?.id)
            assertEquals("Cuiabá, 1 a 3 de julho", falha.cidadeEPeriodo)
            assertEquals(1, falha.totalGastos)
            assertEquals(ERRO_LER_DADOS, falha.erro)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals(v.id, recuperado.viagem?.id)
            assertEquals("Cuiabá, 1 a 3 de julho", recuperado.cidadeEPeriodo)
            assertEquals(0, BigDecimal("30").compareTo(recuperado.gastoTotal))
            assertEquals(1, recuperado.totalGastos)
            assertTrue(recuperado.podeGerar)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    // MARK: ExportarComPendenciasTests

    @Test fun viagemTodaEnviadaExportaSemSync() {
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(0, chamadasSync)
        assertEquals(listOf(42L to FormatoExportacao.PDF), api.chamadas)
        val pronto = vm.estado.value.arquivoPronto
        assertNotNull(pronto)
        assertEquals("relatorio_Cuiabá-MT.pdf", pronto!!.arquivo.name)
        assertEquals("relatorios", pronto.arquivo.parentFile!!.name)
        assertArrayEquals(byteArrayOf(0x25, 0x50, 0x44, 0x46), pronto.arquivo.readBytes())
        assertFalse(vm.estado.value.exportando)

        // A folha abriu: o arquivo sai do estado (não abre de novo).
        vm.compartilhamentoAberto()
        assertNull(vm.estado.value.arquivoPronto)
    }

    @Test fun gastoPendenteEnviadoNoSyncExportaUmaVez() {
        var pendentes = 1
        repo.alteracoesNaoEnviadas = { pendentes }
        aoSincronizar = { delay(2_000); pendentes = 0 }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadasSync)
        assertEquals(1, api.chamadas.size)
        assertNotNull(vm.estado.value.arquivoPronto)
        assertNull(vm.estado.value.pendencias)
    }

    @Test fun syncQueNaoResolveDevolvePendenciasSemExportar() {
        repo.alteracoesNaoEnviadas = { 2 }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadasSync)
        assertTrue(api.chamadas.isEmpty())
        assertEquals(2, vm.estado.value.pendencias)
        // O botão não fica girando atrás do diálogo.
        assertFalse(vm.estado.value.exportando)
        assertNull(vm.estado.value.arquivoPronto)
    }

    @Test fun syncTravadoDevolvePendenciasDepoisDoTeto() {
        repo.alteracoesNaoEnviadas = { 1 }
        aoSincronizar = { awaitCancellation() }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceTimeBy(19_000)
        scheduler.runCurrent()
        assertTrue(vm.estado.value.exportando)
        assertNull(vm.estado.value.pendencias)

        scheduler.advanceTimeBy(2_000)
        scheduler.runCurrent()

        assertEquals(1, vm.estado.value.pendencias)
        assertFalse(vm.estado.value.exportando)
        assertTrue(api.chamadas.isEmpty())
        // A espera desistiu, mas o sync segue sozinho: nunca é cancelado pela tela.
        assertTrue(ultimoSync!!.isActive)
    }

    @Test fun aceitarPendenciasExportaSemSync() {
        repo.alteracoesNaoEnviadas = { 1 }
        val vm = abrir()
        vm.exportar()
        scheduler.advanceUntilIdle()
        assertEquals(1, vm.estado.value.pendencias)
        assertEquals(1, chamadasSync)

        // "Gerar assim mesmo".
        vm.exportar(aceitarPendencias = true)
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadasSync)
        assertEquals(1, api.chamadas.size)
        assertNotNull(vm.estado.value.arquivoPronto)
        assertNull(vm.estado.value.pendencias)
    }

    @Test fun cancelarPendenciasNaoGera() {
        repo.alteracoesNaoEnviadas = { 1 }
        val vm = abrir()
        vm.exportar()
        scheduler.advanceUntilIdle()

        vm.cancelarPendencias()

        assertNull(vm.estado.value.pendencias)
        assertTrue(api.chamadas.isEmpty())
    }

    // MARK: Sem backendId

    @Test fun semBackendIdDepoisDoSyncMostraOErroDoIOS() {
        val vm = abrir(viagem.copy(backendId = null))

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadasSync)
        assertTrue(api.chamadas.isEmpty())
        assertEquals("Erro", vm.estado.value.erro?.titulo)
        assertEquals("A viagem ainda não foi enviada. Conecte-se à internet e tente de novo.", vm.estado.value.erro?.mensagem)
        assertFalse(vm.estado.value.exportando)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun backendIdQueChegaNoSyncExportaComEle() {
        val semId = viagem.copy(backendId = null)
        aoSincronizar = { repo.viagens.value = listOf(semId.copy(backendId = 77)) }
        val vm = abrir(semId)

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(listOf(77L to FormatoExportacao.PDF), api.chamadas)
        assertNotNull(vm.estado.value.arquivoPronto)
    }

    // MARK: Erros

    @Test fun semInternetMostraSemConexao() {
        api.resposta = { throw UnknownHostException("softspend.com.br") }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals("Sem conexão", vm.estado.value.erro?.titulo)
        assertEquals("Você precisa estar online para exportar o relatório.", vm.estado.value.erro?.mensagem)
        assertFalse(vm.estado.value.exportando)
        assertNull(vm.estado.value.arquivoPronto)
    }

    /** Fase 4: o 403 de assinatura é o diálogo de erro comum (a fase 8 troca por abrir os planos). */
    @Test fun semAssinaturaMostraODialogoDeErroComum() {
        api.resposta = { throw APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "req-9", 403) }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals("Erro", vm.estado.value.erro?.titulo)
        assertEquals("req-9", vm.estado.value.erro?.requestId)
    }

    // MARK: Formato, toque duplo e sair da tela

    @Test fun csvEscolhidoVaiNoPedidoENoNome() {
        val vm = abrir()
        vm.escolherFormato(FormatoExportacao.CSV)

        vm.exportar()
        scheduler.advanceUntilIdle()

        assertEquals(listOf(42L to FormatoExportacao.CSV), api.chamadas)
        assertEquals("relatorio_Cuiabá-MT.csv", vm.estado.value.arquivoPronto?.arquivo?.name)
        assertEquals(FormatoExportacao.CSV, vm.estado.value.arquivoPronto?.formato)
    }

    @Test fun segundoToqueEnquantoGeraNaoExportaDeNovo() {
        val segurar = CompletableDeferred<ByteArray>()
        api.resposta = { segurar.await() }
        val vm = abrir()

        vm.exportar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.exportando)
        vm.exportar()
        segurar.complete(byteArrayOf(1))
        scheduler.advanceUntilIdle()

        assertEquals(1, api.chamadas.size)
    }

    @Test fun sairDaTelaCancelaENaoEscreveMaisNoEstado() {
        val segurar = CompletableDeferred<ByteArray>()
        api.resposta = { segurar.await() }
        val vm = abrir()
        vm.exportar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.exportando)

        vm.sairDaTela()
        assertFalse(vm.estado.value.exportando)

        // A resposta chega depois: a corrotina cancelada não grava nem abre a folha.
        segurar.complete(byteArrayOf(1))
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.arquivoPronto)
        assertNull(vm.estado.value.erro)
        assertFalse(vm.estado.value.exportando)
        assertFalse(tmp.root.resolve("relatorios").exists())
    }
}
