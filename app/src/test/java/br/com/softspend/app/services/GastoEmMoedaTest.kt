package br.com.softspend.app.services

import java.io.File
import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `GastoEmMoedaTests` do iOS: a conversão em decimal, o texto da conversão e
 * a última cotação lembrada por moeda. O `UserDefaults(suiteName:)` vira um
 * mapa em memória — o serviço não depende de Android.
 */
class GastoEmMoedaTest {

    private fun d(texto: String) = BigDecimal(texto)

    private class GuardaEmMemoria : GuardaValoresDeTexto {
        val valores = mutableMapOf<String, String>()
        override fun ler(chave: String): String? = valores[chave]
        override fun gravar(chave: String, valor: String) {
            valores[chave] = valor
        }
        override fun apagarTudo() {
            valores.clear()
        }
    }

    /** O arquivo do serviço não importa nada de Android nem de androidx: quem
     *  guarda a cotação entra pela interface de texto. */
    @Test fun servicoNaoDependeDeAndroid() {
        val arquivo = File("src/main/java/br/com/softspend/app/services/GastoEmMoeda.kt")
        assertTrue("arquivo não encontrado: " + arquivo.absolutePath, arquivo.isFile)
        val importsAndroid = arquivo.readLines().filter { it.startsWith("import android") }
        assertEquals(emptyList<String>(), importsAndroid)
    }

    @Test fun listaTemORealEAs14MoedasDoApplePay() {
        assertEquals(
            listOf(
                Triple("BRL", "Real", "R$"),
                Triple("USD", "Dólar americano", "US$"),
                Triple("EUR", "Euro", "€"),
                Triple("GBP", "Libra esterlina", "£"),
                Triple("JPY", "Iene japonês", "¥"),
                Triple("ARS", "Peso argentino", "$"),
                Triple("UYU", "Peso uruguaio", "${'$'}U"),
                Triple("PYG", "Guarani paraguaio", "₲"),
                Triple("CLP", "Peso chileno", "$"),
                Triple("COP", "Peso colombiano", "$"),
                Triple("MXN", "Peso mexicano", "MX$"),
                Triple("CAD", "Dólar canadense", "CA$"),
                Triple("AUD", "Dólar australiano", "AU$"),
                Triple("CHF", "Franco suíço", "CHF"),
                Triple("CNY", "Yuan chinês", "¥"),
            ),
            GastoEmMoeda.moedas.map { Triple(it.codigo, it.nome, it.simbolo) },
        )
        assertEquals(15, GastoEmMoeda.moedas.map { it.codigo }.toSet().size)

        assertEquals("Real", GastoEmMoeda.moeda("BRL")?.nome)
        assertEquals("€", GastoEmMoeda.moeda(" eur ")?.simbolo)
        assertNull(GastoEmMoeda.moeda("BTC"))
    }

    @Test fun converteDozeECinquentaEurosASeiaVinteEUm() {
        assertEquals(d("77.63"), GastoEmMoeda.converter(valorOriginal = d("12.50"), cotacao = d("6.21")))
    }

    @Test fun meioCentavoArredondaParaCima() {
        // 10 × 0,0005 = 0,005 exatamente: o centavo quebrado sobe.
        assertEquals(d("0.01"), GastoEmMoeda.converter(valorOriginal = d("10"), cotacao = d("0.0005")))
        // Sem chegar ao meio centavo, fica para baixo.
        assertEquals(d("0.00"), GastoEmMoeda.converter(valorOriginal = d("10"), cotacao = d("0.00049")))
    }

    @Test fun cotacaoZeroVaziaOuNegativaDevolveNull() {
        assertNull(GastoEmMoeda.converter(valorOriginal = d("12.50"), cotacao = BigDecimal.ZERO))
        assertNull(GastoEmMoeda.converter(valorOriginal = d("12.50"), cotacao = null))
        assertNull(GastoEmMoeda.converter(valorOriginal = d("12.50"), cotacao = d("-6.21")))
        assertNull(GastoEmMoeda.converter(valorOriginal = null, cotacao = d("6.21")))
    }

    @Test fun textoDaConversao() {
        assertEquals("€ 12,50 a 6,21", GastoEmMoeda.texto(valorOriginal = d("12.50"), cotacao = d("6.21"), moeda = "EUR"))
        assertEquals(
            "€ 1.234,50 a 6,123456",
            GastoEmMoeda.texto(valorOriginal = d("1234.5"), cotacao = d("6.123456"), moeda = " eur "),
        )
        assertEquals("€ 12,50 a 6", GastoEmMoeda.texto(valorOriginal = d("12.50"), cotacao = d("6"), moeda = "EUR"))
        assertNull(GastoEmMoeda.texto(valorOriginal = d("12.50"), cotacao = d("6.21"), moeda = "BTC"))
    }

