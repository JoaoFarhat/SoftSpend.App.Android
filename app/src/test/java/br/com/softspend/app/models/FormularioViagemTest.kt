package br.com.softspend.app.models

import br.com.softspend.app.services.LimiteValor
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `FormularioViagemTests` do iOS (docs/telas-android.md §4.1), com os mesmos
 * nomes — menos os dois `criarViagem...` e o `totalNoTetoDoServidorSalva`, que
 * gravam pelo repositório e estão no `NovaViagemNoRepositorioTest`.
 */
class FormularioViagemTest {

    private fun d(dia: Int, mes: Int = 7): LocalDate = LocalDate.of(2026, mes, dia)
    private fun dec(s: String) = BigDecimal(s)
    private val hoje = d(20)

    private fun formulario(ida: Int = 20, volta: Int = 25) =
        FormularioViagem.novo(ida = d(ida), volta = d(volta), hoje = hoje)

    private fun assertValor(esperado: String, atual: BigDecimal?) {
        assertTrue("esperava $esperado, veio $atual", atual != null && atual.compareTo(BigDecimal(esperado)) == 0)
    }

    // region Dias

    @Test fun contaIdaEVolta() {
        assertEquals(6, formulario().dias)
        assertEquals(1, formulario(ida = 20, volta = 20).dias)
        assertEquals(0, FormularioViagem.novo(ida = d(25), volta = d(20), hoje = hoje).dias)
    }

    // endregion

    // region Campos ligados

    @Test fun diaria450EmSeisDiasDaTotal2700() {
        val f = formulario().editarDiaria("450")
        assertValor("2700", f.total)
        assertEquals("2.700,00", f.totalTexto)
        assertEquals("450", f.diariaTexto)
        assertEquals(FormularioViagem.Campo.DIARIA, f.ultimoEditado)
    }

    @Test fun totalCalculaDiaria() {
        val f = formulario().editarTotal("2.700,00")
        assertEquals("450,00", f.diariaTexto)
        assertEquals("2.700,00", f.totalTexto)
        assertEquals(FormularioViagem.Campo.TOTAL, f.ultimoEditado)
    }

    @Test fun totalQueNaoDivideArredondaSoADiaria() {
        val f = formulario(ida = 20, volta = 22).editarTotal("1000")
        assertEquals("333,33", f.diariaTexto)
        assertValor("1000", f.total)
    }

    @Test fun limparUmCampoLimpaOOutro() {
        val f = formulario().editarTotal("2700").editarTotal("")
        assertEquals("", f.diariaTexto)
        assertNull(f.total)
    }

    /** Diária digitada (diária fixa): mudar as datas mantém a diária e recalcula o total. */
    @Test fun mudarDatasComDiariaDigitadaMantemADiaria() {
        var f = formulario().editarDiaria("450")
        f = f.mudarVolta(d(28)) // 9 dias
        assertValor("450", f.diaria)
        assertEquals("4.050,00", f.totalTexto)
        f = f.mudarIda(d(26)) // 26 a 28 = 3 dias
        assertValor("450", f.diaria)
        assertEquals("1.350,00", f.totalTexto)
    }

    /** Total digitado (valor cheio da viagem): mudar as datas mantém o total e recalcula a diária. */
    @Test fun mudarDatasComTotalDigitadoMantemOTotal() {
        var f = formulario().editarTotal("2700")
        f = f.mudarVolta(d(28)) // 9 dias
        assertValor("2700", f.total)
        assertEquals("300,00", f.diariaTexto)
        f = f.mudarIda(d(26)) // 26 a 28 = 3 dias
        assertEquals("900,00", f.diariaTexto)
    }

    /** Viagem antiga aberta para editar (nada digitado ainda): vale o total. */
    @Test fun mudarDatasSemCampoDigitadoMantemOTotal() {
        val f = FormularioViagem.novo(ida = d(20), volta = d(25), hoje = hoje, total = dec("2700"))
            .mudarVolta(d(28))
        assertValor("2700", f.total)
        assertEquals("300,00", f.diariaTexto)
    }

