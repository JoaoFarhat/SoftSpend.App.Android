package br.com.softspend.app.models

import br.com.softspend.app.services.LimiteTexto
import br.com.softspend.app.services.LimiteValor
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

// A parte sem foto do `Services/LancamentoGasto.swift` e do
// `ConfirmarGastoView.swift` do iOS (docs/telas-android.md §4.1 e §7.5): pura,
// sem Android, para rodar como teste de unidade no PC.

/** Quanto ainda dá para gastar hoje depois de um gasto de [valor] (`livreHoje − valor`). Negativo = passa da diária. */
fun sobraDepois(valor: BigDecimal, resumo: ResumoViagem): BigDecimal = resumo.livreHoje.subtract(valor)

/** 43.10 → "43,10", como o campo de valor mostra (`textoValorBRL` do iOS). */
fun textoValorBRL(valor: BigDecimal): String = formatarValorSemSimbolo(valor)

/**
 * Um dia por data (`diasValidos` do iOS): com duplicata antiga ainda no
 * aparelho, fica o que já está no servidor (ou o que tem mais gastos), para o
 * gasto não ir para a cópia. Do primeiro ao último dia.
 */
fun diasValidos(viagem: Viagem?): List<Dia> =
    viagem?.dias.orEmpty()
        .groupBy { it.data }
        .values
        .map { mesmos -> mesmos.maxWith(compareBy<Dia>({ if (it.backendId != null) 1 else 0 }, { it.gastos.size })) }
        .sortedBy { it.data }

/** O dia da viagem que cai em [hoje]; senão o primeiro dia (`diaDeHoje` do iOS). */
fun diaDeHoje(viagem: Viagem?, hoje: LocalDate): Dia? {
    val dias = diasValidos(viagem)
    return dias.firstOrNull { it.data == hoje } ?: dias.firstOrNull()
}

/**
 * O gasto sendo lançado ou editado (`RascunhoGasto` do iOS, sem a parte do
 * comprovante, que é da fase 5). Imutável: o ViewModel troca a cópia.
 */
