package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.rotuloCompartilhada
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ErroLeituraDaViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.ParticipantesDaViagem
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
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

    /** "Remover" e "Sair" sem servidor: registra as chamadas e, no remover, reflete a releitura da viagem. */
    private class ParticipantesFalsos : ParticipantesDaViagem {
        val chamadas = mutableListOf<String>()
        var aoRemover: () -> Unit = {}

        override suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String) {
            chamadas += "REMOVER $cicloBackendId $userId"
            aoRemover()
        }

        override suspend fun sairDaViagem(cicloId: UUID, cicloBackendId: Long, meuId: String) {
            chamadas += "SAIR $cicloBackendId $meuId"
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

    private fun abrirCompartilhada(
        v: Viagem,
        meuId: String?,
        servidor: ParticipantesDaViagem,
    ): DetalheViagemViewModel {
        repo.viagens.value = listOf(v)
        return DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to v.id.toString())),
            usuarioId = { meuId },
            participantes = servidor,
        ).also { scheduler.advanceUntilIdle() }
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

    /** Sessão sendo encerrada: sem id não há DELETE; a saída falha visível, sem rede e sem tirar a viagem. */
    @Test fun sairComMeuIdNuloMostraErroSemChamarApiNemTirarViagem() {
        val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
        val eu = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)
        val v = viagem.copy(backendId = 42, papel = PapelNaViagem.CONVIDADO, membros = listOf(dono, eu))
        val servidor = ParticipantesFalsos()
        val vm = abrirCompartilhada(v, meuId = null, servidor)

        vm.pedirSair()
        assertTrue(vm.estado.value.confirmandoSair)
        vm.confirmarSair()
        scheduler.advanceUntilIdle()

        assertEquals("Erro inesperado", vm.estado.value.erro?.mensagem)
        assertTrue(servidor.chamadas.isEmpty())
        assertTrue(repo.viagens.value.any { it.id == v.id })
        assertFalse(vm.estado.value.concluido)
        assertFalse(vm.estado.value.mexendoNosMembros)
    }

    /** O 404 já contado pelo serviço chega aqui como remoção feita: o dono fica explicado e sem erro. */
    @Test fun removerOUltimoConvidadoComO404JaContadoMostraSoVoceSemErro() {
        val dono = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
        val bia = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)
        val v = viagem.copy(backendId = 42, papel = PapelNaViagem.DONO, membros = listOf(dono, bia))
        val servidor = ParticipantesFalsos()
        val vm = abrirCompartilhada(v, meuId = dono.id, servidor)
        servidor.aoRemover = {
            repo.viagens.value = listOf(v.copy(membros = listOf(dono)))
        }

        vm.pedirRemover(bia)
        vm.confirmarRemover()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("REMOVER 42 conv-1"), servidor.chamadas)
        val estado = vm.estado.value
        assertEquals(listOf(dono.id), estado.participantes.map { it.id })
        assertTrue(estado.ficouSozinho)
        assertNull(estado.erro)
        assertEquals("Só você está nesta viagem.", estado.avisoSozinho)
        assertNull(rotuloCompartilhada(estado.viagem!!))
    }

    // region A reembolsar

    /** A [viagem] com estes gastos espalhados pelos dias (um por dia, em ordem). */
    private fun comGastos(vararg gastos: (UUID) -> Gasto): Viagem = viagem.copy(
        dias = viagem.dias.mapIndexed { i, dia ->
            dia.copy(gastos = gastos.filterIndexed { j, _ -> j % viagem.dias.size == i }.map { it(dia.id) })
        },
    )

    private fun marcado(valor: String, marca: QuemPagou?): (UUID) -> Gasto =
        { diaId -> gastoDeTeste(valor = BigDecimal(valor), diaId = diaId).copy(quemPagou = marca) }

    private fun abrirCom(v: Viagem, meuId: String? = null): DetalheViagemViewModel {
        repo.viagens.value = listOf(v)
        return DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to v.id.toString())),
            usuarioId = { meuId },
        ).also { scheduler.advanceUntilIdle() }
    }

    @Test fun aReembolsarApareceComMarcasESomaSoOProprioBolso() {
        val v = comGastos(
            marcado("100.50", QuemPagou.PROPRIO),
            marcado("22.95", QuemPagou.PROPRIO),
            marcado("300", QuemPagou.EMPRESA),
            marcado("40", null),
        )
        assertEquals("A reembolsar: R$ 123,45", abrirCom(v).estado.value.textoAReembolsar)
    }

    @Test fun aReembolsarSomeSemNenhumaMarca() {
        val v = comGastos(marcado("100", null), marcado("50", null))
        assertNull(abrirCom(v).estado.value.textoAReembolsar)
        assertNull("viagem sem gastos", abrirCom(viagem).estado.value.textoAReembolsar)
    }

    @Test fun aReembolsarSoComEmpresaMostraZero() {
        val v = comGastos(marcado("300", QuemPagou.EMPRESA))
        assertEquals("A reembolsar: R$ 0,00", abrirCom(v).estado.value.textoAReembolsar)
    }

    /** Gasto em euro entra pelo valor em reais (o que conta no total), nunca pelo valor em euro. */
    @Test fun aReembolsarSomaOValorEmReaisDeGastoEmEuro() {
        val emEuro: (UUID) -> Gasto = { diaId ->
            gastoDeTeste(valor = BigDecimal("62.10"), diaId = diaId, moedaOriginal = "EUR")
                .copy(valorOriginal = BigDecimal("10"), cotacao = BigDecimal("6.21"), quemPagou = QuemPagou.PROPRIO)
        }
        val v = comGastos(emEuro, marcado("10", QuemPagou.PROPRIO))
        assertEquals("A reembolsar: R$ 72,10", abrirCom(v).estado.value.textoAReembolsar)
    }

    private val donoReembolso = MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO)
    private val convReembolso = MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO)

    private fun marcadoPor(valor: String, autor: String?, backendId: Long? = 900): (UUID) -> Gasto =
        { diaId ->
            gastoDeTeste(valor = BigDecimal(valor), diaId = diaId)
                .copy(quemPagou = QuemPagou.PROPRIO, lancadoPor = autor, backendId = backendId)
        }

    /** A viagem com dona e convidado; [papel] é o de quem está logada neste aparelho. */
    private fun compartilhada(papel: String, v: Viagem): Viagem =
        v.copy(papel = papel, membros = listOf(donoReembolso, convReembolso))

    /** Na viagem compartilhada, cada pessoa vê a soma só dos gastos que ela lançou. */
    @Test fun aReembolsarNaViagemCompartilhadaSomaSoOsMeus() {
        val v = comGastos(
            marcadoPor("20", "dono-1"),
            marcadoPor("5", "conv-1"),
        )
        val daDona = compartilhada(PapelNaViagem.DONO, v)
        val doConvidado = compartilhada(PapelNaViagem.CONVIDADO, v)

        assertEquals("A reembolsar: R$ 5,00", abrirCom(doConvidado, meuId = "conv-1").estado.value.textoAReembolsar)
        assertEquals("A reembolsar: R$ 20,00", abrirCom(daDona, meuId = "dono-1").estado.value.textoAReembolsar)
    }

    /** Gasto marcado só por outra pessoa não faz a linha aparecer para mim. */
    @Test fun aReembolsarSomeQuandoSoOutraPessoaMarcou() {
        val soDoDono = compartilhada(PapelNaViagem.CONVIDADO, comGastos(marcadoPor("20", "dono-1")))
        val soDoConvidado = compartilhada(PapelNaViagem.DONO, comGastos(marcadoPor("5", "conv-1")))

        assertNull(abrirCom(soDoDono, meuId = "conv-1").estado.value.textoAReembolsar)
        assertNull(abrirCom(soDoConvidado, meuId = "dono-1").estado.value.textoAReembolsar)
    }

    /** No convidado, gasto antigo sem `lancadoPor` é da dona; só o ainda não enviado deste aparelho é meu. */
    @Test fun noConvidadoGastoSemLancadoPorSoContaSeAindaNaoSubiu() {
        val v = compartilhada(
            PapelNaViagem.CONVIDADO,
            comGastos(
                marcadoPor("7", null, backendId = null),
                marcadoPor("30", null, backendId = 701),
            ),
        )
        assertEquals("A reembolsar: R$ 7,00", abrirCom(v, meuId = "conv-1").estado.value.textoAReembolsar)
    }

    /** Na dona, gasto antigo sem `lancadoPor` é dela (de antes do compartilhamento). */
    @Test fun naDonaGastoSemLancadoPorComBackendIdConta() {
        val v = compartilhada(PapelNaViagem.DONO, comGastos(marcadoPor("20", null, backendId = 701)))
        assertEquals("A reembolsar: R$ 20,00", abrirCom(v, meuId = "dono-1").estado.value.textoAReembolsar)
    }

    /** O convidado saiu da viagem, mas o `lancadoPor` do gasto continua dele: não vira gasto da dona. */
    @Test fun gastoDeConvidadoQueSaiuNaoContaNaViagemSoDaDona() {
        val v = comGastos(marcadoPor("5", "conv-1")).copy(membros = listOf(donoReembolso))
        assertNull(abrirCom(v, meuId = "dono-1").estado.value.textoAReembolsar)
    }

    // endregion
}
