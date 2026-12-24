package br.com.softspend.app.viewmodels

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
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
 * `ComparacaoViagensTelaTests.swift` do iOS sobre o
 * `ComparacaoViagensViewModel` (docs/telas-dividir-e-comparar.md §2.4): JVM,
 * com o `FakeRepositorioViagens`. Hoje é 05/07/2026 em São Paulo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparacaoViagensViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")), fuso = { fuso })
    }
    private val hoje = LocalDate.of(2026, 7, 5)

    @Before fun preparar() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        repo.viagens.value = emptyList()
    }

    @After fun limpar() = Dispatchers.resetMain()

    private fun vm(): ComparacaoViagensViewModel {
        val vm = ComparacaoViagensViewModel(repo, relogio)
        scheduler.advanceUntilIdle()
        return vm
    }

    private fun ComparacaoViagensViewModel.modelo(): ModeloComparacaoViagens {
        val atual = estado.value
        check(atual is EstadoComparacaoViagens.Pronto) { "esperava Pronto, veio $atual" }
        return atual.modelo
    }

    private fun dec(s: String) = BigDecimal(s)
    private fun junho(n: Int) = LocalDate.of(2026, 6, n)

    /**
     * Viagem com os [gastos] (categoria e valor) no primeiro dia. O
     * `gasto_total` gravado é a soma, a menos que [gastoTotal] diga outro
     * (viagem incompleta no aparelho).
     */
    private fun viagem(
        titulo: String = "Cuiabá, MT",
        ida: LocalDate,
        volta: LocalDate = ida,
        gastos: List<Pair<Categoria, String>> = listOf(Categoria.ALIMENTACAO to "100"),
        gastoTotal: String? = null,
        diaria: String = "100",
    ): Viagem {
        val base = viagemDeTeste(titulo = titulo, ida = ida, volta = volta, diaria = dec(diaria))
        val soma = gastos.fold(BigDecimal.ZERO) { acc, (_, v) -> acc.add(dec(v)) }
        return base.copy(
            gastoTotal = gastoTotal?.let { dec(it) } ?: soma,
            dias = base.dias.mapIndexed { i, dia ->
                if (i != 0) dia else dia.copy(
                    gastos = gastos.map { (cat, v) -> gastoDeTeste(valor = dec(v), diaId = dia.id).copy(categoria = cat) },
                )
            },
        )
    }

    private fun assertValor(esperado: String, atual: BigDecimal) =
        assertEquals("esperava $esperado, veio $atual", 0, dec(esperado).compareTo(atual))

    // region Lista

    @Test fun listaVaziaFicaProntaSemComparacao() {
        val vm = vm()
        val modelo = vm.modelo()
        assertTrue(modelo.viagens.isEmpty())
        assertFalse(modelo.comparavel)
        assertNull(modelo.avisoIncompletas)
    }

    @Test fun naoLeOServidor() {
        repo.viagens.value = listOf(viagem(ida = junho(1)), viagem(ida = junho(3)))
        vm()
        assertEquals(0, repo.chamadasAtualizar)
        assertEquals(0, repo.chamadasCarregarMais)
        assertTrue(repo.viagensAbertas.isEmpty())
    }

    @Test fun umaViagemNaoBastaParaComparar() {
        repo.viagens.value = listOf(viagem(ida = junho(1)))
        val modelo = vm().modelo()
        assertEquals(1, modelo.viagens.size)
        assertFalse(modelo.comparavel)
    }

    @Test fun soViagemDeConvidadoCaiNoVazioSemAviso() {
        repo.viagens.value = listOf(viagem(ida = junho(1)).copy(papel = PapelNaViagem.CONVIDADO))
        val modelo = vm().modelo()
        assertTrue(modelo.viagens.isEmpty())
        assertFalse(modelo.comparavel)
        assertNull(modelo.avisoIncompletas)
    }

    @Test fun duasViagensComparamComAMaisRecentePrimeiro() {
        val antiga = viagem(titulo = "Recife, PE", ida = junho(1), volta = junho(2))
        val recente = viagem(titulo = "Natal, RN", ida = junho(10), volta = junho(12))
        repo.viagens.value = listOf(antiga, recente)
        val modelo = vm().modelo()
        assertTrue(modelo.comparavel)
        assertEquals(listOf(recente.id, antiga.id), modelo.viagens.map { it.id })
    }

    @Test fun onzeViagensCortamEmDezComAMaisRecentePrimeiro() {
        val viagens = (1..11).map { viagem(titulo = "V$it", ida = junho(it)) }
        repo.viagens.value = viagens.shuffled(java.util.Random(7))
        val modelo = vm().modelo()
        assertEquals(10, modelo.viagens.size)
        assertEquals((11 downTo 2).map { viagens[it - 1].id }, modelo.viagens.map { it.id })
        assertTrue(modelo.viagens.none { it.id == viagens[0].id })
    }

    @Test fun emAndamentoEProximaNaoEntram() {
        repo.viagens.value = listOf(
            viagem(ida = junho(1)),
            viagem(ida = LocalDate.of(2026, 7, 4), volta = LocalDate.of(2026, 7, 8)),
            viagem(ida = LocalDate.of(2026, 8, 1)),
        )
        assertEquals(1, vm().modelo().viagens.size)
    }

    @Test fun listaAcompanhaOBanco() {
        val vm = vm()
        repo.viagens.value = listOf(viagem(ida = junho(1)), viagem(ida = junho(3)))
        scheduler.advanceUntilIdle()
        assertEquals(2, vm.modelo().viagens.size)
    }

    // endregion

    // region Viagens incompletas

    @Test fun viagemIncompletaFicaDeForaComAvisoNoSingular() {
        val completa = viagem(ida = junho(1))
        val incompleta = viagem(ida = junho(10), gastoTotal = "500")
        repo.viagens.value = listOf(completa, incompleta)
        val modelo = vm().modelo()
        assertEquals(listOf(completa.id), modelo.viagens.map { it.id })
        assertEquals(1, modelo.incompletas)
        assertEquals(
            "1 viagem ficou de fora porque os dados dela ainda não estão completos neste celular.",
            modelo.avisoIncompletas,
        )
    }

    @Test fun viagensIncompletasFicamDeForaComAvisoNoPlural() {
        repo.viagens.value = listOf(
            viagem(ida = junho(1)),
            viagem(ida = junho(3)),
            viagem(ida = junho(10), gastoTotal = "500"),
            viagem(ida = junho(12), gastoTotal = "0"),
        )
        val modelo = vm().modelo()
        assertEquals(2, modelo.viagens.size)
        assertEquals(2, modelo.incompletas)
        assertEquals(
            "2 viagens ficaram de fora porque os dados delas ainda não estão completos neste celular.",
            modelo.avisoIncompletas,
        )
    }

    @Test fun gastoTotalComOutraEscalaNaoEIncompleto() {
        repo.viagens.value = listOf(viagem(ida = junho(1), gastoTotal = "100.00"))
        val modelo = vm().modelo()
        assertEquals(1, modelo.viagens.size)
        assertEquals(0, modelo.incompletas)
    }

    // endregion

    // region Porcentagens e segmentos

    @Test fun tresTercosSomam100Com34_33_33() {
        val partes = ModeloComparacaoViagens.porcentagens(
            mapOf(Categoria.LAZER to dec("1"), Categoria.ALIMENTACAO to dec("1"), Categoria.TRANSPORTE to dec("1")),
            dec("3"),
        )
        assertEquals(listOf(34, 33, 33), partes.map { it.porcentagem })
        // Empate no resto e no valor: a ordem das categorias decide quem leva o ponto.
        assertEquals(listOf(Categoria.ALIMENTACAO, Categoria.TRANSPORTE, Categoria.LAZER), partes.map { it.categoria })
        assertEquals(100, partes.sumOf { it.porcentagem })
    }

    @Test fun maiorRestoLevaOPontoQueFalta() {
        // 41,5 / 30,3 / 28,2: o chão soma 99 e o ponto vai para o maior resto (0,5).
        val partes = ModeloComparacaoViagens.porcentagens(
            mapOf(
                Categoria.ALIMENTACAO to dec("41.5"),
                Categoria.TRANSPORTE to dec("30.3"),
                Categoria.LAZER to dec("28.2"),
            ),
            dec("100"),
        )
        assertEquals(listOf(42, 30, 28), partes.map { it.porcentagem })
        assertEquals(100, partes.sumOf { it.porcentagem })
    }

    @Test fun restoDecideMesmoContraOValor() {
        // 60,1 / 39,9: o chão dá 60 + 39; o ponto vai para o 39,9 (resto 0,9), não para o maior valor.
        val partes = ModeloComparacaoViagens.porcentagens(
            mapOf(Categoria.COMPRAS to dec("60.1"), Categoria.OUTROS to dec("39.9")),
            dec("100"),
        )
        assertEquals(listOf(Categoria.COMPRAS to 60, Categoria.OUTROS to 40), partes.map { it.categoria to it.porcentagem })
    }

    @Test fun divisaoQueNaoTerminaSoma100() {
        // 3/7, 2/7 e 2/7 dão 42,85…, 28,57… e 28,57…: o chão soma 98 e sobram dois pontos;
        // o segundo desempata pela ordem das categorias (Transporte antes de Lazer).
        val partes = ModeloComparacaoViagens.porcentagens(
            mapOf(Categoria.ALIMENTACAO to dec("3"), Categoria.TRANSPORTE to dec("2"), Categoria.LAZER to dec("2")),
            dec("7"),
        )
        assertEquals(listOf(43, 29, 28), partes.map { it.porcentagem })
        assertEquals(100, partes.sumOf { it.porcentagem })
    }

    @Test fun totalZeroNaoTemPorcentagem() {
        assertTrue(ModeloComparacaoViagens.porcentagens(mapOf(Categoria.LAZER to dec("0")), dec("0")).isEmpty())
    }

    @Test fun categoriaComValorZeroFicaDeForaESegmentosSeguemAOrdemDasCategorias() {
        repo.viagens.value = listOf(
            viagem(
                ida = junho(1),
                gastos = listOf(
                    Categoria.OUTROS to "10",
                    Categoria.COMPRAS to "0",
                    Categoria.TRANSPORTE to "30",
                    Categoria.ALIMENTACAO to "60",
                ),
            ),
        )
        val v = vm().modelo().viagens.single()
        assertEquals(
            listOf(Categoria.ALIMENTACAO, Categoria.TRANSPORTE, Categoria.OUTROS),
            v.segmentos.map { it.categoria },
        )
        assertTrue(v.segmentos.all { it.viagemId == v.id })
        assertEquals(listOf(Categoria.ALIMENTACAO, Categoria.TRANSPORTE, Categoria.OUTROS), v.categorias.map { it.categoria })
        assertEquals(listOf(60, 30, 10), v.categorias.map { it.porcentagem })
        assertEquals("Alimentação 60% · Transporte 30% · Outros 10%", v.textoPorcentagens)
    }

    // endregion

    // region Erro de leitura

    @Test fun erroDeLeituraMostraAMensagemENaoUmaListaVazia() {
        repo.erroNaLeitura = IllegalStateException("banco")
        val vm = vm()
        assertEquals(
            EstadoComparacaoViagens.Erro("Não foi possível ler suas viagens agora. Tente de novo."),
            vm.estado.value,
        )
        assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", ComparacaoViagensViewModel.MENSAGEM_ERRO_LEITURA)
    }

    @Test fun tentarDeNovoRecupera() {
        repo.viagens.value = listOf(viagem(ida = junho(1)), viagem(ida = junho(3)))
        repo.erroNaLeitura = IllegalStateException("banco")
        val vm = vm()
        assertTrue(vm.estado.value is EstadoComparacaoViagens.Erro)
        vm.tentarDeNovo()
        scheduler.advanceUntilIdle()
        assertEquals(2, vm.modelo().viagens.size)
        assertEquals(0, repo.chamadasAtualizar)
    }

    // endregion

    // region Destaque

    @Test fun destaqueLigaEDesligaComOpacidade() {
        val a = viagem(ida = junho(1))
        val b = viagem(ida = junho(3))
        repo.viagens.value = listOf(a, b)
        val vm = vm()
        assertNull(vm.selecionada.value)
        assertEquals(1f, vm.opacidade(a.id), 0f)
        assertEquals(1f, vm.opacidade(b.id), 0f)

        vm.alternarSelecao(a.id)
        assertEquals(a.id, vm.selecionada.value)
        assertEquals(1f, vm.opacidade(a.id), 0f)
        assertEquals(0.4f, vm.opacidade(b.id), 0f)

        vm.alternarSelecao(b.id)
        assertEquals(b.id, vm.selecionada.value)

        vm.alternarSelecao(b.id)
        assertNull(vm.selecionada.value)
        assertEquals(1f, vm.opacidade(a.id), 0f)
    }

    @Test fun destaqueSomeQuandoAViagemSaiDaLista() {
        val a = viagem(ida = junho(1))
        val b = viagem(ida = junho(3))
        repo.viagens.value = listOf(a, b)
        val vm = vm()
        vm.alternarSelecao(a.id)
        repo.viagens.value = listOf(b)
        scheduler.advanceUntilIdle()
        assertNull(vm.selecionada.value)
    }

    @Test fun destaqueFicaQuandoAViagemContinua() {
        val a = viagem(ida = junho(1))
        val b = viagem(ida = junho(3))
        repo.viagens.value = listOf(a, b)
        val vm = vm()
        vm.alternarSelecao(a.id)
        repo.viagens.value = listOf(a, b, viagem(ida = junho(5)))
        scheduler.advanceUntilIdle()
        assertEquals(a.id, vm.selecionada.value)
    }

    // endregion

    // region Textos

    private fun naComparacao(
        dias: Int = 7,
        acima: Int = 2,
        categorias: List<CategoriaDaComparacao> = listOf(
            CategoriaDaComparacao(Categoria.ALIMENTACAO, dec("588"), 42),
            CategoriaDaComparacao(Categoria.TRANSPORTE, dec("420"), 30),
            CategoriaDaComparacao(Categoria.LAZER, dec("392"), 28),
        ),
    ) = ViagemNaComparacao(
        id = UUID.randomUUID(), titulo = "Fortaleza, CE", tituloCurto = "Fortaleza", dias = dias,
        gastoTotal = dec("1400"), mediaPorDia = dec("200"), diasAcimaDaDiaria = acima,
        segmentos = emptyList(), categorias = categorias,
    )

    @Test fun textoDiasNoSingularENoPlural() {
        assertEquals("1 dia", naComparacao(dias = 1).textoDias)
        assertEquals("7 dias", naComparacao(dias = 7).textoDias)
    }

    @Test fun textoDiasAcimaComZeroUmEDois() {
        assertEquals("Nenhum dia acima da diária", naComparacao(acima = 0).textoDiasAcima)
        assertEquals("1 dia acima da diária", naComparacao(acima = 1).textoDiasAcima)
        assertEquals("2 dias acima da diária", naComparacao(acima = 2).textoDiasAcima)
    }

    @Test fun descricaoAcessivelComDiasAcima() {
        assertEquals(
            "Fortaleza, 7 dias, total R$ 1.400,00, média R$ 200,00 por dia, 2 dias acima da diária. " +
                "Maior categoria: Alimentação, 42%.",
            naComparacao().descricaoAcessivel,
        )
    }

    @Test fun descricaoAcessivelSemDiasAcimaFicaEmMinuscula() {
        assertEquals(
            "Fortaleza, 7 dias, total R$ 1.400,00, média R$ 200,00 por dia, nenhum dia acima da diária. " +
                "Maior categoria: Alimentação, 42%.",
            naComparacao(acima = 0).descricaoAcessivel,
        )
    }

    @Test fun descricaoAcessivelSemCategoriaNaoTemMaiorCategoria() {
        assertEquals(
            "Fortaleza, 1 dia, total R$ 1.400,00, média R$ 200,00 por dia, 1 dia acima da diária.",
            naComparacao(dias = 1, acima = 1, categorias = emptyList()).descricaoAcessivel,
        )
    }

    @Test fun descricaoAcessivelMontadaDaViagemReal() {
        // 7 dias com diária de R$ 150 e os R$ 1.400 todos no primeiro dia: só ele passa da diária.
        val v = viagem(
            titulo = "Fortaleza, CE",
            ida = junho(10),
            volta = junho(16),
            gastos = listOf(Categoria.ALIMENTACAO to "588", Categoria.TRANSPORTE to "420", Categoria.LAZER to "392"),
            diaria = "150",
        )
        repo.viagens.value = listOf(v)
        val naTela = vm().modelo().viagens.single()
        assertValor("1400", naTela.gastoTotal)
        assertValor("200", naTela.mediaPorDia)
        assertEquals(1, naTela.diasAcimaDaDiaria)
        assertEquals(
            "Fortaleza, 7 dias, total R$ 1.400,00, média R$ 200,00 por dia, 1 dia acima da diária. " +
                "Maior categoria: Alimentação, 42%.",
            naTela.descricaoAcessivel,
        )
    }

    @Test fun tituloCurtoEOPedacoAntesDaVirgula() {
        repo.viagens.value = listOf(
            viagem(titulo = "Fortaleza, 20 a 25 de julho", ida = junho(1)),
            viagem(titulo = "Cuiabá, MT", ida = junho(3)),
            viagem(titulo = "Lisboa", ida = junho(5)),
            viagem(titulo = ", MT", ida = junho(7)),
        )
        val porTitulo = vm().modelo().viagens.associate { it.titulo to it.tituloCurto }
        assertEquals("Fortaleza", porTitulo["Fortaleza, 20 a 25 de julho"])
        assertEquals("Cuiabá", porTitulo["Cuiabá, MT"])
        assertEquals("Lisboa", porTitulo["Lisboa"])
        // Sem nome antes da vírgula, fica o título inteiro.
        assertEquals(", MT", porTitulo[", MT"])
    }

    // endregion
}
