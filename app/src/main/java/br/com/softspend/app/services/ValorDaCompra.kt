package br.com.softspend.app.services

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * O valor da compra digitado no atalho "Registrar gasto" (porta de
 * `ValorDaCompra.interpretar` do `Services/RegistroApplePay.swift` do iOS;
 * docs/open-finance-e-atalhos-android.md §4.2): "R$ 12,34", "12,34", "12.34",
 * "1.234,56", "1,234.56", "1.234".
 *
 * Sem a checagem de moeda estrangeira do iOS (D4): o campo só aceita número em
 * reais, e qualquer símbolo que não seja `R$`/`BRL` já é recusado como lixo.
 */
object ValorDaCompra {
    /** Acima disso é provável erro de digitação; recusa como valor inválido. */
    val TETO: BigDecimal = BigDecimal(100_000)

    private val SO_DIGITOS = Regex("^[0-9]+(\\.[0-9]+)?$")

    /**
     * O valor em reais, com 2 casas; `null` quando o texto não tem número, é
     * zero ou passa do [TETO]. Sinal negativo vira positivo.
     */
    fun interpretar(texto: String): BigDecimal? {
        var t = limpar(texto) ?: return null
        // O sinal só vale na frente ("-12,34"); um traço no meio ("12-34") é lixo.
        if (t.lastIndexOf('-') > 0) return null
        t = t.removePrefix("-")

        if (t.contains(',') && t.contains('.')) {
            // Com os dois separadores, o mais à direita é o decimal e o outro é milhar.
            t = if (t.lastIndexOf(',') > t.lastIndexOf('.')) {
                t.replace(".", "").replace(',', '.')
            } else {
                t.replace(",", "")
            }
        } else if (t.contains(',')) {
            // Duas vírgulas ou mais, sem ponto: milhar ("1,234,567"); uma só é decimal.
            t = if (t.count { it == ',' } > 1) t.replace(",", "") else t.replace(',', '.')
        } else if (t.contains('.')) {
            // Ponto seguido de exatamente 3 dígitos (e nada mais) é milhar: "1.234", "12.345.678".
            val partes = t.split('.')
            val ehMilhar = partes.size > 1 &&
                partes.drop(1).all { it.length == 3 } &&
                partes[0].length in 1..3
            if (ehMilhar) t = t.replace(".", "")
        }

        // Só dígitos com no máximo um ponto: "1.234.5" e "12." não passam.
        if (!SO_DIGITOS.matches(t)) return null

        val arredondado = BigDecimal(t).setScale(2, RoundingMode.HALF_UP)
        if (arredondado.signum() == 0) return null
        if (arredondado > TETO) return null
        return arredondado
    }

    /**
     * Tira a moeda (`R$`, `BRL`) e os espaços (inclusive os sem quebra) e
     * confere que só sobraram dígitos, separadores e sinal. `null` com lixo
     * ou vazio.
     */
    private fun limpar(texto: String): String? {
        val t = texto.uppercase(Locale.ROOT)
            .replace(' ', ' ')
            .replace(' ', ' ')
            .replace("BRL", " ")
            .replace("R$", " ")
        if (!t.all { it in '0'..'9' || it == '.' || it == ',' || it == '-' || it.isWhitespace() }) return null
        val semEspacos = t.filterNot { it.isWhitespace() }
        return semEspacos.ifEmpty { null }
    }
}
