package br.com.softspend.app.services

import java.math.BigDecimal
import java.math.RoundingMode

private val ZERO = BigDecimal.ZERO

/** Erro do cálculo de acerto da viagem (`ErroAcerto` do iOS). */
sealed class ErroAcerto : Exception() {
    /** As `partes` do gasto não somam o `valor` — fechar a conta com elas
     *  dividiria errado, então `saldos` recusa em vez de seguir. */
    data object PartesNaoSomamValor : ErroAcerto()
}

/**
 * Divisão dos gastos da viagem entre amigos (`Services/AcertoViagem.swift` do
 * iOS): quem pagou o quê, quanto cada um consumiu e as transferências que
 * zeram a conta. Só cálculo, sem banco nem tela — e sempre em [BigDecimal]
 * (nunca ponto flutuante, que acumularia erro de arredondamento na conta).
 */
object AcertoViagem {

    /** Um gasto pago por [pagoPor] e já dividido: [partes] é quanto cada id
     *  consumiu e deve somar [valor] (monte-as com [dividirIgual] ou com a
     *  divisão manual da tela). */
    data class GastoDividido(
        val valor: BigDecimal,
        val pagoPor: String,
        val partes: Map<String, BigDecimal>,
    )

    /** Pagamento que acerta parte da conta: [de] entrega [valor] para [para]. */
    data class Transferencia(
        val de: String,
        val para: String,
        val valor: BigDecimal,
    )

    /**
     * Divide [valor] em partes iguais de centavo entre [ids]. Quando o valor
     * não fecha (100 ÷ 3), o resto vira 1 centavo a mais para cada um dos
     * primeiros na ordem recebida — a soma das partes é sempre exatamente
     * [valor] (arredondado a centavos antes de dividir).
     * [ids] vazio devolve mapa vazio; id repetido conta uma vez só — o mapa
     * não comportaria duas partes para o mesmo id.
     */
    fun dividirIgual(valor: BigDecimal, ids: List<String>): Map<String, BigDecimal> {
        val unicos = ids.distinct()
        if (unicos.isEmpty()) return emptyMap()

        val total = centavos(valor)
        val base = total / unicos.size
        var resto = total - base * unicos.size   // mesmo sinal de `total`

        val partes = LinkedHashMap<String, BigDecimal>(unicos.size)
        for (id in unicos) {
            var parte = base
            if (resto != 0L) {
                val ajuste = if (resto > 0) 1L else -1L
                parte += ajuste
                resto -= ajuste
            }
            partes[id] = BigDecimal(parte).movePointLeft(2)
        }
        return partes
    }

    /**
     * Quanto cada id tem a receber (positivo) ou a pagar (negativo): o que
     * pagou menos as partes dele em cada gasto. Lança
     * [ErroAcerto.PartesNaoSomamValor] quando as `partes` de um gasto não
     * somam o `valor` dele — fechar a conta assim dividiria errado.
     */
    fun saldos(gastos: List<GastoDividido>): Map<String, BigDecimal> {
        val saldos = LinkedHashMap<String, BigDecimal>()
        for (gasto in gastos) {
            val soma = gasto.partes.values.fold(ZERO) { acc, parte -> acc.add(parte) }
            // `compareTo`, nunca `equals`: 90 e 90.00 são iguais aqui.
            if (soma.compareTo(gasto.valor) != 0) throw ErroAcerto.PartesNaoSomamValor
            saldos[gasto.pagoPor] = (saldos[gasto.pagoPor] ?: ZERO).add(gasto.valor)
            for ((id, parte) in gasto.partes) {
                saldos[id] = (saldos[id] ?: ZERO).subtract(parte)
            }
        }
        return saldos
    }

    /**
     * As transferências que zeram os [saldos]: a cada passo o maior devedor
     * paga ao maior credor, até não sobrar dívida. Empate é desfeito pela
     * ordem do id, então o mesmo cálculo gera sempre a mesma lista — não
     * importa a ordem interna do mapa. Ninguém paga a si mesmo (cada id tem
     * um saldo só) e saem no máximo n−1 transferências.
     */
    fun acerto(saldos: Map<String, BigDecimal>): List<Transferencia> {
        // Maior dívida/crédito primeiro; em empate, id menor primeiro.
        val porMaiorValorDepoisId =
            compareByDescending<Pair<String, BigDecimal>> { it.second }.thenBy { it.first }
        val devedores = saldos.filter { it.value < ZERO }
            .map { it.key to it.value.negate() }
            .sortedWith(porMaiorValorDepoisId)
            .toMutableList()
        val credores = saldos.filter { it.value > ZERO }
            .map { it.key to it.value }
            .sortedWith(porMaiorValorDepoisId)
            .toMutableList()

        val lista = ArrayList<Transferencia>()
        var i = 0
        var j = 0
        while (i < devedores.size && j < credores.size) {
            val valor = devedores[i].second.min(credores[j].second)
            lista.add(Transferencia(de = devedores[i].first, para = credores[j].first, valor = valor))
            devedores[i] = devedores[i].first to devedores[i].second.subtract(valor)
            credores[j] = credores[j].first to credores[j].second.subtract(valor)
            if (devedores[i].second.compareTo(ZERO) == 0) i++
            if (credores[j].second.compareTo(ZERO) == 0) j++
        }
        return lista
    }

    /** [valor] em centavos inteiros, arredondado (meio centavo para longe de
     *  zero, o `.plain` do iOS) — a divisão se dá em centavos, sem fração. */
    private fun centavos(valor: BigDecimal): Long =
        valor.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact()
}