    /** A última edição é a que vale: digitou a diária e depois o total, o total fica. */
    @Test fun ultimaEdicaoDecideQualCampoFica() {
        val f = formulario().editarDiaria("450").editarTotal("2700").mudarVolta(d(28))
        assertValor("2700", f.total)
        assertEquals("300,00", f.diariaTexto)
    }

    @Test fun idaDepoisDaVoltaEmpurraAVolta() {
        val f = formulario().mudarIda(d(27))
        assertEquals(d(27), f.volta)
        assertEquals(1, f.dias)
    }

    @Test fun formatarCamposNormalizaOTexto() {
        val f = formulario().editarDiaria("450").formatarCampos()
        assertEquals("450,00", f.diariaTexto)
        assertEquals("2.700,00", f.totalTexto)
    }

    @Test fun edicaoComecaPeloTotal() {
        val f = FormularioViagem.novo(ida = d(20), volta = d(25), hoje = hoje, total = dec("2700"), destino = "Cuiabá, MT")
        assertEquals("2.700,00", f.totalTexto)
        assertEquals("450,00", f.diariaTexto)
        assertNull(f.ultimoEditado)
    }

    // endregion

    // region Validação

    @Test fun validacao() {
        var f = formulario()
        assertEquals("Informe o destino", f.erro)
        f = f.copy(destino = "   ")
        assertEquals("Informe o destino", f.erro)
        f = f.copy(destino = "Cuiabá, MT")
        assertEquals("Informe o total ou a diária", f.erro)
        f = f.editarTotal("0")
        assertEquals("Informe o total ou a diária", f.erro)
        f = f.editarDiaria("450")
        assertNull(f.erro)

        val invertido = FormularioViagem.novo(ida = d(25), volta = d(20), hoje = hoje)
            .copy(destino = "Recife")
            .editarTotal("100")
        assertEquals("A volta precisa ser no dia da ida ou depois", invertido.erro)
    }

    // endregion

    // region Teto de valor do servidor

    @Test fun totalAcimaDoTetoDoServidorBloqueia() {
        val f = formulario().copy(destino = "Cuiabá, MT").editarTotal("100.000.000,00")
        assertEquals("O valor máximo é R$ 99.999.999,99", f.erro)
    }

    /** O total recalculado (diária × dias) é o que passa do teto: R$ 5 milhões/dia em 30 dias. */
    @Test fun diariaQueVezesOsDiasPassaDoTetoBloqueia() {
        val f = FormularioViagem.novo(ida = d(1), volta = d(30), hoje = hoje)
            .copy(destino = "Cuiabá, MT")
            .editarDiaria("5.000.000")
        assertValor("150000000", f.total)
        assertEquals("O valor máximo é R$ 99.999.999,99", f.erro)
    }

    /** Diária alta que, vezes os dias, ainda cabe no teto continua livre. */
    @Test fun diariaNoTetoComUmDiaPassa() {
        val f = FormularioViagem.novo(ida = d(20), volta = d(20), hoje = hoje)
            .copy(destino = "Cuiabá, MT")
            .editarDiaria("99.999.999,99")
        assertNull(f.erro)
    }

    @Test fun diariaNoTetoEmOnzeDiasAvisaOTetoDoTotal() {
        val f = FormularioViagem.novo(ida = d(20), volta = d(30), hoje = hoje)
            .editarDiaria("99999999,99")
        assertEquals("1.099.999.999,89", f.totalTexto)
        assertEquals(LimiteValor.MENSAGEM, f.erro)
    }

    // endregion

    // region Janela de datas (servidor: hoje ± 5 anos)

