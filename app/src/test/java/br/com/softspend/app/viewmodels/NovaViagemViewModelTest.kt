package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.ViagemApagada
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.3 de `docs/telas-android.md`: as travas de editar ("dias ainda estão
 * carregando", encurtar com N gastos; viagem que ainda não subiu edita normal),
 * `salvando` impedindo o segundo toque, `ErroSemEspaco` mantendo o
 * formulário e o `SavedStateHandle` restaurando o que foi digitado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class NovaViagemViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun nova(salvo: SavedStateHandle = SavedStateHandle()): NovaViagemViewModel =
        NovaViagemViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }

    private fun editar(viagem: Viagem, salvo: SavedStateHandle = SavedStateHandle()): NovaViagemViewModel {
        salvo[NovaViagemViewModel.ARG_CICLO_ID] = viagem.id.toString()
        return NovaViagemViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
    }

    /** Viagem já sincronizada (com `backendId`) de 1 a 10 de julho; [gastosNosDias] = dias com 1 gasto cada. */
    private fun viagemSincronizada(gastosNosDias: Set<Int> = emptySet()): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(10)).copy(backendId = 10L)
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data.dayOfMonth in gastosNosDias) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id))) else dia
            },
        )
    }

    /** Viagem encerrada completa no aparelho: a soma local bate com o `gasto_total` gravado. */
    private fun viagemEncerradaCompleta(ida: LocalDate, volta: LocalDate, gastoTotal: BigDecimal): Viagem {
        val base = viagemDeTeste(ida = ida, volta = volta).copy(gastoTotal = gastoTotal)
        return base.copy(
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice == 0) dia.copy(gastos = listOf(gastoDeTeste(valor = gastoTotal, diaId = dia.id))) else dia
            },
        )
    }

    /** Médias 150 e 200 por dia (terminam antes do "hoje" fixo, 5/7). */
    private fun duasViagensParaSugestao(): List<Viagem> = listOf(
        viagemEncerradaCompleta(d(1), d(2), BigDecimal("300")),
        viagemEncerradaCompleta(d(3), d(4), BigDecimal("400")),
    )

    private fun preencherValido(vm: NovaViagemViewModel) {
        vm.mudarDestino("  Cuiabá, MT ")
        vm.editarDiaria("450")
    }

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

    private fun editarCom(repositorio: Repositorio, viagem: Viagem): NovaViagemViewModel =
        NovaViagemViewModel(
            repositorio,
            relogio,
            SavedStateHandle(mapOf(NovaViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
        ).also { scheduler.advanceUntilIdle() }

    // region Nova viagem

    @Test fun novaViagemComecaHojeAteUmaSemana() {
        val form = nova().estado.value.formulario!!
        assertEquals(d(5), form.ida)
        assertEquals(d(12), form.volta)
        assertEquals("", form.destino)
        assertFalse(nova().estado.value.editando)
    }

    @Test fun criarMostraASugestaoComUmaLeituraLocal() {
        repo.viagens.value = duasViagensParaSugestao()

        val estado = nova().estado.value

        assertEquals("Nas suas últimas viagens: R$ 175 por dia", estado.textoSugestao)
        assertEquals(1, repo.chamadasObservarViagens)
        assertEquals(0, repo.chamadasAtualizar) // leitura local, sem rede
    }

    @Test fun erroAoLerViagensSoEscondeASugestao() {
        repo.erroNaLeitura = IllegalStateException("banco")

        val estado = nova().estado.value

        assertNull(estado.textoSugestao)
        assertNull(estado.erroSalvar)
        assertEquals(1, repo.chamadasObservarViagens)
    }

    @Test fun usarSugestaoPreencheApenasViagemNova() {
        repo.viagens.value = duasViagensParaSugestao()
        val vm = nova()

        vm.usarSugestao()

        val form = vm.estado.value.formulario!!
        assertEquals("175,00", form.diariaTexto)
        assertEquals("1.400,00", form.totalTexto) // 8 dias (5 a 12/7)
        assertNull(vm.estado.value.textoSugestao)
    }

    /** Sem `usada` restaurada, apagar a diária depois do "Usar" faria a linha voltar. */
    @Test fun recriarComSavedStateHandleMantemASugestaoUsada() {
        repo.viagens.value = duasViagensParaSugestao()
        val salvo = SavedStateHandle()
        val primeiro = nova(salvo)
        primeiro.usarSugestao()
        primeiro.editarDiaria("")

        val segundo = nova(salvo)

        assertEquals("", segundo.estado.value.formulario!!.diariaTexto)
        assertNull(segundo.estado.value.textoSugestao)
    }

    @Test fun criarGravaEFecha() {
        val vm = nova()
        preencherValido(vm)
        vm.salvar()
        scheduler.advanceUntilIdle()

        val gravada = repo.viagensGravadas.single()
        assertNull(gravada.cicloId)
        assertEquals("Cuiabá, MT", gravada.destino)
        assertEquals(d(5), gravada.ida)
        assertEquals(d(12), gravada.volta)
        assertEquals(0, gravada.total.compareTo(BigDecimal("3600"))) // 450 × 8 dias
        assertTrue(vm.estado.value.concluido)
        assertFalse(vm.estado.value.salvando)
    }

    @Test fun erroDeValidacaoApareceEMudarUmCampoLimpa() {
        val vm = nova()
        vm.salvar()
        assertEquals("Informe o destino", vm.estado.value.erroSalvar)
        vm.mudarDestino("Recife, PE")
        assertNull(vm.estado.value.erroSalvar)
        vm.salvar()
        assertEquals("Informe o total ou a diária", vm.estado.value.erroSalvar)
        scheduler.advanceUntilIdle()
        assertTrue(repo.viagensGravadas.isEmpty())
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun salvandoImpedeOSegundoToque() {
        val vm = nova()
        preencherValido(vm)
        vm.salvar()
        assertTrue(vm.estado.value.salvando)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.viagensGravadas.size)
    }

    @Test fun erroSemEspacoMostraAFraseEMantemOFormulario() {
        val vm = nova()
        preencherValido(vm)
        repo.erroNaProximaEscrita = ErroSemEspaco()
        vm.salvar()
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals(ErroSemEspaco().message, estado.erroSalvar)
        assertEquals(
            "Sem espaço no celular e sem internet: o gasto se perderia ao fechar o app. Libere espaço ou conecte à internet.",
            estado.erroSalvar,
        )
        assertFalse(estado.salvando)
        assertFalse(estado.concluido)
        assertEquals("  Cuiabá, MT ", estado.formulario!!.destino)
    }

    @Test fun outraFalhaAoCriarMostraAFraseDeCriar() {
        val vm = nova()
        preencherValido(vm)
        repo.erroNaProximaEscrita = IllegalStateException("banco")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals("Não foi possível criar a viagem. Tente novamente.", vm.estado.value.erroSalvar)
        assertFalse(vm.estado.value.concluido)
    }

    /** Girar a tela ou o Android matar o processo: o ViewModel novo com o mesmo `SavedStateHandle` volta igual. */
    @Test fun recriarComSavedStateHandleRestauraODigitado() {
        val salvo = SavedStateHandle()
        val primeiro = nova(salvo)
        primeiro.mudarDestino("Recife, PE")
        primeiro.mudarVolta(d(9))
        primeiro.editarDiaria("300")
        val antes = primeiro.estado.value.formulario

        val segundo = nova(salvo)
        assertEquals(antes, segundo.estado.value.formulario)
        assertEquals("300", segundo.estado.value.formulario!!.diariaTexto)
    }

    // endregion

    // region Editar viagem

    @Test fun editarComecaPelaViagem() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)
        val estado = editar(viagem).estado.value
        assertTrue(estado.editando)
        val form = estado.formulario!!
        assertEquals("Cuiabá, MT", form.destino)
        assertEquals(d(1), form.ida)
        assertEquals(d(10), form.volta)
        assertEquals("2.700,00", form.totalTexto)
        assertEquals("270,00", form.diariaTexto)
        assertEquals(d(1), form.idaOriginal)
        assertNull(form.ultimoEditado)
    }

    @Test fun editarNaoLeAsViagensDaSugestao() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)

        val estado = editar(viagem).estado.value

        assertTrue(estado.editando)
        assertNull(estado.textoSugestao)
        assertEquals(0, repo.chamadasObservarViagens)
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val viagem = viagemSincronizada()
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComViagemQuebrada(repo, viagem, emitirAntesDeQuebrar = false)
            val vm = editarCom(quebrado, viagem)

            val falha = vm.estado.value
            assertTrue(falha.leituraFalhou)
            assertNull(falha.formulario)
            assertEquals(ERRO_LER_DADOS, falha.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", falha.erro?.mensagem)

            vm.erroLido()
            assertNull(vm.estado.value.erro)
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals("Cuiabá, MT", recuperado.formulario?.destino)
            assertEquals(d(1), recuperado.formulario?.ida)
            assertEquals(d(10), recuperado.formulario?.volta)
            assertEquals("2.700,00", recuperado.formulario?.totalTexto)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoTentaDeNovoSemRepetirPedidoDeDias() {
        semExcecaoEscapada {
            val viagem = viagemSincronizada().copy(dias = emptyList(), periodo = "01/07 - 10/07")
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComViagemQuebrada(repo, viagem, emitirAntesDeQuebrar = true)
            val vm = editarCom(quebrado, viagem)

            val falha = vm.estado.value
            assertTrue(falha.leituraFalhou)
            assertEquals(d(1), falha.formulario?.ida)
            assertEquals(d(10), falha.formulario?.volta)
            assertEquals(ERRO_LER_DADOS, falha.erro)
            assertEquals(listOf(viagem.id), repo.viagensAbertas)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.leituraFalhou)
            assertEquals("Cuiabá, MT", recuperado.formulario?.destino)
            assertEquals(d(1), recuperado.formulario?.ida)
            assertEquals(d(10), recuperado.formulario?.volta)
            assertEquals(listOf(viagem.id), repo.viagensAbertas)
            assertEquals(2, quebrado.chamadasObservarViagem)
        }
    }

    @Test fun editarSalvaPeloCicloId() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarDestino("Recife, PE")
        vm.salvar()
        scheduler.advanceUntilIdle()
        val gravada = repo.viagensGravadas.single()
        assertEquals(viagem.id, gravada.cicloId)
        assertEquals("Recife, PE", gravada.destino)
        assertTrue(vm.estado.value.concluido)
    }

    /** Viagem criada sem internet (sem `backendId`): editar grava no aparelho, como todo o resto. */
    @Test fun editarViagemQueAindaNaoSubiuGravaNoAparelho() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10)) // sem backendId
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarDestino("Recife, PE")
        vm.mudarVolta(d(9))

        vm.salvar()
        scheduler.advanceUntilIdle()

        val gravada = repo.viagensGravadas.single()
        assertEquals(viagem.id, gravada.cicloId)
        assertEquals("Recife, PE", gravada.destino)
        assertEquals(d(9), gravada.volta)
        assertNull(vm.estado.value.erroSalvar)
        assertTrue(vm.estado.value.concluido)
    }

    /** Sem `backendId` o encurtar com gastos fora das datas ainda pergunta antes de gravar. */
    @Test fun encurtarViagemQueAindaNaoSubiuPedeAConfirmacao() {
        val base = viagemDeTeste(ida = d(1), volta = d(10)) // sem backendId
        val viagem = base.copy(
            dias = base.dias.map { dia ->
                if (dia.data.dayOfMonth >= 9) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id))) else dia
            },
        )
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarVolta(d(8)) // encurta e põe 2 gastos em risco

        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(2, vm.estado.value.gastosEmRisco)
        assertNull(vm.estado.value.erroSalvar)
        assertTrue(repo.viagensGravadas.isEmpty())

        vm.confirmarEncurtar()
        scheduler.advanceUntilIdle()
        assertEquals(d(8), repo.viagensGravadas.single().volta)
        assertTrue(vm.estado.value.concluido)
    }

    @Test fun travaDiasAindaCarregandoEPedeOsDias() {
        val viagem = viagemSincronizada().copy(dias = emptyList(), periodo = "01/07 - 10/07")
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        assertEquals(listOf(viagem.id), repo.viagensAbertas)
        // Sem dias, as datas vêm do `periodo`.
        assertEquals(d(1), vm.estado.value.formulario!!.ida)
        assertEquals(d(10), vm.estado.value.formulario!!.volta)

        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals("Os dias da viagem ainda estão carregando. Tente de novo em instantes.", vm.estado.value.erroSalvar)
        assertTrue(repo.viagensGravadas.isEmpty())
    }

    @Test fun encurtarComGastosForaPerguntaAntesDeGravar() {
        val viagem = viagemSincronizada(gastosNosDias = setOf(3, 9, 10))
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarVolta(d(8))

        vm.salvar()
        assertEquals(2, vm.estado.value.gastosEmRisco)
        scheduler.advanceUntilIdle()
        assertTrue(repo.viagensGravadas.isEmpty())

        // "Cancelar" volta ao formulário sem gravar.
        vm.cancelarEncurtar()
        assertEquals(0, vm.estado.value.gastosEmRisco)
        scheduler.advanceUntilIdle()
        assertTrue(repo.viagensGravadas.isEmpty())

        // "Salvar e excluir" grava as datas novas.
        vm.salvar()
        assertEquals(2, vm.estado.value.gastosEmRisco)
        vm.confirmarEncurtar()
        scheduler.advanceUntilIdle()
        val gravada = repo.viagensGravadas.single()
        assertEquals(d(8), gravada.volta)
        assertEquals(0, vm.estado.value.gastosEmRisco)
        assertTrue(vm.estado.value.concluido)
    }

    @Test fun encurtarComUmGastoUsaOSingular() {
        val viagem = viagemSincronizada(gastosNosDias = setOf(10))
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarVolta(d(9))
        vm.salvar()
        assertEquals(1, vm.estado.value.gastosEmRisco)
        assertEquals(
            "1 gasto de dia fora das novas datas será excluído.",
            br.com.softspend.app.scenes.textoEncurtar(vm.estado.value.gastosEmRisco),
        )
    }

    @Test fun encurtarSemGastosEmRiscoNaoPergunta() {
        val viagem = viagemSincronizada(gastosNosDias = setOf(2))
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarVolta(d(5))
        vm.salvar()
        assertEquals(0, vm.estado.value.gastosEmRisco)
        scheduler.advanceUntilIdle()
        assertEquals(d(5), repo.viagensGravadas.single().volta)
    }

    @Test fun falhaAoEditarMostraAFraseDeSalvar() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        repo.erroNaProximaEscrita = IllegalStateException("banco")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals("Não foi possível salvar a viagem. Tente novamente.", vm.estado.value.erroSalvar)
        assertNotNull(vm.estado.value.formulario)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun viagemApagadaAoSalvarMostraAFraseENaoFecha() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)
        val vm = editar(viagem)
        vm.mudarDestino("Recife, PE")
        repo.erroNaProximaEscrita = ViagemApagada()

        vm.salvar()
        scheduler.advanceUntilIdle()

        val estado = vm.estado.value
        assertEquals("Esta viagem foi apagada. A edição não foi salva.", estado.erroSalvar)
        assertFalse(estado.salvando)
        assertFalse(estado.concluido)
        assertEquals("Recife, PE", estado.formulario!!.destino)
        assertTrue(repo.viagensGravadas.isEmpty())
    }

    /** O que foi digitado na edição também sobrevive: a viagem do banco não sobrescreve. */
    @Test fun editarRestauradoNaoVoltaAosValoresDoBanco() {
        val viagem = viagemSincronizada()
        repo.viagens.value = listOf(viagem)
        val salvo = SavedStateHandle()
        editar(viagem, salvo).mudarDestino("Recife, PE")

        val recriado = editar(viagem, salvo)
        assertEquals("Recife, PE", recriado.estado.value.formulario!!.destino)
        assertEquals(d(1), recriado.estado.value.formulario!!.idaOriginal)
    }

    /**
     * Processo morto: o formulário volta antes da viagem. Salvar nesse
     * instante pularia o aviso de encurtar (sem os dias, nada "em risco") —
     * não grava e avisa como a trava dos dias.
     */
    @Test fun formularioRestauradoSemAViagemNaoGrava() {
        val viagem = viagemSincronizada(gastosNosDias = setOf(10))
        repo.viagens.value = listOf(viagem)
        val salvo = SavedStateHandle()
        editar(viagem, salvo).mudarVolta(d(5))

        repo.viagens.value = emptyList() // a viagem ainda não chegou do banco
        val recriado = editar(viagem, salvo)
        assertNotNull(recriado.estado.value.formulario)
        recriado.salvar()
        scheduler.advanceUntilIdle()
        assertEquals("Os dias da viagem ainda estão carregando. Tente de novo em instantes.", recriado.estado.value.erroSalvar)
        assertTrue(repo.viagensGravadas.isEmpty())
    }

    // endregion
}
