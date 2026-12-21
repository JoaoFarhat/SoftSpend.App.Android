package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.MoedaDoGasto
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CotacaoApi
import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.scenes.textoApoioCotacao
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.GuardaDeCotacoesEmMemoria
import br.com.softspend.app.services.LimiteValor
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.IOException
import java.math.BigDecimal
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/**
 * O lançamento em outra moeda (o `RascunhoMoedaTests.swift` do iOS) com a
 * [CotacaoApi] falsa: sugestão aplicada, cotação digitada que a sugestão
 * atrasada não troca, falha com e sem a última cotação, Salvar bloqueado sem
 * cotação, edição que mantém a cotação guardada e a troca para reais que
 * limpa os três campos.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LancarEmMoedaViewModelTest {

    /** A `CotacaoApi` falsa: responde [resposta] (ou lança [erro]); com [segurar], espera ele completar. */
    private class CotacaoFalsa : CotacaoApi {
        var resposta: BigDecimal = BigDecimal("6.21")
        var data: LocalDate? = LocalDate.of(2026, 12, 14)
        var erro: Exception? = null
        var segurar: CompletableDeferred<Unit>? = null
        val pedidas = mutableListOf<String>()

        override suspend fun cotacao(moeda: String): CotacaoSugerida {
            pedidas += moeda
            segurar?.await()
            erro?.let { throw it }
            return CotacaoSugerida(moeda, resposta, data)
        }
    }

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val api = CotacaoFalsa()
    private val guarda = GuardaDeCotacoesEmMemoria()

    /** "Hoje" = 5 de julho de 2026. */
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun dec(s: String) = BigDecimal(s)

    /** Viagem de 1 a 10/07 (diária 450) na [moeda]. */
    private fun viagem(moeda: String = "EUR"): Viagem = viagemDeTeste(ida = d(1), volta = d(10)).copy(moeda = moeda)

    private fun lancar(
        viagem: Viagem,
        salvo: SavedStateHandle = SavedStateHandle(),
        relogioDoDia: RelogioDoDia = relogio,
    ): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        return LancarGastoViewModel(
            repositorio = repo,
            relogio = relogioDoDia,
            salvo = salvo,
            cotacaoApi = api,
            guardaCotacoes = guarda,
        ).also { scheduler.advanceUntilIdle() }
    }

    /** Viagem em reais com um gasto de € 12,50 a 6,21 (R$ 77,63) no dia 5. */
    private fun viagemComGastoEmEuro(valorEmReais: String = "77.63"): Pair<Viagem, UUID> {
        val base = viagem(moeda = "BRL")
        var id: UUID? = null
        val comGasto = base.copy(
            dias = base.dias.map { dia ->
                if (dia.data != d(5)) return@map dia
                val gasto = gastoDeTeste(titulo = "Jantar", valor = dec(valorEmReais), diaId = dia.id)
                    .copy(moedaOriginal = "EUR", valorOriginal = dec("12.50"), cotacao = dec("6.21"))
                id = gasto.id
                dia.copy(gastos = listOf(gasto))
            },
        )
        return comGasto to id!!
    }

    private fun editar(viagem: Viagem, gastoId: UUID): LancarGastoViewModel {
        val salvo = SavedStateHandle()
        salvo[LancarGastoViewModel.ARG_GASTO_ID] = gastoId.toString()
        return lancar(viagem, salvo)
    }

    private fun preencher(vm: LancarGastoViewModel, titulo: String = "Jantar", valor: String = "12,50") {
        vm.mudarTitulo(titulo)
        vm.mudarValor(valor)
    }

    /** Um lançamento novo em euro cuja busca falha com [erro]; dependências novas a cada cenário do laço. */
    private fun lancarComBuscaFalha(erro: Exception, ultimaUsada: BigDecimal? = null): Pair<LancarGastoViewModel, CotacaoFalsa> {
        val repoLocal = FakeRepositorioViagens()
        val guardaLocal = GuardaDeCotacoesEmMemoria()
        if (ultimaUsada != null) GastoEmMoeda.gravarUltimaCotacao(ultimaUsada, "EUR", guardaLocal)
        val v = viagem()
        repoLocal.viagens.value = listOf(v)
        val salvo = SavedStateHandle()
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = v.id.toString()
        val apiLocal = CotacaoFalsa().apply { this.erro = erro }
        val vm = LancarGastoViewModel(
            repositorio = repoLocal,
            relogio = relogio,
            salvo = salvo,
            cotacaoApi = apiLocal,
            guardaCotacoes = guardaLocal,
        ).also { scheduler.advanceUntilIdle() }
        preencher(vm)
        return vm to apiLocal
    }

    // region Moeda que vem marcada

    @Test fun viagemEmReaisAbreEmReaisSemBuscarCotacao() {
        val e = lancar(viagem(moeda = "BRL")).estado.value
        assertEquals("BRL", e.rascunho.moeda)
        assertTrue(e.rascunho.emReais)
        assertTrue(api.pedidas.isEmpty())
    }

    @Test fun gastoNovoAbreNaMoedaDaViagem() {
        val e = lancar(viagem(moeda = "EUR")).estado.value
        assertEquals("EUR", e.rascunho.moeda)
        assertEquals(listOf("EUR"), api.pedidas)
    }

    // endregion

    // region Sugestão

    @Test fun sugestaoDoServidorPreencheACotacaoEConverteParaReais() {
        val vm = lancar(viagem())
        preencher(vm)
        val e = vm.estado.value
        assertEquals("6,21", e.rascunho.cotacaoTexto)
        assertEquals(RascunhoGasto.OrigemCotacao.BancoCentral(LocalDate.of(2026, 12, 14)), e.rascunho.origemCotacao)
        assertEquals("PTAX de 14/12, sem IOF; ajuste se quiser.", textoApoioCotacao(e))
        assertFalse(e.buscandoCotacao)
        // 12,50 × 6,21 = 77,625 → meio centavo para cima.
        assertEquals(dec("77.63"), e.rascunho.valor)
        assertTrue(e.podeSalvar)

        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(dec("77.63"), repo.gastosGravados.single().valor)
        assertEquals(MoedaDoGasto.Definir("EUR", dec("12.50"), dec("6.21")), repo.moedasGravadas.single())
        // A cotação salva vira a "última usada" do euro.
        assertEquals(0, dec("6.21").compareTo(GastoEmMoeda.ultimaCotacao("EUR", guarda)))
    }

    @Test fun sugestaoSemDataUsaOTextoPtaxSemDia() {
        api.data = null
        val vm = lancar(viagem())
        val e = vm.estado.value
        assertEquals(RascunhoGasto.OrigemCotacao.BancoCentral(null), e.rascunho.origemCotacao)
        assertEquals("PTAX, sem IOF; ajuste se quiser.", textoApoioCotacao(e))
    }

    @Test fun sabadoMostraASextaFeiraQueVeioNaResposta() {
        api.data = LocalDate.of(2026, 12, 11)
        val relogioSabado = RelogioDoDia(
            relogio = Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"), ZoneId.of("UTC")),
            fuso = { fuso },
        )
        val vm = lancar(viagem(), relogioDoDia = relogioSabado)
        assertEquals(DayOfWeek.SATURDAY, vm.estado.value.hoje.dayOfWeek)
        assertEquals("PTAX de 11/12, sem IOF; ajuste se quiser.", textoApoioCotacao(vm.estado.value))
    }

    @Test fun cotacaoDigitadaNaoETrocadaPelaSugestaoQueChegaDepois() {
        api.segurar = CompletableDeferred()
        val vm = lancar(viagem())
        assertTrue(vm.estado.value.buscandoCotacao)

        vm.mudarCotacao("6,30")
        api.segurar!!.complete(Unit)
        scheduler.advanceUntilIdle()

        val r = vm.estado.value.rascunho
        assertEquals("6,30", r.cotacaoTexto)
        assertEquals(RascunhoGasto.OrigemCotacao.Digitada, r.origemCotacao)
        assertEquals("", textoApoioCotacao(vm.estado.value))
        assertFalse(vm.estado.value.buscandoCotacao)
    }

    @Test fun trocarDeMoedaBuscaASugestaoDaNova() {
        val vm = lancar(viagem(moeda = "BRL"))
        vm.trocarMoeda("USD")
        scheduler.advanceUntilIdle()
        assertEquals(listOf("USD"), api.pedidas)
        assertEquals("USD", vm.estado.value.rascunho.moeda)
        assertEquals("6,21", vm.estado.value.rascunho.cotacaoTexto)
    }

    @Test fun sugestaoDaMoedaAnteriorNaoEntraDepoisDaTroca() {
        api.segurar = CompletableDeferred()
        val vm = lancar(viagem(moeda = "EUR"))
        vm.trocarMoeda("BRL")
        api.segurar!!.complete(Unit)
        scheduler.advanceUntilIdle()
        val r = vm.estado.value.rascunho
        assertTrue(r.emReais)
        assertEquals("", r.cotacaoTexto)
    }

    // endregion

    // region Falha da busca

    @Test fun falhasDaBuscaUsamAUltimaCotacaoSemMostrarErro() {
        val erros = listOf(
            APIError.ServerError("cotacao_indisponivel", "pedido", 404),
            APIError.ServerError("servico_indisponivel", "pedido", 503),
            APIError.ServerError("muitos_pedidos", "pedido", 429),
            IOException("sem internet"),
            IllegalStateException("outro erro"),
        )

        for (erro in erros) {
            val (vm, apiLocal) = lancarComBuscaFalha(erro, ultimaUsada = dec("6.05"))
            val e = vm.estado.value
            assertEquals(erro.toString(), "6,05", e.rascunho.cotacaoTexto)
            assertEquals(erro.toString(), RascunhoGasto.OrigemCotacao.UltimaUsada, e.rascunho.origemCotacao)
            assertEquals("Última cotação que você usou nesta moeda; ajuste se quiser.", textoApoioCotacao(e))
            assertNull(erro.toString(), e.rascunho.aviso)
            assertNull(erro.toString(), e.erro)
            assertFalse(e.buscandoCotacao)
            assertTrue(erro.toString(), e.podeSalvar)
            assertEquals(1, apiLocal.pedidas.size)
        }
    }

    @Test fun falhasDaBuscaSemUltimaDeixamOCampoVazioEOFormularioUsavel() {
        val erros = listOf(
            APIError.ServerError("cotacao_indisponivel", "pedido", 404),
            APIError.ServerError("servico_indisponivel", "pedido", 503),
            APIError.ServerError("muitos_pedidos", "pedido", 429),
            IOException("sem internet"),
            IllegalStateException("outro erro"),
        )

        for (erro in erros) {
            val (vm, apiLocal) = lancarComBuscaFalha(erro)
            val e = vm.estado.value
            assertEquals(erro.toString(), "", e.rascunho.cotacaoTexto)
            assertNull(erro.toString(), e.rascunho.origemCotacao)
            assertNull(erro.toString(), e.rascunho.aviso)
            assertNull(erro.toString(), e.erro)
            assertFalse(e.buscandoCotacao)
            assertTrue(e.rascunho.faltaCotacao)
            assertEquals("Digite a cotação (reais por 1 €) para salvar.", textoApoioCotacao(e))
            // Uma busca só: a tela não fica tentando de novo.
            assertEquals(1, apiLocal.pedidas.size)

            vm.mudarCotacao("6,40")
            assertTrue(erro.toString(), vm.estado.value.podeSalvar)
        }
    }

    // endregion

    // region Salvar sem cotação

    @Test fun salvarFicaBloqueadoSemCotacao() {
        api.erro = IOException("404")
        val vm = lancar(viagem())
        preencher(vm)
        assertFalse(vm.estado.value.podeSalvar)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(repo.gastosGravados.isEmpty())

        // Cotação zero ou ilegível também não conta.
        vm.mudarCotacao("0")
        assertFalse(vm.estado.value.podeSalvar)
        vm.mudarCotacao("abc")
        assertFalse(vm.estado.value.podeSalvar)

        vm.mudarCotacao("6,4")
        assertTrue(vm.estado.value.podeSalvar)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(dec("80.00"), repo.gastosGravados.single().valor)
        assertEquals(MoedaDoGasto.Definir("EUR", dec("12.50"), dec("6.4")), repo.moedasGravadas.single())
    }

    // endregion

    // region Diária e teto em reais

    @Test fun sobraDaDiariaUsaOValorEmReais() {
        val vmEuro = lancar(viagem())
        preencher(vmEuro, valor = "10,00") // € 10 × 6,21 = R$ 62,10
        val emReais = FakeRepositorioViagens().let { outro ->
            outro.viagens.value = listOf(viagem(moeda = "BRL"))
            val salvo = SavedStateHandle().also { it[LancarGastoViewModel.ARG_CICLO_ID] = outro.viagens.value.single().id.toString() }
            LancarGastoViewModel(outro, relogio, salvo).also { scheduler.advanceUntilIdle() }
        }
        preencher(emReais, valor = "62,10")
        assertNotNull(vmEuro.estado.value.faixa)
        assertEquals(emReais.estado.value.faixa, vmEuro.estado.value.faixa)
    }

    @Test fun tetoDoValorUsaOValorEmReais() {
        val vm = lancar(viagem())
        preencher(vm, valor = "20.000.000,00") // abaixo do teto em euros, acima em reais
        val r = vm.estado.value.rascunho
        assertTrue(r.valorDigitado < LimiteValor.MAXIMO)
        assertEquals(LimiteValor.MENSAGEM, r.erroValor)
        assertFalse(vm.estado.value.podeSalvar)
    }

    // endregion

    // region Edição

    @Test fun edicaoAbreComACotacaoGuardadaSemBuscarDeNovo() {
        val (v, id) = viagemComGastoEmEuro()
        val vm = editar(v, id)
        val r = vm.estado.value.rascunho
        assertEquals("EUR", r.moeda)
        assertEquals("12,50", r.valorTexto)
        assertEquals("6,21", r.cotacaoTexto)
        assertEquals(RascunhoGasto.OrigemCotacao.Guardada, r.origemCotacao)
        assertTrue(api.pedidas.isEmpty())

        vm.mudarTitulo("Jantar com o time")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(api.pedidas.isEmpty())
        assertEquals(dec("77.63"), repo.gastosGravados.single().valor)
        assertEquals(MoedaDoGasto.Definir("EUR", dec("12.50"), dec("6.21")), repo.moedasGravadas.single())
    }

    @Test fun edicaoSoDoTituloMantemOValorEmReaisGuardado() {
        // O servidor aceitou 1 centavo de diferença: a edição não recalcula.
        val (v, id) = viagemComGastoEmEuro(valorEmReais = "77.62")
        val vm = editar(v, id)
        assertEquals(dec("77.62"), vm.estado.value.rascunho.valor)
        vm.mudarCotacao("6,22")
        assertEquals(dec("77.75"), vm.estado.value.rascunho.valor)
    }

    @Test fun trocarParaReaisLimpaOsTresCampos() {
        val (v, id) = viagemComGastoEmEuro()
        val vm = editar(v, id)
        vm.trocarMoeda("BRL")
        val r = vm.estado.value.rascunho
        assertTrue(r.emReais)
        assertEquals("", r.cotacaoTexto)
        assertNull(r.cotacao)
        assertFalse(r.faltaCotacao)
        // O número digitado fica: agora em reais.
        assertEquals(dec("12.50"), r.valor)
        assertTrue(api.pedidas.isEmpty())

        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(dec("12.50"), repo.gastosGravados.single().valor)
        assertEquals(MoedaDoGasto.Reais, repo.moedasGravadas.single())
    }

    @Test fun gastoNovoEmReaisSalvaSemOsTresCampos() {
        val vm = lancar(viagem(moeda = "BRL"))
        preencher(vm, valor = "43,10")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(MoedaDoGasto.Reais, repo.moedasGravadas.single())
        assertNull(GastoEmMoeda.ultimaCotacao("EUR", guarda))
    }

    // endregion

    // region Processo morto

    @Test fun rascunhoRestauradoMantemMoedaECotacaoDigitada() {
        val salvo = SavedStateHandle()
        val v = viagem(moeda = "BRL")
        val vm = lancar(v, salvo)
        preencher(vm)
        vm.trocarMoeda("USD")
        scheduler.advanceUntilIdle()
        vm.mudarCotacao("5,10")

        api.pedidas.clear()
        val restaurado = LancarGastoViewModel(repo, relogio, salvo, cotacaoApi = api, guardaCotacoes = guarda)
            .also { scheduler.advanceUntilIdle() }
        val r = restaurado.estado.value.rascunho
        assertEquals("USD", r.moeda)
        assertEquals("5,10", r.cotacaoTexto)
        assertTrue(r.cotacaoFixada)
        assertTrue(api.pedidas.isEmpty())
    }

    @Test fun rascunhoRestauradoMantemODiaDaPtaxSemBuscarDeNovo() {
        val salvo = SavedStateHandle()
        val vm = lancar(viagem(), salvo)
        preencher(vm)

        api.pedidas.clear()
        val restaurado = LancarGastoViewModel(repo, relogio, salvo, cotacaoApi = api, guardaCotacoes = guarda)
            .also { scheduler.advanceUntilIdle() }
        val r = restaurado.estado.value.rascunho
        assertEquals(RascunhoGasto.OrigemCotacao.BancoCentral(LocalDate.of(2026, 12, 14)), r.origemCotacao)
        assertEquals("PTAX de 14/12, sem IOF; ajuste se quiser.", textoApoioCotacao(restaurado.estado.value))
        assertTrue(api.pedidas.isEmpty())
    }

    // endregion
}
