package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FaixaDiaria
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.MarcaQuemPagou
import br.com.softspend.app.models.MoedaDoGasto
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.CotacaoApi
import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.services.BancadaDeAvisos
import br.com.softspend.app.services.DiaApagado
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.GastoApagado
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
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

/**
 * §9.5 de `docs/telas-android.md`: `podeSalvar`, duplo toque criando **um**
 * gasto, a faixa "Hoje ainda sobra"/"Passa" (com e sem o desconto do
 * `valorOriginal`), editar trocando de dia, `diasValidos` com duplicata, os
 * avisos de falha e o `SavedStateHandle`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LancarGastoViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()

    private class CotacaoContada : CotacaoApi {
        val pedidas = mutableListOf<String>()

        override suspend fun cotacao(moeda: String): CotacaoSugerida {
            pedidas += moeda
            return CotacaoSugerida(moeda, BigDecimal("6.21"), LocalDate.of(2026, 7, 4))
        }
    }

    private class RepositorioComCopia(
        base: Repositorio,
        private val copia: GastoComViagem,
        private val esperaCopia: CompletableDeferred<Unit>? = null,
    ) : Repositorio by base {
        override fun observarGasto(gastoId: UUID) = flow {
            esperaCopia?.await()
            emit(copia.takeIf { it.gasto.id == gastoId })
        }
    }

    /** "Hoje" = 5 de julho de 2026. */
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun dec(s: String) = BigDecimal(s)

    /** Viagem de 1 a 10/07 (diária 450), com R$ 100 já gastos no dia 5 ("Padaria"). */
    private fun viagemComGastoHoje(): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(10))
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(5)) dia.copy(gastos = listOf(gastoDeTeste(valor = dec("100"), diaId = dia.id))) else dia
            },
        )
    }

    private fun lancar(
        viagem: Viagem,
        salvo: SavedStateHandle = SavedStateHandle(),
        repositorio: Repositorio = repo,
    ): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        return LancarGastoViewModel(repositorio, relogio, salvo).also { scheduler.advanceUntilIdle() }
    }

    private fun editar(
        viagem: Viagem,
        gastoId: UUID,
        salvo: SavedStateHandle = SavedStateHandle(),
        repositorio: Repositorio = repo,
    ): LancarGastoViewModel {
        salvo[LancarGastoViewModel.ARG_GASTO_ID] = gastoId.toString()
        return lancar(viagem, salvo, repositorio)
    }

    private fun copiar(
        viagem: Viagem,
        copiarDe: UUID,
        salvo: SavedStateHandle = SavedStateHandle(),
        repositorio: Repositorio = repo,
    ): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        salvo[LancarGastoViewModel.ARG_COPIAR_DE] = copiarDe.toString()
        return LancarGastoViewModel(repositorio, relogio, salvo).also { scheduler.advanceUntilIdle() }
    }

    /** Primeiro emite [valorInicial]; quando [quebrar] é chamado, lança como uma leitura do SQLite quebrada. */
    private class FluxoQuebravel<T>(valorInicial: T) {
        private val quebra = CompletableDeferred<Unit>()

        val flow: Flow<T> = flow {
            emit(valorInicial)
            quebra.await()
            throw IllegalStateException("página corrompida")
        }

        fun quebrar() {
            quebra.complete(Unit)
        }
    }

    /** A primeira coleta da viagem lança; as seguintes vão ao fake bom em memória. */
    private fun repositorioComPrimeiraViagemIlegivel(): Repositorio {
        var leituras = 0
        return object : Repositorio by repo {
            override fun observarViagem(cicloId: UUID): Flow<Viagem?> {
                leituras += 1
                if (leituras > 1) return repo.observarViagem(cicloId)
                return flow { throw IllegalStateException("página corrompida") }
            }
        }
    }

    /** Viagem de 1 a 10/07 com o gasto de origem ("Táxi", Transporte) no dia 3. */
    private fun viagemComOrigem(valor: BigDecimal = dec("1183.5")): Pair<Viagem, Gasto> {
        val base = viagemDeTeste(ida = d(1), volta = d(10))
        val origem = gastoDeTeste(
            titulo = "Táxi", valor = valor, diaId = base.dias[2].id, categoria = Categoria.TRANSPORTE,
        )
        return base.copy(
            dias = base.dias.map { dia -> if (dia.id == origem.diaId) dia.copy(gastos = listOf(origem)) else dia },
        ) to origem
    }

    private fun preencher(vm: LancarGastoViewModel, titulo: String = "Almoço", valor: String = "43,10") {
        vm.mudarTitulo(titulo)
        vm.mudarValor(valor)
    }

    // region Novo gasto

    @Test fun novoGastoComecaNoDiaDeHojeEmAlimentacao() {
        val viagem = viagemComGastoHoje()
        val e = lancar(viagem).estado.value
        assertFalse(e.editando)
        assertFalse(e.carregando)
        assertEquals(d(5), e.diaEscolhido?.data)
        assertEquals(Categoria.ALIMENTACAO, e.rascunho.categoria)
        assertEquals(10, e.dias.size)
    }

    @Test fun viagemQueAindaNaoComecouComecaNoPrimeiroDia() {
        val viagem = viagemDeTeste(ida = d(20), volta = d(25))
        assertEquals(d(20), lancar(viagem).estado.value.diaEscolhido?.data)
    }

    @Test fun podeSalvarSoComDescricaoEValor() {
        val vm = lancar(viagemComGastoHoje())
        assertFalse(vm.estado.value.rascunho.podeSalvar)
        vm.mudarTitulo("Almoço")
        assertFalse("valor vazio", vm.estado.value.rascunho.podeSalvar)
        vm.mudarValor("0")
        assertFalse("valor 0", vm.estado.value.rascunho.podeSalvar)
        vm.mudarValor("100.000.000,00")
        assertFalse("acima do teto", vm.estado.value.rascunho.podeSalvar)
        assertEquals("O valor máximo é R$ 99.999.999,99", vm.estado.value.rascunho.erroValor)
        vm.mudarValor("43,10")
        assertTrue(vm.estado.value.rascunho.podeSalvar)
    }

    @Test fun salvarCriaOGastoNoDiaEscolhidoEFecha() {
        val viagem = viagemComGastoHoje()
        val vm = lancar(viagem)
        preencher(vm, titulo = "  Almoço  ")
        vm.escolherCategoria(Categoria.LAZER)
        vm.salvar()
        scheduler.advanceUntilIdle()

        val gravado = repo.gastosGravados.single()
        assertNull(gravado.gastoId)
        assertEquals(viagem.dias.first { it.data == d(5) }.id, gravado.diaId)
        assertEquals("Almoço", gravado.titulo)
        assertEquals(0, dec("43.10").compareTo(gravado.valor))
        assertEquals(Categoria.LAZER, gravado.categoria)
        assertTrue(vm.estado.value.concluido)
    }

    /** O segundo toque encontra `salvando` (síncrono, antes da corrotina) e não cria outro gasto. */
    @Test fun duploToqueCriaUmGastoSo() {
        val vm = lancar(viagemComGastoHoje())
        preencher(vm)
        repo.segurarEscrita = CompletableDeferred()
        vm.salvar()
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.rascunho.salvando)
        assertFalse("salvando desliga o botão", vm.estado.value.rascunho.podeSalvar)

        repo.segurarEscrita!!.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.gastosGravados.size)
    }

    @Test fun falhaAoSalvarMantemOFormularioComAviso() {
        val vm = lancar(viagemComGastoHoje())
        preencher(vm)
        repo.erroNaProximaEscrita = IllegalStateException("qualquer")
        vm.salvar()
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertEquals("Não foi possível salvar o gasto. Tente novamente.", e.rascunho.aviso)
        assertFalse(e.rascunho.salvando)
        assertFalse(e.concluido)
        assertEquals("Almoço", e.rascunho.titulo)
        assertTrue("dá para tentar de novo", e.rascunho.podeSalvar)
    }

    @Test fun semEspacoMostraAFraseDoErro() {
        val vm = lancar(viagemComGastoHoje())
        preencher(vm)
        repo.erroNaProximaEscrita = ErroSemEspaco()
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(
            "Sem espaço no celular e sem internet: o gasto se perderia ao fechar o app. Libere espaço ou conecte à internet.",
            vm.estado.value.rascunho.aviso,
        )
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun diaApagadoMostraAFraseDoErroENaoFecha() {
        val vm = lancar(viagemComGastoHoje())
        preencher(vm)
        repo.erroNaProximaEscrita = DiaApagado()
        vm.salvar()
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertEquals(DiaApagado.MENSAGEM, e.rascunho.aviso)
        assertFalse(e.rascunho.salvando)
        assertFalse(e.concluido)
        assertEquals("Almoço", e.rascunho.titulo)
        assertTrue(repo.gastosGravados.isEmpty())
    }

    // endregion

    // region Erro de leitura do banco

    @Test fun erroDoBancoAntesDeIniciarMostraFalhaETentarDeNovoAbreOFormulario() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id, repositorio = repositorioComPrimeiraViagemIlegivel())

        val falha = vm.estado.value
        assertFalse(falha.carregando)
        assertTrue(falha.leituraFalhou)
        assertEquals(ERRO_LER_DADOS, falha.erro)
        assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", falha.erro?.mensagem)

        vm.tentarLerDeNovo()
        scheduler.advanceUntilIdle()

        val recuperado = vm.estado.value
        assertFalse(recuperado.carregando)
        assertFalse(recuperado.leituraFalhou)
        assertNull(recuperado.erro)
        assertEquals("Padaria", recuperado.rascunho.titulo)
        assertEquals(d(5), recuperado.diaEscolhido?.data)
    }

    @Test fun erroDoBancoDepoisDeIniciadoNaoApagaOQueFoiDigitado() {
        val viagem = viagemComGastoHoje()
        val fluxo = FluxoQuebravel<Viagem?>(viagem)
        val repositorio = object : Repositorio by repo {
            override fun observarViagem(cicloId: UUID): Flow<Viagem?> = fluxo.flow
        }
        val vm = lancar(viagem, repositorio = repositorio)
        vm.mudarTitulo("Almoço no centro")
        vm.mudarValor("43,10")

        fluxo.quebrar()
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertEquals(ERRO_LER_DADOS, e.erro)
        assertFalse(e.leituraFalhou)
        assertEquals(viagem.id, e.viagem?.id)
        assertEquals("Almoço no centro", e.rascunho.titulo)
        assertEquals("43,10", e.rascunho.valorTexto)
    }

    // endregion

    // region Faixa da diária

    @Test fun faixaHojeAindaSobra() {
        val vm = lancar(viagemComGastoHoje())
        vm.mudarValor("50")
        val faixa = vm.estado.value.faixa as FaixaDiaria.Sobra
        assertEquals(0, dec("300").compareTo(faixa.valor))
    }

    @Test fun faixaPassaDaDiaria() {
        val vm = lancar(viagemComGastoHoje())
        vm.mudarValor("400")
        val faixa = vm.estado.value.faixa as FaixaDiaria.Passa
        assertEquals(0, dec("50").compareTo(faixa.valor))
    }

    @Test fun faixaSomeEmOutroDia() {
        val viagem = viagemComGastoHoje()
        val vm = lancar(viagem)
        vm.mudarValor("50")
        vm.escolherDia(viagem.dias.first { it.data == d(6) }.id)
        assertNull(vm.estado.value.faixa)
    }

    @Test fun faixaNaEdicaoDescontaOValorOriginal() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id)
        // Sem mudar nada: 450 − 100 (o próprio gasto já contado) + 100 − 100 = 350.
        assertEquals(0, dec("350").compareTo((vm.estado.value.faixa as FaixaDiaria.Sobra).valor))
        vm.mudarValor("120")
        assertEquals(0, dec("330").compareTo((vm.estado.value.faixa as FaixaDiaria.Sobra).valor))
    }

    // endregion

    // region Editar

    @Test fun editarCarregaOGastoSalvo() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val e = editar(viagem, gasto.id).estado.value
        assertTrue(e.editando)
        assertFalse(e.carregando)
        assertEquals("Padaria", e.rascunho.titulo)
        assertEquals("100,00", e.rascunho.valorTexto)
        assertEquals(d(5), e.diaEscolhido?.data)
    }

    @Test fun editarTrocandoDeDia() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id)
        val dia7 = viagem.dias.first { it.data == d(7) }
        vm.escolherDia(dia7.id)
        vm.salvar()
        scheduler.advanceUntilIdle()

        val gravado = repo.gastosGravados.single()
        assertEquals(gasto.id, gravado.gastoId)
        assertEquals(dia7.id, gravado.diaId)
        assertTrue(vm.estado.value.concluido)
    }

    /** O banco emite de novo depois de cada escrita: o que foi digitado não é sobrescrito. */
    @Test fun novaEmissaoDoBancoNaoApagaOQueFoiDigitado() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id)
        vm.mudarTitulo("Padaria do centro")
        repo.viagens.value = listOf(viagem.copy(titulo = "Outra"))
        scheduler.advanceUntilIdle()
        assertEquals("Padaria do centro", vm.estado.value.rascunho.titulo)
    }

    @Test fun gastoApagadoDuranteAEdicao() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id)
        repo.viagens.value = listOf(viagem.copy(dias = viagem.dias.map { it.copy(gastos = emptyList()) }))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.gastoNaoEncontrado)
    }

    @Test fun gastoApagadoAoSalvarEdicaoMostraAFraseENaoFecha() {
        val viagem = viagemComGastoHoje()
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = editar(viagem, gasto.id)
        vm.mudarTitulo("Jantar")
        repo.erroNaProximaEscrita = GastoApagado()

        vm.salvar()
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertEquals(GastoApagado.MENSAGEM, e.rascunho.aviso)
        assertFalse(e.rascunho.salvando)
        assertFalse(e.concluido)
        assertTrue(repo.gastosGravados.isEmpty())
    }

    @Test fun menuDeDatasTemUmDiaPorData() {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val duplicataAntiga = base.dias[1].copy(id = UUID.randomUUID())
        val doServidor = base.dias[1].copy(backendId = 9L)
        val viagem = base.copy(dias = listOf(base.dias[0], duplicataAntiga, doServidor, base.dias[2]))
        val dias = lancar(viagem).estado.value.dias
        assertEquals(listOf(d(1), d(2), d(3)), dias.map { it.data })
        assertEquals(doServidor.id, dias[1].id)
    }

    // endregion

    // region Aviso de diária (fase 6a, docs/open-finance-e-atalhos-android.md §3.2)

    private fun comAvisos(viagem: Viagem, avisos: BancadaDeAvisos, gastoId: UUID? = null): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        repo.refletirGastosCriados = true
        val salvo = SavedStateHandle()
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        gastoId?.let { salvo[LancarGastoViewModel.ARG_GASTO_ID] = it.toString() }
        return LancarGastoViewModel(repo, relogio, salvo, avisos.avisos).also { scheduler.advanceUntilIdle() }
    }

    private fun bancadaDeAvisos() = BancadaDeAvisos(CoroutineScope(StandardTestDispatcher(scheduler)))

    @Test fun salvarGastoDeHojeQueChegaA80PorCentoAvisa() {
        val avisos = bancadaDeAvisos()
        val vm = comAvisos(viagemComGastoHoje(), avisos)
        preencher(vm, titulo = "Jantar", valor = "300") // 100 + 300 = 400 de 450
        vm.salvar()
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.concluido)
        val (_, conteudo) = avisos.notificador.enviadas.single()
        assertEquals("Você usou 80% da diária de hoje", conteudo.titulo)
        assertEquals("Ainda dá para gastar R$ 50,00 em Cuiabá.", conteudo.corpo)
    }

    @Test fun salvarGastoDeOntemNaoAvisa() {
        val avisos = bancadaDeAvisos()
        val viagem = viagemComGastoHoje()
        val vm = comAvisos(viagem, avisos)
        preencher(vm, titulo = "Jantar", valor = "400")
        vm.escolherDia(viagem.dias.first { it.data == d(4) }.id)
        vm.salvar()
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.concluido)
        assertTrue(avisos.notificador.enviadas.isEmpty())
        assertTrue(avisos.guarda.chaves.isEmpty())
    }

    @Test fun editarGastoDeHojeAvisaComAViagemRelida() {
        val avisos = bancadaDeAvisos()
        val base = viagemDeTeste(ida = d(1), volta = d(10))
        val viagem = base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(5)) dia.copy(gastos = listOf(gastoDeTeste(valor = dec("500"), diaId = dia.id))) else dia
            },
        )
        val gasto = viagem.dias.first { it.data == d(5) }.gastos.single()
        val vm = comAvisos(viagem, avisos, gastoId = gasto.id)
        vm.mudarTitulo("Hotel")
        vm.salvar()
        scheduler.advanceUntilIdle()

        val (_, conteudo) = avisos.notificador.enviadas.single()
        assertEquals("Passou R$ 50,00 da diária", conteudo.titulo)
    }

    @Test fun falhaAoSalvarNaoAvisa() {
        val avisos = bancadaDeAvisos()
        val vm = comAvisos(viagemComGastoHoje(), avisos)
        preencher(vm, valor = "300")
        repo.erroNaProximaEscrita = IllegalStateException("qualquer")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(avisos.notificador.enviadas.isEmpty())
    }

    // endregion

    // region Lançar de novo (copiarDe)

    @Test fun copiarPreencheCamposComoGastoNovoNoDiaDeHoje() {
        val (viagem, origem) = viagemComOrigem()
        val e = copiar(viagem, origem.id).estado.value
        assertFalse(e.editando)
        assertNull(e.rascunho.gastoId)
        assertEquals("Táxi", e.rascunho.titulo)
        assertEquals("1.183,50", e.rascunho.valorTexto)
        assertEquals(Categoria.TRANSPORTE, e.rascunho.categoria)
        assertTrue(e.rascunho.camposEditados.isEmpty())
        assertEquals(d(5), e.diaEscolhido?.data)
    }

    private fun copiarComMoeda(
        viagem: Viagem,
        origem: Gasto,
        repositorio: Repositorio,
        api: CotacaoContada,
    ): LancarGastoViewModel {
        val salvo = SavedStateHandle()
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        salvo[LancarGastoViewModel.ARG_COPIAR_DE] = origem.id.toString()
        return LancarGastoViewModel(repositorio, relogio, salvo, cotacaoApi = api)
    }

    private fun copiaDaViagem(viagem: Viagem, origem: Gasto): GastoComViagem =
        GastoComViagem(origem, viagem.dias.first { it.id == origem.diaId }, viagem)

    private fun conferirCopiaEmReais(vm: LancarGastoViewModel, origem: Gasto, api: CotacaoContada) {
        val r = vm.estado.value.rascunho
        assertEquals("BRL", r.moeda)
        assertEquals("49,90", r.valorTexto)
        assertEquals(0, origem.valor.compareTo(r.valor))
        assertTrue(api.pedidas.isEmpty())

        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(MoedaDoGasto.Reais, repo.moedasGravadas.single())
        assertEquals(0, origem.valor.compareTo(repo.gastosGravados.single().valor))
        assertTrue(api.pedidas.isEmpty())
    }

    @Test fun copiarEmViagemEmEuroComViagemChegandoAntesMantemReais() {
        val (base, origem) = viagemComOrigem(valor = dec("49.90"))
        val viagem = base.copy(moeda = "EUR")
        repo.viagens.value = listOf(viagem)
        val esperaCopia = CompletableDeferred<Unit>()
        val api = CotacaoContada()
        val repositorio = RepositorioComCopia(repo, copiaDaViagem(viagem, origem), esperaCopia)
        val vm = copiarComMoeda(viagem, origem, repositorio, api)
        scheduler.advanceUntilIdle()

        esperaCopia.complete(Unit)
        scheduler.advanceUntilIdle()

        conferirCopiaEmReais(vm, origem, api)
    }

    @Test fun copiarEmViagemEmEuroComViagemChegandoDepoisMantemReais() {
        val (base, origem) = viagemComOrigem(valor = dec("49.90"))
        val viagem = base.copy(moeda = "EUR")
        val api = CotacaoContada()
        val repositorio = RepositorioComCopia(repo, copiaDaViagem(viagem, origem))
        val vm = copiarComMoeda(viagem, origem, repositorio, api)
        scheduler.advanceUntilIdle()
        assertEquals("Táxi", vm.estado.value.rascunho.titulo)

        repo.viagens.value = listOf(viagem)
        scheduler.advanceUntilIdle()

        conferirCopiaEmReais(vm, origem, api)
    }

    @Test fun copiarOutraMoedaTrazMoedaEValorOriginalEPedeCotacaoNova() {
        val (viagem, origem) = viagemComOrigem()
        val emEuro = origem.copy(moedaOriginal = "EUR", valorOriginal = dec("12.50"), cotacao = dec("6.21"))
        val emOutraMoeda = viagem.copy(
            dias = viagem.dias.map { dia -> if (dia.id == origem.diaId) dia.copy(gastos = listOf(emEuro)) else dia },
        )

        val e = copiar(emOutraMoeda, origem.id).estado.value

        assertEquals("EUR", e.rascunho.moeda)
        assertEquals("12,50", e.rascunho.valorTexto)
        assertEquals("", e.rascunho.cotacaoTexto)
        assertTrue(e.rascunho.precisaDeSugestao)
    }

    @Test fun copiarSemDiaDeHojeNaoCaiNoPrimeiroDia() {
        val base = viagemDeTeste(ida = d(20), volta = d(25))
        val origem = gastoDeTeste(titulo = "Táxi", diaId = base.dias[0].id)
        val viagem = base.copy(
            dias = base.dias.map { dia -> if (dia.id == origem.diaId) dia.copy(gastos = listOf(origem)) else dia },
        )
        val e = copiar(viagem, origem.id).estado.value
        assertEquals("Táxi", e.rascunho.titulo)
        assertNull("sem dia de hoje, fica por escolher", e.rascunho.diaId)
    }

    @Test fun salvarCopiaCriaGastoSemComprovanteENaoTocaNoOriginal() {
        val (viagem, origem) = viagemComOrigem()
        val vm = copiar(viagem, origem.id)
        vm.salvar()
        scheduler.advanceUntilIdle()

        val gravado = repo.gastosGravados.single()
        assertNull(gravado.gastoId)
        assertEquals(viagem.dias.first { it.data == d(5) }.id, gravado.diaId)
        assertEquals("Táxi", gravado.titulo)
        assertTrue(repo.comprovantesAnexados.isEmpty())
        assertTrue(repo.gastosGravados.none { it.gastoId == origem.id })
    }

    @Test fun gastoDeOrigemQueSumiuAbreFormularioVazioComDiaDeHoje() {
        val viagem = viagemComGastoHoje()
        val e = copiar(viagem, UUID.randomUUID()).estado.value
        assertEquals("", e.rascunho.titulo)
        assertEquals("", e.rascunho.valorTexto)
        assertFalse(e.editando)
        assertNull(e.erro)
        assertEquals(d(5), e.diaEscolhido?.data)
    }

    @Test fun erroAoLerOGastoCopiadoMostraOErroDeLeitura() {
        val (viagem, origem) = viagemComOrigem()
        val repositorio = object : Repositorio by repo {
            override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> = flow {
                throw IllegalStateException("página corrompida")
            }
        }

        val e = copiar(viagem, origem.id, repositorio = repositorio).estado.value

        assertEquals(ERRO_LER_DADOS, e.erro)
        assertFalse(e.leituraFalhou)
        assertEquals("", e.rascunho.titulo)
        assertEquals(d(5), e.diaEscolhido?.data)
    }

    @Test fun processoMortoNaoRecopiaPorCimaDoDigitado() {
        val (viagem, origem) = viagemComOrigem()
        val salvo = SavedStateHandle()
        val vm = copiar(viagem, origem.id, salvo)
        vm.mudarTitulo("Táxi do aeroporto")

        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertEquals("Táxi do aeroporto", r.titulo)
        assertEquals("1.183,50", r.valorTexto)
        assertEquals(Categoria.TRANSPORTE, r.categoria)
    }

    // endregion

    // region SavedStateHandle

    @Test fun recriarComOSavedStateHandleRestauraODigitado() {
        val viagem = viagemComGastoHoje()
        val salvo = SavedStateHandle()
        val vm = lancar(viagem, salvo)
        preencher(vm, titulo = "Táxi", valor = "35,50")
        vm.escolherCategoria(Categoria.TRANSPORTE)
        val dia6 = viagem.dias.first { it.data == d(6) }
        vm.escolherDia(dia6.id)

        // O Android matou o processo: um ViewModel novo com o mesmo estado salvo.
        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertEquals("Táxi", r.titulo)
        assertEquals("35,50", r.valorTexto)
        assertEquals(Categoria.TRANSPORTE, r.categoria)
        assertEquals(dia6.id, r.diaId)
    }

    @Test fun salvarLimpaOEstadoSalvo() {
        val salvo = SavedStateHandle()
        val vm = lancar(viagemComGastoHoje(), salvo)
        preencher(vm)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertFalse(salvo.contains("rascunho_titulo"))
        assertFalse(salvo.contains("rascunho_quem_pagou"))
        assertFalse(salvo.contains("rascunho_quem_pagou_inicial"))
    }

    // endregion

    // region Quem pagou

    /** A viagem com o gasto de hoje ("Padaria") marcado com [marca]. */
    private fun viagemComMarca(marca: QuemPagou?): Pair<Viagem, Gasto> {
        val base = viagemComGastoHoje()
        val viagem = base.copy(
            dias = base.dias.map { dia -> dia.copy(gastos = dia.gastos.map { it.copy(quemPagou = marca) }) },
        )
        return viagem to viagem.dias.first { it.data == d(5) }.gastos.single()
    }

    /** O sync trouxe uma marca posta em outro aparelho: o repositório passa a emitir o gasto com ela. */
    private fun trocarMarcaNoRepositorio(viagem: Viagem, gastoId: UUID, marca: QuemPagou?) {
        repo.viagens.value = listOf(
            viagem.copy(
                dias = viagem.dias.map { dia ->
                    dia.copy(gastos = dia.gastos.map { if (it.id == gastoId) it.copy(quemPagou = marca) else it })
                },
            ),
        )
    }

    private fun salvarEPegarMarca(vm: LancarGastoViewModel): MarcaQuemPagou {
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.concluido)
        return repo.marcasGravadas.single()
    }

    @Test fun lancarComCadaMarcaChegaComoMarcar() {
        for (marca in QuemPagou.entries) {
            repo.marcasGravadas.clear()
            val vm = lancar(viagemComGastoHoje())
            preencher(vm)
            vm.escolherQuemPagou(marca)
            assertEquals(marca.name, MarcaQuemPagou.Marcar(marca), salvarEPegarMarca(vm))
        }
    }

    @Test fun lancarSemTocarNoSeletorChegaComoNaoMexeu() {
        val vm = lancar(viagemComGastoHoje())
        assertNull("o padrão é \"Não informado\"", vm.estado.value.rascunho.quemPagou)
        preencher(vm)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    @Test fun lancarEscolhendoNaoInformadoChegaComoNaoMexeu() {
        val vm = lancar(viagemComGastoHoje())
        preencher(vm)
        vm.escolherQuemPagou(QuemPagou.PROPRIO)
        vm.escolherQuemPagou(null)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    @Test fun editarAbreNaMarcaGravada() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.EMPRESA)
        val r = editar(viagem, gasto.id).estado.value.rascunho
        assertEquals(QuemPagou.EMPRESA, r.quemPagou)
        assertEquals(QuemPagou.EMPRESA, r.quemPagouInicial)
    }

    @Test fun editarSemMexerChegaComoNaoMexeu() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val vm = editar(viagem, gasto.id)
        vm.mudarTitulo("Padaria do centro")
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    @Test fun editarTrocandoAMarcaChegaComoMarcarNova() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val vm = editar(viagem, gasto.id)
        vm.escolherQuemPagou(QuemPagou.ADIANTAMENTO)
        assertEquals(MarcaQuemPagou.Marcar(QuemPagou.ADIANTAMENTO), salvarEPegarMarca(vm))
    }

    @Test fun editarVoltandoANaoInformadoChegaComoMarcarNull() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.EMPRESA)
        val vm = editar(viagem, gasto.id)
        vm.escolherQuemPagou(null)
        assertEquals(MarcaQuemPagou.Marcar(null), salvarEPegarMarca(vm))
    }

    @Test fun escolherAMesmaOpcaoChegaComoNaoMexeu() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val vm = editar(viagem, gasto.id)
        vm.escolherQuemPagou(QuemPagou.PROPRIO)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    @Test fun trocarEVoltarParaAMarcaGravadaChegaComoNaoMexeu() {
        val (viagem, gasto) = viagemComMarca(null)
        val vm = editar(viagem, gasto.id)
        vm.escolherQuemPagou(QuemPagou.EMPRESA)
        vm.escolherQuemPagou(null)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    /** Com mudança de nota o caminho é o `editarGastoComComprovante`: a marca vai junto. */
    @Test fun editarRemovendoANotaLevaAMarca() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        repo.viagens.value = listOf(viagem)
        val salvo = SavedStateHandle(
            mapOf(
                LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString(),
                LancarGastoViewModel.ARG_GASTO_ID to gasto.id.toString(),
            ),
        )
        // O trabalho pesado (com nota) no agendador do teste, para o `advanceUntilIdle` esperar.
        val vm = LancarGastoViewModel(repo, relogio, salvo, trabalho = StandardTestDispatcher(scheduler))
            .also { scheduler.advanceUntilIdle() }
        assertTrue(vm.estado.value.notaSalva)
        vm.removerComprovante()
        vm.escolherQuemPagou(QuemPagou.EMPRESA)
        assertEquals(MarcaQuemPagou.Marcar(QuemPagou.EMPRESA), salvarEPegarMarca(vm))
        assertEquals(listOf(gasto.id), repo.comprovantesRemovidos)
    }

    /** "Lançar de novo" copia só descrição, categoria e valor (o `init(copiando:)` do iPhone): nasce "Não informado". */
    @Test fun lancarDeNovoNaoCopiaQuemPagou() {
        val (base, origem) = viagemComOrigem()
        val marcado = origem.copy(quemPagou = QuemPagou.PROPRIO)
        val viagem = base.copy(
            dias = base.dias.map { dia -> dia.copy(gastos = dia.gastos.map { if (it.id == origem.id) marcado else it }) },
        )
        val vm = copiar(viagem, origem.id, repositorio = RepositorioComCopia(repo, copiaDaViagem(viagem, marcado)))
        assertEquals("Táxi", vm.estado.value.rascunho.titulo)
        assertNull(vm.estado.value.rascunho.quemPagou)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(vm))
    }

    @Test fun processoMortoGuardaAMarcaEscolhida() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val salvo = SavedStateHandle()
        val vm = editar(viagem, gasto.id, salvo)
        vm.escolherQuemPagou(null)

        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertNull(r.quemPagou)
        assertEquals(QuemPagou.PROPRIO, r.quemPagouInicial)
        assertEquals(MarcaQuemPagou.Marcar(null), salvarEPegarMarca(recriado))
    }

    @Test fun processoMortoSemMexerNoSeletorNaoApagaAMarcaDeOutraPessoa() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val salvo = SavedStateHandle()
        val vm = editar(viagem, gasto.id, salvo)
        vm.mudarTitulo("Padaria do centro")
        trocarMarcaNoRepositorio(viagem, gasto.id, QuemPagou.EMPRESA)

        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertEquals("Padaria do centro", r.titulo)
        assertEquals(QuemPagou.PROPRIO, r.quemPagou)
        assertEquals(QuemPagou.PROPRIO, r.quemPagouInicial)
        assertEquals(MarcaQuemPagou.NaoMexeu, salvarEPegarMarca(recriado))
    }

    @Test fun processoMortoComMarcaEscolhidaMandaAEscolhaMesmoComOutraNoBanco() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val salvo = SavedStateHandle()
        val vm = editar(viagem, gasto.id, salvo)
        vm.mudarTitulo("Padaria do centro")
        vm.escolherQuemPagou(QuemPagou.ADIANTAMENTO)
        trocarMarcaNoRepositorio(viagem, gasto.id, QuemPagou.EMPRESA)

        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertEquals(QuemPagou.ADIANTAMENTO, r.quemPagou)
        assertEquals(QuemPagou.PROPRIO, r.quemPagouInicial)
        assertEquals(MarcaQuemPagou.Marcar(QuemPagou.ADIANTAMENTO), salvarEPegarMarca(recriado))
    }

    /** Estado guardado por versão anterior, sem a chave da marca inicial: vale a do banco, como antes. */
    @Test fun estadoSalvoSemAChaveDaMarcaInicialUsaADoBanco() {
        val (viagem, gasto) = viagemComMarca(QuemPagou.PROPRIO)
        val salvo = SavedStateHandle()
        val vm = editar(viagem, gasto.id, salvo)
        vm.mudarTitulo("Padaria do centro")
        salvo.remove<Any>("rascunho_quem_pagou_inicial")
        trocarMarcaNoRepositorio(viagem, gasto.id, QuemPagou.EMPRESA)

        val recriado = LancarGastoViewModel(repo, relogio, salvo).also { scheduler.advanceUntilIdle() }
        val r = recriado.estado.value.rascunho
        assertEquals(QuemPagou.PROPRIO, r.quemPagou)
        assertEquals(QuemPagou.EMPRESA, r.quemPagouInicial)
        assertEquals(MarcaQuemPagou.Marcar(QuemPagou.PROPRIO), salvarEPegarMarca(recriado))
    }

    // endregion
}
