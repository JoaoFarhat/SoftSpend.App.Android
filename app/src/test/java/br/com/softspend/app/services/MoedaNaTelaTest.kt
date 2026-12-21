package br.com.softspend.app.services

import br.com.softspend.app.componentes.rotuloAcessivelLinhaGasto
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.network.CotacaoResponse
import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.network.jsonDaAPI
import br.com.softspend.app.scenes.rotuloCampoCotacao
import br.com.softspend.app.scenes.rotuloCampoValor
import br.com.softspend.app.scenes.rotuloSeletorMoeda
import br.com.softspend.app.scenes.textoApoioCotacao
import br.com.softspend.app.scenes.textoConvertido
import br.com.softspend.app.viewmodels.EstadoLancarGasto
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Textos da moeda nas telas (o `MoedaNaTela.swift` do iOS) e a resposta de `GET /cotacao/{moeda}`. */
class MoedaNaTelaTest {

    private fun dec(s: String) = BigDecimal(s)

    @Test fun lerCotacaoAceitaVirgulaPontoEAteSeisCasas() {
        assertEquals(0, dec("6.21").compareTo(MoedaNaTela.lerCotacao("6,21")))
        assertEquals(0, dec("6.21").compareTo(MoedaNaTela.lerCotacao(" 6.21 ")))
        assertEquals(0, dec("6.123457").compareTo(MoedaNaTela.lerCotacao("6,1234567")))
        assertEquals(0, dec("1234.5").compareTo(MoedaNaTela.lerCotacao("1.234,5")))
        assertEquals(0, dec("0.5").compareTo(MoedaNaTela.lerCotacao(",5")))
    }

    @Test fun lerCotacaoRecusaVazioZeroNegativoETexto() {
        for (texto in listOf("", " ", "0", "0,000000", "0,0000001", "-6,21", "abc", "6,2,1", ".")) {
            assertNull(texto, MoedaNaTela.lerCotacao(texto))
        }
    }

    @Test fun cotacaoComMaisDe14CaracteresNaoViraConta() {
        assertNull(MoedaNaTela.lerCotacao("9".repeat(15)))
        assertEquals(MoedaNaTela.MAX_CARACTERES_COTACAO, RascunhoGasto().editarCotacao("1".repeat(100)).cotacaoTexto.length)
    }

    @Test fun textoCotacaoVoltaIgualPeloLerCotacao() {
        assertEquals("6,21", MoedaNaTela.textoCotacao(dec("6.210000")))
        assertEquals("6,123456", MoedaNaTela.textoCotacao(dec("6.123456")))
        assertEquals("1234,5", MoedaNaTela.textoCotacao(dec("1234.5")))
        assertEquals("6", MoedaNaTela.textoCotacao(dec("6")))
        assertEquals(0, dec("1234.5").compareTo(MoedaNaTela.lerCotacao(MoedaNaTela.textoCotacao(dec("1234.5")))))
    }

    @Test fun textoAvisoPtaxUsaDiaMesDaDataSemFuso() {
        assertEquals("PTAX de 14/12, sem IOF; ajuste se quiser.", MoedaNaTela.textoAvisoPtax(LocalDate.of(2026, 12, 14)))
        assertEquals("PTAX de 11/12, sem IOF; ajuste se quiser.", MoedaNaTela.textoAvisoPtax(LocalDate.of(2026, 12, 11)))
        assertEquals("PTAX, sem IOF; ajuste se quiser.", MoedaNaTela.textoAvisoPtax(null))
    }

    @Test fun textoConversaoSoComOsTresDadosEForaDoReal() {
        assertEquals("€ 12,50 a 6,21", MoedaNaTela.textoConversao("EUR", dec("12.5"), dec("6.21")))
        assertNull(MoedaNaTela.textoConversao("BRL", dec("12.5"), dec("1")))
        assertNull(MoedaNaTela.textoConversao(null, dec("12.5"), dec("6.21")))
        assertNull(MoedaNaTela.textoConversao("EUR", null, dec("6.21")))
        assertNull(MoedaNaTela.textoConversao("EUR", dec("12.5"), null))
        assertNull(MoedaNaTela.textoConversao("EUR", dec("12.5"), BigDecimal.ZERO))
    }

    @Test fun rotuloECodigoValido() {
        assertEquals("Euro (€)", MoedaNaTela.rotulo(GastoEmMoeda.moeda("EUR")!!))
        assertEquals("USD", MoedaNaTela.codigoValido(" usd "))
        assertEquals("BRL", MoedaNaTela.codigoValido("XYZ"))
        assertEquals("BRL", MoedaNaTela.codigoValido(null))
    }