data class RascunhoGasto(
    val titulo: String = "",
    val valorTexto: String = "",
    val categoria: Categoria = Categoria.ALIMENTACAO,
    /** Dia escolhido (id local); `null` = "Escolher". */
    val diaId: UUID? = null,
    /** Gasto em edição; `null` = gasto novo. */
    val gastoId: UUID? = null,
    /** Valor e data do dia do gasto antes da edição (já contados no resumo de hoje). */
    val valorOriginal: BigDecimal = BigDecimal.ZERO,
    val dataOriginal: LocalDate? = null,
    /** Campos que a pessoa digitou: a leitura do comprovante (fase 5) não os sobrescreve. */
    val camposEditados: Set<Campo> = emptySet(),
    /** Aviso do salvamento, em `alertaTexto` acima da Descrição. */
    val aviso: String? = null,
    val salvando: Boolean = false,
    /** Algum resultado da leitura do comprovante já preencheu os campos (fase 5). */
    val leuComprovante: Boolean = false,
) {
    enum class Campo { TITULO, VALOR, CATEGORIA }

    val editando: Boolean get() = gastoId != null

    /** "43,10", "43.10" ou "R$ 1.183" → valor com 2 casas. Inválido vale 0. */
    val valor: BigDecimal get() = lerValorDigitado(valorTexto) ?: BigDecimal.ZERO

    /** Descrição não vazia + valor > 0 + valor ≤ teto + dia escolhido + não salvando. */
    val podeSalvar: Boolean
        get() = titulo.isNotBlank() &&
            valor > BigDecimal.ZERO &&
            valor <= LimiteValor.MAXIMO &&
            diaId != null &&
            !salvando

    /** Motivo de o Salvar estar desligado quando o valor passa do teto do servidor. */
    val erroValor: String? get() = if (valor > LimiteValor.MAXIMO) LimiteValor.MENSAGEM else null

    /** Edição feita pela pessoa (`marcarEditado` do iOS). */
    fun marcarEditado(campo: Campo): RascunhoGasto = copy(camposEditados = camposEditados + campo)

    fun comTitulo(texto: String): RascunhoGasto = copy(titulo = LimiteTexto.cortarTitulo(texto)).marcarEditado(Campo.TITULO)
    fun comValor(texto: String): RascunhoGasto = copy(valorTexto = texto).marcarEditado(Campo.VALOR)
    fun comCategoria(nova: Categoria): RascunhoGasto = copy(categoria = nova).marcarEditado(Campo.CATEGORIA)

    /**
     * O que a leitura do comprovante pode preencher (o `aplicar` do iOS,
     * docs/comprovante-android.md §5.3): título não vazio (cortado no limite
     * do servidor), valor > 0 e categoria — cada um só se a pessoa ainda não o
     * editou. A leitura nunca marca campo como editado.
     */
    fun aplicarLeitura(titulo: String?, valor: BigDecimal?, categoria: Categoria?): RascunhoGasto {
        var r = this
        if (!titulo.isNullOrEmpty() && Campo.TITULO !in camposEditados) {
            r = r.copy(titulo = LimiteTexto.titulo(titulo), leuComprovante = true)
        }
        if (valor != null && valor > BigDecimal.ZERO && Campo.VALOR !in camposEditados) {
            r = r.copy(valorTexto = textoValorBRL(valor), leuComprovante = true)
        }
        if (categoria != null && Campo.CATEGORIA !in camposEditados) {
            r = r.copy(categoria = categoria)
        }
        return r
    }

    /**
     * Marca o salvamento como em andamento (`iniciarSalvamento` do iOS).
     * `null` se já estava salvando ou se ainda não dá para salvar: o segundo
     * toque é ignorado.
     */
    fun iniciarSalvamento(): RascunhoGasto? = if (podeSalvar) copy(salvando = true, aviso = null) else null

    companion object {
        /** O rascunho de quem abre "Editar" no detalhe do gasto. */
        fun editando(gasto: Gasto, dataDoDia: LocalDate): RascunhoGasto = RascunhoGasto(
            titulo = gasto.titulo,
            valorTexto = textoValorBRL(gasto.valor),
            categoria = gasto.categoria,
            diaId = gasto.diaId,
            gastoId = gasto.id,
            valorOriginal = gasto.valor,
            dataOriginal = dataDoDia,
        )

        /**
         * O rascunho de "Lançar de novo": copia descrição, valor e categoria,
         * mas nasce gasto novo (`gastoId` e `diaId` vazios) e sem nenhum campo
         * marcado como digitado — a leitura da nota ainda pode trocá-los.
         */
        fun copiando(gasto: Gasto): RascunhoGasto = RascunhoGasto(
            titulo = gasto.titulo,
            valorTexto = textoValorBRL(gasto.valor),
            categoria = gasto.categoria,
        )
    }
}

/** A faixa da diária do Lançar (§7.5): só durante a viagem e só para o dia de hoje. */
sealed interface FaixaDiaria {
    /** "Hoje ainda sobra **{BRL}** depois deste" (`ok`/`okFundo`). */
    data class Sobra(val valor: BigDecimal) : FaixaDiaria

    /** "Passa **{BRL}** da diária" (`alertaTexto`/`alertaFundo`). */
    data class Passa(val valor: BigDecimal) : FaixaDiaria
}

/**
 * A faixa da diária (`faixaSobra` do `ConfirmarGastoView.swift`): durante a
 * viagem e com o dia de hoje escolhido. Na edição, o valor antigo já está no
 * total de hoje: desconta [RascunhoGasto.valorOriginal] se o dia original
 * também era hoje.
 */
fun faixaDaDiaria(viagem: Viagem?, hoje: LocalDate, rascunho: RascunhoGasto, dataEscolhida: LocalDate?): FaixaDiaria? {
    val resumo = ResumoViagem(viagem, hoje)
    if (resumo.estado !is EstadoViagem.Durante) return null
    if (dataEscolhida != hoje) return null
    val jaContado = if (rascunho.dataOriginal == hoje) rascunho.valorOriginal else BigDecimal.ZERO
    val sobra = sobraDepois(rascunho.valor.subtract(jaContado), resumo)
    return if (sobra < BigDecimal.ZERO) FaixaDiaria.Passa(sobra.negate()) else FaixaDiaria.Sobra(sobra)
}
