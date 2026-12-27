package br.com.softspend.app.models

import br.com.softspend.app.services.LimiteValor
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// `ViewModels/FormularioViagem.swift` do iOS (docs/telas-android.md §4.1 e
// §7.3). Lógica pura, sem Android: datas de calendário em [LocalDate],
// dinheiro em [BigDecimal].

/** Teto do campo digitado, como o da cotação: texto colado enorme não vira conta pesada. */
private const val MAX_CARACTERES_VALOR = 24

private fun textoDeValorLimpo(texto: String): String =
    texto.replace("R$", "").filter { !it.isWhitespace() }

internal fun textoDeValorPassaDoLimite(texto: String): Boolean =
    textoDeValorLimpo(texto).length > MAX_CARACTERES_VALOR

/**
 * Lê um valor em reais digitado em pt-BR ("2.700,00", "R$ 1.183", "450"),
 * independente do idioma do aparelho. Aceita também o ponto decimal do
 * teclado de aparelhos em inglês ("450.50"). Arredonda a 2 casas (`HALF_UP`,
 * o `.plain` do iOS). `null` se não for número.
 */
fun lerValorDigitado(texto: String): BigDecimal? {
    var s = textoDeValorLimpo(texto)
    if (s.isEmpty() || s.length > MAX_CARACTERES_VALOR) return null
    val pontos = s.count { it == '.' }
    if (s.contains(',')) {
        s = if (s.contains('.') && s.lastIndexOf('.') > s.lastIndexOf(',')) {
            s.replace(",", "")
        } else {
            s.replace(".", "").replace(",", ".")
        }
    } else if (pontos == 1 && s.length - s.indexOf('.') - 1 <= 2) {
        // "450.5" ou "450.50": ponto decimal; "2.700" segue como milhar.
    } else {
        s = s.replace(".", "")
    }
    if (s.length > MAX_CARACTERES_VALOR) return null
    if (!s.all { it in '0'..'9' || it == '.' }) return null
    if (s.count { it == '.' } > 1) return null
    if (!s.any { it in '0'..'9' }) return null
    return try {
        BigDecimal(s).setScale(2, RoundingMode.HALF_UP)
    } catch (e: NumberFormatException) {
        null
    }
}

/**
 * Estado do formulário de Nova viagem / Editar viagem: destino, datas e os
 * campos ligados total ⇅ diária. Editar um recalcula o outro com
 * [ValoresViagem]; mudar as datas mantém o campo digitado por último e
 * recalcula o outro (sem nenhum digitado, como ao editar viagem antiga, vale
 * o total). O campo que a pessoa está digitando nunca é reescrito, só o outro.
 *
 * Imutável: cada ação devolve um formulário novo (o `mutating` do Swift).
 */