    @Test fun respostaDoServidorViraSugestao() {
        val texto = """{"moeda":"EUR","cotacao":"6.210000","data":"2026-07-04","fonte":"PTAX"}"""
        val sugestao = jsonDaAPI.decodeFromString(CotacaoResponse.serializer(), texto).sugestao("EUR")!!
        assertEquals("EUR", sugestao.moeda)
        assertEquals(0, dec("6.21").compareTo(sugestao.cotacao))
        assertEquals(LocalDate.of(2026, 7, 4), sugestao.data)

        val comNumero = """{"cotacao":5.43,"data_cotacao":"2026-07-03"}"""
        val outra = jsonDaAPI.decodeFromString(CotacaoResponse.serializer(), comNumero).sugestao("USD")!!
        assertEquals("USD", outra.moeda)
        assertEquals(LocalDate.of(2026, 7, 3), outra.data)

        val semCotacao = """{"moeda":"EUR","cotacao":"0"}"""
        assertNull(jsonDaAPI.decodeFromString(CotacaoResponse.serializer(), semCotacao).sugestao("EUR"))
    }

    @Test fun codigoNoCaminhoSoComTresLetrasMaiusculas() {
        assertTrue(CotacaoResponse.CODIGO_VALIDO.matches("EUR"))
        for (codigo in listOf("eur", "EU", "EURO", "../", "E1R")) {
            assertTrue(codigo, !CotacaoResponse.CODIGO_VALIDO.matches(codigo))
        }
    }

    @Test fun linhaDoGastoEmOutraMoedaFalaAConversao() {
        val gasto = gastoDeTeste(titulo = "Jantar", valor = dec("77.63"), diaId = UUID.randomUUID())
            .copy(moedaOriginal = "EUR", valorOriginal = dec("12.50"), cotacao = dec("6.21"))
        assertEquals("€ 12,50 a 6,21", gasto.textoConversao)
        val rotulo = rotuloAcessivelLinhaGasto(gasto, ZoneId.of("UTC"))
        assertTrue(rotulo, rotulo.endsWith("R$ 77,63, € 12,50 a 6,21"))

        val emReais = gastoDeTeste(valor = dec("30"), diaId = UUID.randomUUID())
        assertNull(emReais.textoConversao)
    }

    @Test fun textosDaLinhaDaCotacaoIguaisAosDoIphone() {
        fun estado(r: RascunhoGasto, buscando: Boolean = false) =
            EstadoLancarGasto(hoje = java.time.LocalDate.of(2026, 7, 5), rascunho = r, buscandoCotacao = buscando)
        val euro = RascunhoGasto(moeda = "EUR", valorTexto = "12,50")

        assertEquals("Buscando a cotação do dia.", textoApoioCotacao(estado(euro, buscando = true)))
        assertEquals("Digite a cotação (reais por 1 €) para salvar.", textoApoioCotacao(estado(euro)))
        val ultima = euro.receberSugestao("EUR", null, dec("6.05"))
        assertEquals("Última cotação que você usou nesta moeda; ajuste se quiser.", textoApoioCotacao(estado(ultima)))
        val sugerida = euro.receberSugestao(
            "EUR",
            CotacaoSugerida("EUR", dec("6.21"), LocalDate.of(2026, 12, 14)),
            null,
        )
        assertEquals("PTAX de 14/12, sem IOF; ajuste se quiser.", textoApoioCotacao(estado(sugerida)))
        val semDia = euro.receberSugestao("EUR", CotacaoSugerida("EUR", dec("6.21")), null)
        assertEquals("PTAX, sem IOF; ajuste se quiser.", textoApoioCotacao(estado(semDia)))
        assertEquals("", textoApoioCotacao(estado(sugerida.editarCotacao("6,30"))))

        assertEquals("· = R$ 77,63", textoConvertido(estado(sugerida)))
        assertNull(textoConvertido(estado(euro)))
        assertEquals("Cotação, reais por 1 euro", rotuloCampoCotacao(estado(euro)))
        assertEquals("Moeda, Euro", rotuloSeletorMoeda(estado(euro)))
        assertEquals("Valor em euro", rotuloCampoValor(estado(euro)))
        assertEquals("Valor em reais", rotuloCampoValor(estado(RascunhoGasto())))
        assertEquals("Moeda, Real", rotuloSeletorMoeda(estado(RascunhoGasto())))
    }

    @Test fun sugestaoNaoTrocaCotacaoFixadaNemMoedaDiferente() {
        val r = RascunhoGasto(moeda = "EUR")
        val sugestao = CotacaoSugerida("EUR", dec("6.21"), LocalDate.of(2026, 12, 14))
        val digitada = r.editarCotacao("6,30")
        assertSame(digitada, digitada.receberSugestao("EUR", sugestao, null))
        assertSame(r, r.receberSugestao("USD", sugestao.copy(moeda = "USD", cotacao = dec("5.40")), null))
        val recebido = r.receberSugestao("EUR", sugestao, dec("6.05"))
        assertEquals("6,21", recebido.cotacaoTexto)
        assertEquals(RascunhoGasto.OrigemCotacao.BancoCentral(LocalDate.of(2026, 12, 14)), recebido.origemCotacao)
        assertEquals("6,05", r.receberSugestao("EUR", null, dec("6.05")).cotacaoTexto)
        assertSame(r, r.receberSugestao("EUR", null, null))
    }
}
