package br.com.softspend.app.services

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Locale

/**
 * O mínimo de armazenamento chave-valor que o cálculo da moeda precisa (o
 * `UserDefaults` do iOS). Como este arquivo é puro — sem Android — a
 * implementação sobre `SharedPreferences` entra junto com as telas da moeda;
 * nos testes, um mapa em memória.
 */
interface GuardaValoresDeTexto {
    fun ler(chave: String): String?
    fun gravar(chave: String, valor: String)
    fun apagarTudo()
}

/**
 * Cálculo puro do gasto lançado em outra moeda: conversão para reais, texto
 * da conversão e a última cotação usada em cada moeda
 * (`Services/GastoEmMoeda.swift` do iOS).
 *
 * Tudo é [BigDecimal]: nenhum trecho passa por ponto flutuante binário.
 */
object GastoEmMoeda {
    /** Moeda que o lançamento aceita. [codigo] é ISO 4217; [nome] e [simbolo]
     *  são fixos em pt-BR para não mudarem com o idioma do aparelho. */
    data class Moeda(val codigo: String, val nome: String, val simbolo: String)

    /** O Real mais as 14 moedas recusadas pelo atalho do Apple Pay
     *  (`ValorDaCompra.temMoedaEstrangeira`), na mesma ordem delas. */
    val moedas: List<Moeda> = listOf(
        Moeda(codigo = "BRL", nome = "Real", simbolo = "R$"),
        Moeda(codigo = "USD", nome = "Dólar americano", simbolo = "US$"),
        Moeda(codigo = "EUR", nome = "Euro", simbolo = "€"),
        Moeda(codigo = "GBP", nome = "Libra esterlina", simbolo = "£"),
        Moeda(codigo = "JPY", nome = "Iene japonês", simbolo = "¥"),
        Moeda(codigo = "ARS", nome = "Peso argentino", simbolo = "$"),
        Moeda(codigo = "UYU", nome = "Peso uruguaio", simbolo = "${'$'}U"),
        Moeda(codigo = "PYG", nome = "Guarani paraguaio", simbolo = "₲"),
        Moeda(codigo = "CLP", nome = "Peso chileno", simbolo = "$"),
        Moeda(codigo = "COP", nome = "Peso colombiano", simbolo = "$"),
        Moeda(codigo = "MXN", nome = "Peso mexicano", simbolo = "MX$"),
        Moeda(codigo = "CAD", nome = "Dólar canadense", simbolo = "CA$"),
        Moeda(codigo = "AUD", nome = "Dólar australiano", simbolo = "AU$"),
        Moeda(codigo = "CHF", nome = "Franco suíço", simbolo = "CHF"),
        Moeda(codigo = "CNY", nome = "Yuan chinês", simbolo = "¥"),
    )

    private const val PREFIXO_ULTIMA_COTACAO = "gastoEmMoeda.ultimaCotacao."
    private val ptBr: Locale = Locale.forLanguageTag("pt-BR")
    private val formatoDecimal = Regex("^[+-]?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?$")

    /** A moeda pelo código ISO, sem diferenciar maiúsculas e aparando espaços. */
    fun moeda(codigo: String?): Moeda? {
        val normalizado = codigo?.trim { it.isWhitespace() }?.uppercase(Locale.ROOT) ?: return null
        return moedas.firstOrNull { it.codigo == normalizado }
    }

    /**
     * `valorOriginal × cotacao` em reais, com 2 casas e meio centavo para
     * cima — a mesma conta que o servidor confere. `null` quando um dos lados
     * está vazio ou a cotação não é positiva (zero, por exemplo, dividiria o
     * valor por nada na interpretação e não é uma cotação válida).
     */
    fun converter(valorOriginal: BigDecimal?, cotacao: BigDecimal?): BigDecimal? {
        if (valorOriginal == null || cotacao == null || cotacao <= BigDecimal.ZERO) return null
        return valorOriginal.multiply(cotacao).setScale(2, RoundingMode.HALF_UP)
    }

    /**
     * Resumo da conversão ("€ 12,50 a 6,21"): o valor original sempre com 2
     * casas e a cotação com até 6 casas, sem zeros à direita, como no
     * relatório. `null` para moeda fora da lista.
     */
    fun texto(valorOriginal: BigDecimal, cotacao: BigDecimal, moeda: String): String? {
        val encontrada = this.moeda(moeda) ?: return null
        val original = numeroPtBr(valorOriginal, minimoCasas = 2, maximoCasas = 2)
        val taxa = numeroPtBr(cotacao, minimoCasas = 0, maximoCasas = 6)
        return "${encontrada.simbolo} $original a $taxa"
    }

    /**
     * Última cotação usada na moeda. Valor guardado fora do formato ou não
     * positivo (inclusive edição manual da preferência) lê como ausente.
     */
    fun ultimaCotacao(moeda: String, guarda: GuardaValoresDeTexto): BigDecimal? {
        val chave = chaveUltimaCotacao(moeda) ?: return null
        val texto = guarda.ler(chave) ?: return null
        val cotacao = decimalExato(texto) ?: return null
        return cotacao.takeIf { it > BigDecimal.ZERO }
    }

    /**
     * Guarda a cotação usada na moeda como texto decimal, sem passar por
     * ponto flutuante binário. Cotação não positiva ou moeda fora da lista
     * não sobrescreve a última válida.
     */
    fun gravarUltimaCotacao(cotacao: BigDecimal, moeda: String, guarda: GuardaValoresDeTexto) {
        if (cotacao <= BigDecimal.ZERO) return
        val chave = chaveUltimaCotacao(moeda) ?: return
        guarda.gravar(chave, cotacao.stripTrailingZeros().toPlainString())
    }

    private fun chaveUltimaCotacao(moeda: String): String? =
        this.moeda(moeda)?.let { PREFIXO_ULTIMA_COTACAO + it.codigo }

    /**
     * O construtor de [BigDecimal] já exige o texto inteiro, mas a expressão
     * deixa explícito o formato aceito pelo iOS — inclusive a notação
     * científica que uma gravação decimal pode usar ("1E-6").
     */
    private fun decimalExato(texto: String): BigDecimal? {
        if (!formatoDecimal.matches(texto)) return null
        return try {
            BigDecimal(texto)
        } catch (e: NumberFormatException) {
            null
        }
    }

    /**
     * Número em pt-BR sem depender do idioma do aparelho. No arredondamento
     * da exibição vale o `HALF_EVEN` do `Decimal.FormatStyle` do iOS; zeros à
     * direita não aparecem quando [minimoCasas] é 0.
     */
    private fun numeroPtBr(valor: BigDecimal, minimoCasas: Int, maximoCasas: Int): String {
        val formato = NumberFormat.getNumberInstance(ptBr) as DecimalFormat
        formato.minimumFractionDigits = minimoCasas
        formato.maximumFractionDigits = maximoCasas
        formato.roundingMode = RoundingMode.HALF_EVEN
        return formato.format(valor)
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
    }
}