    @Test fun idaNoLimiteDaJanelaSalvaEUmDiaAlemNao() {
        val noLimite = hoje.minusYears(FormularioViagem.ANOS_PERMITIDOS.toLong())
        val alem = noLimite.minusDays(1)

        val dentro = FormularioViagem.novo(ida = noLimite, volta = d(25), hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("600")
        assertNull(dentro.erro)

        val fora = FormularioViagem.novo(ida = alem, volta = d(25), hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("600")
        assertEquals("Escolha datas até 4 anos antes ou depois de hoje", fora.erro)
    }

    @Test fun voltaNoLimiteDaJanelaSalvaEUmDiaAlemNao() {
        val noLimite = hoje.plusYears(FormularioViagem.ANOS_PERMITIDOS.toLong())
        val alem = noLimite.plusDays(1)

        val dentro = FormularioViagem.novo(ida = hoje, volta = noLimite, hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("60.000") // 4 anos de diária acima de R$ 0,01
        assertNull(dentro.erro)

        val fora = FormularioViagem.novo(ida = hoje, volta = alem, hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("60.000")
        assertEquals("Escolha datas até 4 anos antes ou depois de hoje", fora.erro)
    }

    // endregion

    // region Edição de viagem antiga (a janela só vale para a data que mudou)

    @Test fun edicaoDeViagemAntigaSemMudarDatasSalva() {
        val idaOriginal = hoje.minusMonths(54) // 4 anos e 6 meses
        val voltaOriginal = idaOriginal.plusDays(7)

        var f = FormularioViagem.novo(
            ida = idaOriginal, volta = voltaOriginal, hoje = hoje, total = dec("2700"),
            destino = "Cuiabá, MT", datasOriginais = idaOriginal to voltaOriginal,
        )
        assertNull(f.erro)
        f = f.copy(destino = "Recife, PE").editarTotal("3.000")
        assertNull(f.erro)

        // Sem as datas originais, a mesma viagem não salva.
        val semOriginal = FormularioViagem.novo(
            ida = idaOriginal, volta = voltaOriginal, hoje = hoje, total = dec("2700"), destino = "Cuiabá, MT",
        )
        assertEquals("Escolha datas até 4 anos antes ou depois de hoje", semOriginal.erro)
    }

    @Test fun edicaoDeViagemAntigaMudarVoltaParaForaDaJanelaBloqueia() {
        val idaOriginal = hoje.minusMonths(54)
        val voltaOriginal = idaOriginal.plusDays(7)

        var f = FormularioViagem.novo(
            ida = idaOriginal, volta = voltaOriginal, hoje = hoje, total = dec("60"),
            destino = "Cuiabá, MT", datasOriginais = idaOriginal to voltaOriginal,
        )
        f = f.mudarVolta(f.intervaloDatas.endInclusive.plusDays(1))
        assertEquals("Escolha datas até 4 anos antes ou depois de hoje", f.erro)
    }

    @Test fun edicaoDeViagemAntigaMudarIdaParaForaDaJanelaBloqueia() {
        val idaOriginal = hoje.minusMonths(54)
        val voltaOriginal = idaOriginal.plusDays(7)

        var f = FormularioViagem.novo(
            ida = idaOriginal, volta = voltaOriginal, hoje = hoje, total = dec("2700"),
            destino = "Cuiabá, MT", datasOriginais = idaOriginal to voltaOriginal,
        )
        f = f.mudarIda(hoje.minusYears(5))
        assertEquals("Escolha datas até 4 anos antes ou depois de hoje", f.erro)
    }

    /** O calendário da ida precisa conter a data gravada, mesmo fora da janela. */
    @Test fun intervaloIdaContemAIdaOriginalForaDaJanela() {
        val idaOriginal = hoje.minusMonths(54)
        val voltaOriginal = idaOriginal.plusDays(7)

        val f = FormularioViagem.novo(
            ida = idaOriginal, volta = voltaOriginal, hoje = hoje, total = dec("2700"),
            destino = "Cuiabá, MT", datasOriginais = idaOriginal to voltaOriginal,
        )
        assertFalse(idaOriginal in f.intervaloDatas)
        assertTrue(idaOriginal in f.intervaloIda)
        assertTrue(idaOriginal in f.intervaloVolta)
        assertEquals(idaOriginal, f.intervaloVolta.start) // a volta continua começando na ida

        val novo = formulario()
        assertEquals(novo.intervaloDatas.start, novo.intervaloIda.start)
        assertEquals(novo.intervaloDatas.endInclusive, novo.intervaloIda.endInclusive)
    }

    // endregion

    // region Diária mínima (servidor: gt=0)

    @Test fun diariaDeUmCentavoSalvaEAbaixoDelNao() {
        val em200 = FormularioViagem.novo(ida = hoje, volta = hoje.plusDays(199), hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("1,00")
        assertEquals(200, em200.dias)
        assertNull(em200.erro)

        val em201 = FormularioViagem.novo(ida = hoje, volta = hoje.plusDays(200), hoje = hoje)
            .copy(destino = "Cuiabá, MT").editarTotal("1,00")
        assertEquals(201, em201.dias)
        assertEquals("A diária ficaria abaixo de R$ 0,01. Aumente o total ou encurte a viagem", em201.erro)
    }

    // endregion

    // region Leitura em pt-BR

    @Test fun leValoresEmPtBR() {
        assertValor("2700", lerValorDigitado("2.700,00"))
        assertValor("450", lerValorDigitado("450"))
        assertValor("147.70", lerValorDigitado("147,70"))
        assertValor("1183", lerValorDigitado("R$ 1.183,00"))
        assertValor("1234567", lerValorDigitado("1.234.567"))
        assertValor("2700", lerValorDigitado("2.700"))
        assertValor("450", lerValorDigitado("450,"))
        // Teclado decimal de aparelho em inglês usa ponto.
        assertValor("450.50", lerValorDigitado("450.50"))
        assertValor("10.56", lerValorDigitado("10,555"))
        assertValor("9999999999.99", lerValorDigitado("9.999.999.999,99"))
        assertNull(lerValorDigitado(""))
        assertNull(lerValorDigitado("abc"))
        assertNull(lerValorDigitado("1,2,3"))
        assertValor("999999999999999", lerValorDigitado("9".repeat(15)))
        assertNull(lerValorDigitado("9".repeat(25)))
    }

    @Test fun leValorColadoNoFormatoAmericano() {
        assertValor("1234.56", lerValorDigitado("1,234.56"))
        assertValor("1234.56", lerValorDigitado("R$ 1,234.56"))
        assertValor("1234567.89", lerValorDigitado("1,234,567.89"))
        assertValor("12345.60", lerValorDigitado("12,345.6"))
        assertValor("1234.56", lerValorDigitado("1.234,56"))
    }

    @Test fun campoDeValorCortaTextoColadoEm24Caracteres() {
        assertEquals(24, formulario().editarTotal("1".repeat(100)).totalTexto.length)
        assertEquals(24, formulario().editarDiaria("1".repeat(100)).diariaTexto.length)
    }

    // endregion

    // region Textos da tela (§7.3)

    @Test fun textoDosDiasEDoEncurtar() {
        assertEquals("A volta precisa ser no dia da ida ou depois", br.com.softspend.app.scenes.textoDiasDaViagem(0))
        assertEquals("1 dia", br.com.softspend.app.scenes.textoDiasDaViagem(1))
        assertEquals("6 dias, contando ida e volta", br.com.softspend.app.scenes.textoDiasDaViagem(6))
        assertEquals("1 gasto de dia fora das novas datas será excluído.", br.com.softspend.app.scenes.textoEncurtar(1))
        assertEquals("3 gastos de dias fora das novas datas serão excluídos.", br.com.softspend.app.scenes.textoEncurtar(3))
    }

    // endregion
}