    /** pt-BR fixo: o idioma do aparelho não muda separadores nem agrupamento. */
    @Test fun textoDaConversaoIgnoraOIdiomaDoAparelho() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("€ 1.234,50 a 6,21", GastoEmMoeda.texto(d("1234.5"), d("6.21"), "EUR"))
            Locale.setDefault(Locale.forLanguageTag("de-DE"))
            assertEquals("€ 1.234,50 a 6,21", GastoEmMoeda.texto(d("1234.5"), d("6.21"), "EUR"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun ultimaCotacaoGravaELePorMoeda() {
        val guarda = GuardaEmMemoria()

        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))

        GastoEmMoeda.gravarUltimaCotacao(d("6.21"), moeda = "EUR", guarda = guarda)
        GastoEmMoeda.gravarUltimaCotacao(d("5.4321"), moeda = "USD", guarda = guarda)

        assertEquals(d("6.21"), GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        assertEquals(d("5.4321"), GastoEmMoeda.ultimaCotacao(moeda = "USD", guarda = guarda))
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "GBP", guarda = guarda))
        // A preferência guarda texto decimal, nunca ponto flutuante binário.
        assertEquals("6.21", guarda.valores["gastoEmMoeda.ultimaCotacao.EUR"])

        // Uma gravação nova substitui só a da mesma moeda; o código aceita
        // minúsculas e espaços, como a busca.
        GastoEmMoeda.gravarUltimaCotacao(d("6.220000"), moeda = " eur ", guarda = guarda)
        assertEquals(d("6.22"), GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        assertEquals(d("5.4321"), GastoEmMoeda.ultimaCotacao(moeda = "USD", guarda = guarda))
    }

    @Test fun apagarTudoLimpaAsUltimasCotacoes() {
        val guarda = GuardaDeCotacoesEmMemoria()
        GastoEmMoeda.gravarUltimaCotacao(d("6.21"), moeda = "EUR", guarda = guarda)
        GastoEmMoeda.gravarUltimaCotacao(d("5.4321"), moeda = "USD", guarda = guarda)

        guarda.apagarTudo()

        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "USD", guarda = guarda))
    }

    @Test fun ultimaCotacaoPequenaVoltaSemPassarPorDouble() {
        val guarda = GuardaEmMemoria()

        GastoEmMoeda.gravarUltimaCotacao(d("0.000001"), moeda = "JPY", guarda = guarda)

        assertEquals(d("0.000001"), GastoEmMoeda.ultimaCotacao(moeda = "JPY", guarda = guarda))
        assertEquals("0.000001", guarda.valores["gastoEmMoeda.ultimaCotacao.JPY"])
    }

    @Test fun ultimaCotacaoCorrompidaLeComoAusente() {
        val guarda = GuardaEmMemoria()
        val chave = "gastoEmMoeda.ultimaCotacao.EUR"

        for (invalido in listOf("12abc", "1,2", ".5", "1.", " 1", "")) {
            guarda.valores[chave] = invalido
            assertNull("\"$invalido\" tinha que ler como ausente", GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        }

        // Valor não positivo gravado por fora também lê como ausente.
        guarda.valores[chave] = "0"
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        guarda.valores[chave] = "-1"
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))

        // A notação científica que uma gravação decimal pode usar continua
        // valendo; só texto com sobra ou não positivo é recusado.
        guarda.valores[chave] = "1E-6"
        assertEquals(d("0.000001"), GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
    }

    @Test fun cotacaoInvalidaNaoSobrescreveAUltimaValida() {
        val guarda = GuardaEmMemoria()

        GastoEmMoeda.gravarUltimaCotacao(d("6.21"), moeda = "EUR", guarda = guarda)
        GastoEmMoeda.gravarUltimaCotacao(BigDecimal.ZERO, moeda = "EUR", guarda = guarda)
        GastoEmMoeda.gravarUltimaCotacao(d("-1"), moeda = "EUR", guarda = guarda)
        GastoEmMoeda.gravarUltimaCotacao(d("7"), moeda = "BTC", guarda = guarda)

        assertEquals(d("6.21"), GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = guarda))
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "BTC", guarda = guarda))
        assertTrue(guarda.valores.keys.none { it.endsWith("BTC") })
    }
}