data class FormularioViagem(
    val destino: String = "",
    val ida: LocalDate,
    val volta: LocalDate,
    val totalTexto: String = "",
    val diariaTexto: String = "",
    /** Último campo de valor editado (`null` = nenhum ainda). */
    val ultimoEditado: Campo? = null,
    /** Referência da janela de datas (o "hoje" do [br.com.softspend.app.services.RelogioDoDia]). */
    val hoje: LocalDate,
    /**
     * Datas gravadas da viagem em edição (`null` = viagem nova). A janela de
     * anos só barra a data que mudou: a viagem antiga que o servidor já
     * aceitou (hoje ± 5 anos) continua editável.
     */
    val idaOriginal: LocalDate? = null,
    val voltaOriginal: LocalDate? = null,
    /**
     * "Moeda da viagem" (ISO 4217, padrão Real): só a moeda que vem marcada ao
     * lançar um gasto. Total e diária seguem em reais; trocar não mexe nos
     * gastos já lançados.
     */
    val moeda: String = MoedaNaTela.REAL,
) {
    enum class Campo { TOTAL, DIARIA }

    /** Campo que segura um erro de validação (e recebe o foco na tela). */
    enum class CampoErro { DESTINO, IDA, VOLTA, TOTAL }

    /** O problema que impede salvar: a frase do aviso e o campo do foco. */
    data class ErroDeValidacao(val campo: CampoErro, val mensagem: String)

    /** Dias da viagem contando a ida e a volta; 0 se a volta é antes da ida. */
    val dias: Int get() = maxOf(0, ChronoUnit.DAYS.between(ida, volta).toInt() + 1)

    val total: BigDecimal? get() = lerValorDigitado(totalTexto)
    val diaria: BigDecimal? get() = lerValorDigitado(diariaTexto)

    /** Janela de datas: [ANOS_PERMITIDOS] anos antes e depois de [hoje]. */
    val intervaloDatas: ClosedRange<LocalDate>
        get() = hoje.minusYears(ANOS_PERMITIDOS.toLong())..hoje.plusYears(ANOS_PERMITIDOS.toLong())

    /**
     * Janela do calendário da ida: a normal, estendida até a ida original
     * quando ela já está fora (senão a edição de viagem antiga abriria o
     * calendário com a seleção fora da janela).
     */
    val intervaloIda: ClosedRange<LocalDate>
        get() {
            val janela = intervaloDatas
            val original = idaOriginal ?: return janela
            return minOf(janela.start, original)..maxOf(janela.endInclusive, original)
        }

    /** Janela do calendário da volta: começa na ida; o teto cobre a volta original fora da janela. */
    val intervaloVolta: ClosedRange<LocalDate>
        get() {
            var fim = maxOf(ida, intervaloDatas.endInclusive)
            voltaOriginal?.let { fim = maxOf(fim, it) }
            return ida..fim
        }

    /** Primeiro problema que impede salvar; `null` quando pode salvar. */
    val erroDeValidacao: ErroDeValidacao?
        get() {
            val total = this.total
            val diaria = this.diaria
            // Acima do teto o servidor devolve 422 e a viagem ficava tentando subir
            // para sempre. A diária digitada vira o total (diária × dias): basta
            // conferir os dois campos como lidos.
            if (textoDeValorPassaDoLimite(totalTexto) || textoDeValorPassaDoLimite(diariaTexto) ||
                (total != null && total > LimiteValor.MAXIMO) || (diaria != null && diaria > LimiteValor.MAXIMO)
            ) {
                return ErroDeValidacao(CampoErro.TOTAL, LimiteValor.MENSAGEM)
            }
            if (destino.isBlank()) return ErroDeValidacao(CampoErro.DESTINO, "Informe o destino")
            if (dias < 1) return ErroDeValidacao(CampoErro.VOLTA, "A volta precisa ser no dia da ida ou depois")
            if (total == null || total.signum() <= 0) {
                return ErroDeValidacao(CampoErro.TOTAL, "Informe o total ou a diária")
            }
            // Na edição a janela só barra a data que mudou.
            val janela = intervaloDatas
            if (dataMudadaForaDaJanela(ida, idaOriginal, janela)) {
                return ErroDeValidacao(CampoErro.IDA, "Escolha datas até $ANOS_PERMITIDOS anos antes ou depois de hoje")
            }
            if (dataMudadaForaDaJanela(volta, voltaOriginal, janela)) {
                return ErroDeValidacao(CampoErro.VOLTA, "Escolha datas até $ANOS_PERMITIDOS anos antes ou depois de hoje")
            }
            // Diária que arredonda a 0,00 o servidor recusa (`gt=0`).
            if (ValoresViagem.diaria(total, dias) < CENTAVO) {
                return ErroDeValidacao(CampoErro.TOTAL, "A diária ficaria abaixo de R$ 0,01. Aumente o total ou encurte a viagem")
            }
            return null
        }

    /** A frase do [erroDeValidacao] (o aviso perto do botão); `null` quando pode salvar. */
    val erro: String? get() = erroDeValidacao?.mensagem

    /** O campo do [erroDeValidacao], que recebe o foco; `null` quando pode salvar. */
    val campoErro: CampoErro? get() = erroDeValidacao?.campo

    fun editarTotal(texto: String): FormularioViagem =
        copy(totalTexto = limpar(texto), ultimoEditado = Campo.TOTAL).recalcularDiaria()

    fun editarDiaria(texto: String): FormularioViagem {
        val novo = copy(diariaTexto = limpar(texto), ultimoEditado = Campo.DIARIA)
        if (novo.dias <= 0) return novo
        val diaria = novo.diaria
        return novo.copy(
            totalTexto = if (diaria != null) formatarValorSemSimbolo(ValoresViagem.total(diaria, novo.dias)) else "",
        )
    }

    /** Muda a ida; se passar da volta, a volta acompanha. */
    fun mudarIda(data: LocalDate): FormularioViagem =
        copy(ida = data, volta = if (volta < data) data else volta).datasMudaram()

    fun mudarVolta(data: LocalDate): FormularioViagem = copy(volta = data).datasMudaram()

    /** Escolhe a moeda da viagem; código fora da lista vira Real. */
    fun escolherMoeda(codigo: String): FormularioViagem = copy(moeda = MoedaNaTela.codigoValido(codigo))

    /** Reescreve os dois campos no formato "2.700,00" (ao sair do campo). */
    fun formatarCampos(): FormularioViagem = copy(
        totalTexto = total?.let { formatarValorSemSimbolo(it) } ?: totalTexto,
        diariaTexto = diaria?.let { formatarValorSemSimbolo(it) } ?: diariaTexto,
    )

    /** `true` se a data está fora da janela e mudou em relação à gravada (sem original, toda data conta como mudada). */
    private fun dataMudadaForaDaJanela(data: LocalDate, original: LocalDate?, janela: ClosedRange<LocalDate>): Boolean {
        if (original != null && data == original) return false
        return data !in janela
    }

    /**
     * O campo que a pessoa digitou por último fica e o outro acompanha as
     * datas: quem tem diária fixa quer ver o total subir ao ganhar um dia,
     * não a diária cair.
     */
    private fun datasMudaram(): FormularioViagem {
        if (dias <= 0) return this
        val total = this.total
        val diaria = this.diaria
        return when {
            ultimoEditado == Campo.DIARIA && diaria != null && diaria.signum() > 0 ->
                copy(totalTexto = formatarValorSemSimbolo(ValoresViagem.total(diaria, dias)))
            total != null && total.signum() > 0 -> recalcularDiaria()
            diaria != null && diaria.signum() > 0 ->
                copy(totalTexto = formatarValorSemSimbolo(ValoresViagem.total(diaria, dias)))
            else -> this
        }
    }

    private fun recalcularDiaria(): FormularioViagem {
        if (dias <= 0) return this
        val total = this.total
        return copy(diariaTexto = if (total != null) formatarValorSemSimbolo(ValoresViagem.diaria(total, dias)) else "")
    }

    companion object {
        /**
         * Janela de anos aceita: 1 ano de folga sobre os 5 que o servidor
         * permite (hoje ± 5), porque a viagem pode subir dias depois de criada.
         */
        const val ANOS_PERMITIDOS = 4

        private val CENTAVO = BigDecimal("0.01")

        /** Só algarismos, vírgula e ponto (o que o teclado decimal digita ou se cola), até o teto do campo. */
        private fun limpar(texto: String): String =
            texto.filter { it in '0'..'9' || it == ',' || it == '.' }.take(MAX_CARACTERES_VALOR)

        /**
         * O `init` do iOS: com [total] (editar viagem), começa pelo total e
         * pela diária calculada, sem campo "digitado".
         */
        fun novo(
            ida: LocalDate,
            volta: LocalDate,
            hoje: LocalDate,
            total: BigDecimal? = null,
            destino: String = "",
            datasOriginais: Pair<LocalDate, LocalDate>? = null,
            moeda: String = MoedaNaTela.REAL,
        ): FormularioViagem {
            val base = FormularioViagem(
                destino = destino, ida = ida, volta = volta, hoje = hoje,
                idaOriginal = datasOriginais?.first, voltaOriginal = datasOriginais?.second,
                moeda = MoedaNaTela.codigoValido(moeda),
            )
            if (total == null || total.signum() <= 0) return base
            return base.copy(
                totalTexto = formatarValorSemSimbolo(total),
                diariaTexto = if (base.dias > 0) formatarValorSemSimbolo(ValoresViagem.diaria(total, base.dias)) else "",
            )
        }
    }
}
