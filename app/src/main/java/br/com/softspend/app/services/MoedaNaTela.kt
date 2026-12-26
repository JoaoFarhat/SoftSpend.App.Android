package br.com.softspend.app.services

import android.content.Context
import android.content.SharedPreferences
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Textos da moeda e da cotação nas telas (lançar, editar, linha e detalhe do
 * gasto) — o `Services/MoedaNaTela.swift` do iOS. A conta fica no
 * [GastoEmMoeda]. Puro (sem Android), salvo a [GuardaDeCotacoes] no fim.
 */
object MoedaNaTela {
    const val REAL = "BRL"

    /** A cotação PTAX sem o dia legível. */
    const val AVISO_PTAX_SEM_DIA = "PTAX, sem IOF; ajuste se quiser."

    /** Casas da cotação, as mesmas que o servidor guarda. */
    const val CASAS_COTACAO = 6

    /** Teto do campo digitado: evita que um texto colado enorme vire uma conta pesada. */
    const val MAX_CARACTERES_COTACAO = 14

    private val ptBr: Locale = Locale.forLanguageTag("pt-BR")
    private val formatoDiaMes: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", ptBr)
    private val soNumero = Regex("^[0-9]*\\.?[0-9]*$")

    /**
     * "PTAX de 14/12, sem IOF; ajuste se quiser."; sem o dia legível,
     * "PTAX, sem IOF; ajuste se quiser.". Pura: recebe o dia já lido da resposta.
     */
    fun textoAvisoPtax(data: LocalDate?): String =
        data?.let { "PTAX de ${formatoDiaMes.format(it)}, sem IOF; ajuste se quiser." } ?: AVISO_PTAX_SEM_DIA

    /** Código da moeda que a tela aceita: o da lista do [GastoEmMoeda], normalizado; fora dela, Real. */
    fun codigoValido(codigo: String?): String = GastoEmMoeda.moeda(codigo)?.codigo ?: REAL

    /** "Euro (€)" no seletor. */
    fun rotulo(moeda: GastoEmMoeda.Moeda): String = "${moeda.nome} (${moeda.simbolo})"

    /**
     * Cotação digitada: "6,21", "6.21" ou "6,123456" → [BigDecimal] com até 6
     * casas (meio para cima). Vazia, ilegível, zero ou negativa = `null`.
     */
    fun lerCotacao(texto: String): BigDecimal? {
        var s = texto.filter { !it.isWhitespace() }
        if (s.isEmpty() || s.length > MAX_CARACTERES_COTACAO) return null
        if (s.contains(',')) {
            // pt-BR: o ponto só pode ser de milhar.
            s = s.replace(".", "").replace(",", ".")
        }
        if (!soNumero.matches(s) || s.none { it.isDigit() }) return null
        val valor = try {
            BigDecimal(if (s.startsWith(".")) "0$s" else s.removeSuffix("."))
        } catch (e: NumberFormatException) {
            return null
        }
        val arredondado = valor.setScale(CASAS_COTACAO, RoundingMode.HALF_UP)
        return if (arredondado > BigDecimal.ZERO) arredondado.stripTrailingZeros() else null
    }

    /** 6.21 → "6,21"; 6.123456 → "6,123456" (sem zeros à direita, sem milhar, para voltar igual pelo [lerCotacao]). */
    fun textoCotacao(cotacao: BigDecimal): String {
        val formato = DecimalFormat("0", DecimalFormatSymbols.getInstance(ptBr))
        formato.minimumFractionDigits = 0
        formato.maximumFractionDigits = CASAS_COTACAO
        formato.isGroupingUsed = false
        formato.roundingMode = RoundingMode.HALF_EVEN
        return formato.format(cotacao)
    }

    /**
     * "€ 12,50 a 6,21" do gasto em outra moeda; `null` no gasto em reais (ou
     * com algum dos três dados faltando: a regra é os três ou nenhum).
     */
    fun textoConversao(moeda: String?, valorOriginal: BigDecimal?, cotacao: BigDecimal?): String? {
        if (moeda == null || codigoValido(moeda) == REAL || valorOriginal == null || cotacao == null) return null
        if (cotacao <= BigDecimal.ZERO) return null
        return GastoEmMoeda.texto(valorOriginal, cotacao, moeda)
    }
}

/**
 * A "última cotação usada" de cada moeda sobre `SharedPreferences` (o
 * `UserDefaults` do iOS). Só a taxa de câmbio, nada do gasto. Sai com as
 * outras preferências ao sair da conta ou apagá-la.
 */
class GuardaDeCotacoes(private val preferencias: SharedPreferences) : GuardaValoresDeTexto {
    constructor(contexto: Context) : this(contexto.getSharedPreferences(ARQUIVO, Context.MODE_PRIVATE))

    override fun ler(chave: String): String? = preferencias.getString(chave, null)

    override fun gravar(chave: String, valor: String) {
        preferencias.edit().putString(chave, valor).apply()
    }

    override fun apagarTudo() {
        preferencias.edit().clear().apply()
    }

    companion object {
        const val ARQUIVO = "moeda"
    }
}

/** Guarda em memória: os testes e quem não precisa lembrar a cotação. */
class GuardaDeCotacoesEmMemoria : GuardaValoresDeTexto {
    private val valores = mutableMapOf<String, String>()
    override fun ler(chave: String): String? = valores[chave]
    override fun gravar(chave: String, valor: String) {
        valores[chave] = valor
    }
    override fun apagarTudo() {
        valores.clear()
    }
}
