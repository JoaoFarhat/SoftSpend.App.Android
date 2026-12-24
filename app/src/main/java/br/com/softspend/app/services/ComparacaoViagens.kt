package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.ValoresViagem
import br.com.softspend.app.models.Viagem
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.UUID

private val ZERO = BigDecimal.ZERO
private val DOIS = BigDecimal("2")
private val CINCO = BigDecimal("5")

/**
 * Base da tela "Comparar viagens" e da sugestão de valor por dia da próxima
 * viagem (`Services/ComparacaoViagens.swift` do iOS): resume as viagens já
 * encerradas da própria pessoa montando um [ResumoViagem] de cada uma — só
 * cálculo sobre os dados que já estão no aparelho, sem servidor. A viagem de
 * convidado fica de fora: os gastos são do grupo, não a média dela.
 *
 * Diferença com o iOS: lá o filtro `deletadoEm == nil` está na função; aqui a
 * lista já chega só com o que está vivo (`RepositorioViagens.observarViagens`,
 * que também já entrega só dias e gastos vivos), então o filtro é do
 * repositório.
 */
object ComparacaoViagens {

    /** Uma viagem encerrada já resumida para a comparação. */
    data class ViagemComparada(
        val cicloId: UUID,
        val titulo: String,
        /** Dias de viagem, inclusive os sem gasto (dia sem gasto conta). */
        val dias: Int,
        /** Soma dos gastos não apagados dos dias não apagados. */
        val gastoTotal: BigDecimal,
        /** [gastoTotal] ÷ [dias], com 2 casas (mesma conta de `ValoresViagem.diaria`). */
        val mediaPorDia: BigDecimal,
        /** Total por categoria; a soma das partes bate com [gastoTotal]. */
        val porCategoria: Map<Categoria, BigDecimal>,
        /** Dias que passaram da diária (o `diasEstourados` do [ResumoViagem]). */
        val diasAcimaDaDiaria: Int,
        /** O último dia da viagem. */
        val fim: LocalDate,
    )

    /**
     * Viagens encerradas para comparar: da própria pessoa (a de convidado fica
     * de fora), com estado [EstadoViagem.Encerrada] no [ResumoViagem] e com ao
     * menos um gasto vivo. Ordenadas da que terminou por último para a mais
     * antiga; no empate, pelo `cicloId` em minúsculas crescente. No máximo 10.
     */
    fun comparar(
        viagens: List<Viagem>,
        hoje: LocalDate,
    ): List<ViagemComparada> {
        val lista = viagens.filterNot { it.papel == PapelNaViagem.CONVIDADO }.mapNotNull { viagem ->
            val resumo = ResumoViagem(viagem, hoje)
            if (resumo.estado != EstadoViagem.Encerrada) return@mapNotNull null
            val fim = resumo.dias.lastOrNull()?.data ?: return@mapNotNull null

            // Mesmos gastos que o `ResumoViagem` soma: dos dias vivos, só os
            // não apagados — por isso a soma de `porCategoria` dá `gastoTotal`.
            val porCategoria = HashMap<Categoria, BigDecimal>()
            for (dia in viagem.dias) {
                for (gasto in dia.gastos) {
                    porCategoria[gasto.categoria] =
                        (porCategoria[gasto.categoria] ?: ZERO).add(gasto.valor)
                }
            }
            if (porCategoria.isEmpty()) return@mapNotNull null

            ViagemComparada(
                cicloId = viagem.id,
                titulo = viagem.titulo,
                dias = resumo.dias.size,
                gastoTotal = resumo.gastoTotal,
                mediaPorDia = ValoresViagem.diaria(resumo.gastoTotal, resumo.dias.size),
                porCategoria = porCategoria,
                diasAcimaDaDiaria = resumo.diasEstourados,
                fim = fim,
            )
        }
        return lista.sortedWith(
            compareByDescending<ViagemComparada> { it.fim }
                .thenBy { it.cicloId.toString().lowercase() },
        ).take(10)
    }

    /**
     * Diária sugerida para a próxima viagem: mediana da [ViagemComparada.mediaPorDia]
     * das até 5 primeiras viagens da lista (as mais recentes, na ordem de
     * [comparar]), arredondada para cima ao múltiplo de R$ 5. `null` com menos
     * de 2 viagens — uma só não é base de comparação.
     */
    fun sugestaoDiaria(viagens: List<ViagemComparada>): BigDecimal? {
        val medias = viagens.take(5).map { it.mediaPorDia }.sorted()
        if (medias.size < 2) return null
        val meio = medias.size / 2
        val mediana = if (medias.size % 2 == 0) {
            medias[meio - 1].add(medias[meio]).divide(DOIS)
        } else {
            medias[meio]
        }
        // `divide` já com a escala final: `mediana / 5` pode não terminar
        // (33,33 / 5), e as médias nunca são negativas.
        return mediana.divide(CINCO, 0, RoundingMode.CEILING).multiply(CINCO)
    }

    /**
     * Sugestão a partir das viagens do aparelho, com a mesma leitura da tela
     * "Comparar viagens": antes de comparar, saem as viagens encerradas
     * incompletas no aparelho ([viagemIncompletaParaComparacao]).
     */
    fun sugestaoDiaria(viagens: List<Viagem>, hoje: LocalDate): BigDecimal? =
        sugestaoDiaria(comparar(viagens.filterNot { viagemIncompletaParaComparacao(it, hoje) }, hoje))

    /**
     * Viagem encerrada cuja soma dos gastos vivos no aparelho não bate com o
     * `gasto_total` gravado ([Viagem.gastoTotal]) fica fora da comparação: a
     * leitura local está incompleta e a média calculada com ela não é a da
     * viagem. A viagem de convidado também fica de fora, pelo filtro do
     * [comparar]; esta função só mede se a leitura local está completa. A soma
     * é a do [ResumoViagem] — gastos vivos de dias vivos. Gasto local ainda
     * não enviado já entrou no `gasto_total`, então não vira divergência.
     * Comparação por `compareTo` (100 e 100.00 batem).
     */
    fun viagemIncompletaParaComparacao(viagem: Viagem, hoje: LocalDate): Boolean {
        val resumo = ResumoViagem(viagem, hoje)
        if (resumo.estado != EstadoViagem.Encerrada) return false
        return resumo.gastoTotal.compareTo(viagem.gastoTotal) != 0
    }
}
