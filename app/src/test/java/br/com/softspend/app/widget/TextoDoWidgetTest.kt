package br.com.softspend.app.widget

import androidx.compose.ui.unit.dp
import br.com.softspend.app.models.SituacaoHoje
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Os textos do widget "hoje" (§3.4 de docs/paridade-android.md), com a função de moeda do app. */
class TextoDoWidgetTest {

    @Test fun duranteComLivre() {
        val t = textosDoWidget(SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3), "Cuiabá, MT")

        assertEquals("Cuiabá", t.cidade)
        assertEquals("R$ 84,00", t.principal)
        assertEquals("Posso gastar hoje · dia 2 de 3", t.rodape)
        assertEquals("Gasto hoje R$ 96,00", t.gastoHoje)
        assertFalse(t.passouDaDiaria)
        assertEquals("Posso gastar R$ 84,00 hoje, em Cuiabá. Dia 2 de 3. Gasto hoje R$ 96,00.", t.descricao)
        assertFalse(t.ehAvisoDePrivacidade)
    }

    @Test fun duranteComLivreZeroNaoPassou() {
        val t = textosDoWidget(SituacaoHoje.Durante(BigDecimal("0.00"), BigDecimal("180"), 1, 3), "Cuiabá")

        assertEquals("R$ 0,00", t.principal)
        assertEquals("Posso gastar hoje · dia 1 de 3", t.rodape)
        assertFalse(t.passouDaDiaria)
    }

    @Test fun duranteComValorNegativo() {
        val t = textosDoWidget(SituacaoHoje.Durante(BigDecimal("-20"), BigDecimal("200"), 2, 3), "Cuiabá")

        assertEquals("Cuiabá", t.cidade)
        assertEquals("R$ 20,00", t.principal)
        assertEquals("Passou da diária hoje · dia 2 de 3", t.rodape)
        assertEquals("Gasto hoje R$ 200,00", t.gastoHoje)
        assertTrue(t.passouDaDiaria)
        assertEquals("Passei R$ 20,00 da diária hoje, em Cuiabá. Dia 2 de 3. Gasto hoje R$ 200,00.", t.descricao)
    }

    @Test fun antesUmDiaEAmanha() {
        val t = textosDoWidget(SituacaoHoje.Antes(1), "Cuiabá")

        assertEquals("Cuiabá", t.cidade)
        assertEquals("Amanhã", t.principal)
        assertEquals("Sua viagem começa em breve", t.rodape)
        assertNull(t.gastoHoje)
        assertEquals("Cuiabá. Sua viagem começa amanhã.", t.descricao)
    }

    @Test fun antesVariosDiasNoPlural() {
        val t = textosDoWidget(SituacaoHoje.Antes(3), "Cuiabá")

        assertEquals("Em 3 dias", t.principal)
        assertEquals("Cuiabá. Sua viagem começa em 3 dias.", t.descricao)
    }

    @Test fun singularEPlural() {
        assertEquals("1 dia", diasPorExtenso(1))
        assertEquals("2 dias", diasPorExtenso(2))
    }

    @Test fun encerrada() {
        val t = textosDoWidget(SituacaoHoje.Encerrada, "Cuiabá")

        assertEquals("Cuiabá", t.cidade)
        assertEquals("Viagem encerrada", t.principal)
        assertEquals("Toque para ver o resumo", t.rodape)
        assertNull(t.gastoHoje)
        assertFalse(t.passouDaDiaria)
    }

    @Test fun semViagemMesmoComCidade() {
        for (cidade in listOf(null, "Cuiabá")) {
            val t = textosDoWidget(SituacaoHoje.SemViagem, cidade)

            assertEquals("SoftSpend", t.cidade)
            assertEquals("Sem viagem", t.principal)
            assertEquals("Toque para criar uma viagem", t.rodape)
            assertNull(t.gastoHoje)
            assertEquals("SoftSpend. Sem viagem. Toque para criar uma viagem.", t.descricao)
        }
    }

    @Test fun duranteSemSaldoPrevistoNaoTemLinha() {
        val t = textosDoWidget(SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3), "Cuiabá")

        assertNull(t.previsao)
        assertFalse(t.descricao.contains("Fim da viagem"))
    }

    @Test fun previsaoSobrandoViraLinhaCurtaEEntraNaDescricao() {
        val t = textosDoWidget(
            SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3, BigDecimal("210")),
            "Cuiabá",
        )

        assertEquals("Fim da viagem: sobra R$ 210", t.previsao)
        assertEquals(
            "Posso gastar R$ 84,00 hoje, em Cuiabá. Dia 2 de 3. Gasto hoje R$ 96,00. Fim da viagem: sobra R$ 210.",
            t.descricao,
        )
    }

    @Test fun previsaoPassandoViraLinhaCurtaEEntraNaDescricao() {
        val t = textosDoWidget(
            SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3, BigDecimal("-90")),
            "Cuiabá",
        )

        assertEquals("Fim da viagem: passa R$ 90", t.previsao)
        assertEquals(
            "Posso gastar R$ 84,00 hoje, em Cuiabá. Dia 2 de 3. Gasto hoje R$ 96,00. Fim da viagem: passa R$ 90.",
            t.descricao,
        )
    }

    @Test fun previsaoCertinhaViraLinhaCurta() {
        val t = textosDoWidget(
            SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3, BigDecimal.ZERO),
            "Cuiabá",
        )

        assertEquals("Fim da viagem: total certinho", t.previsao)
        assertTrue(t.descricao.endsWith("Fim da viagem: total certinho."))
    }

    @Test fun usaOFormatadorRecebido() {
        val t = textosDoWidget(SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3), "Cuiabá") { "<$it>" }

        assertEquals("<84>", t.principal)
        assertEquals("Gasto hoje <96>", t.gastoHoje)
    }

    @Test fun comBloqueioDesligadoOsValoresContinuam() {
        val situacao = SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3)

        assertEquals(
            textosDoWidget(situacao, "Cuiabá, MT"),
            textosDoWidgetComBloqueio(situacao, "Cuiabá, MT", bloqueioAtivo = false),
        )
    }

    @Test fun comBloqueioLigadoOAvisoTomaOLugarDosValores() {
        val t = textosDoWidgetComBloqueio(
            SituacaoHoje.Durante(BigDecimal("84"), BigDecimal("96"), 2, 3, BigDecimal("210")),
            "Cuiabá, MT",
            bloqueioAtivo = true,
        )

        assertEquals("SoftSpend", t.cidade)
        assertEquals("Abra o app para ver", t.principal)
        assertEquals("", t.rodape)
        assertNull(t.gastoHoje)
        assertNull(t.previsao)
        assertFalse(t.passouDaDiaria)
        assertEquals("SoftSpend. Abra o app para ver.", t.descricao)
        assertTrue(t.ehAvisoDePrivacidade)
    }

    @Test fun previsaoSoApareceComAlturaELarguraSuficientes() {
        assertFalse(deveMostrarPrevisao(119.dp, 160.dp))
        assertFalse(deveMostrarPrevisao(120.dp, 159.dp))
        assertTrue(deveMostrarPrevisao(120.dp, 160.dp))
        assertTrue(deveMostrarPrevisao(121.dp, 161.dp))
    }

    @Test fun previsaoQueCabeNaLarguraTotalMasNaoNaLinhaNaoEDesenha() {
        val previsao = "Fim da viagem: sobra R$ 210"
        val larguraTotal = 190.dp

        assertTrue(previsaoCabe(previsao, larguraTotal, 1.0f))
        assertFalse(previsaoCabe(previsao, larguraTotal - 24.dp, 1.0f))
        assertFalse(deveDesenharPrevisao(previsao, 120.dp, larguraTotal, 1.0f))
        assertTrue(deveDesenharPrevisao(previsao, 120.dp, larguraTotal + 24.dp, 1.0f))
    }

    @Test fun avisoDePrivacidadeQuebraAntesDasDuasUltimasPalavras() {
        assertEquals("Abra o app\npara ver", quebrarAvisoDePrivacidade("Abra o app para ver"))
    }

    @Test fun avisoDePrivacidadeCurtoNaoQuebra() {
        assertEquals("Abra o app", quebrarAvisoDePrivacidade("Abra o app"))
    }
}
