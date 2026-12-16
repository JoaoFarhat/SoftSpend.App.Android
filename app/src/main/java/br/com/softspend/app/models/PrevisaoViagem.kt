package br.com.softspend.app.models

import br.com.softspend.app.tema.formatarBRLCurto
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val ZERO = BigDecimal.ZERO

/**
 * O saldo previsto no fim da viagem, já arredondado para o real inteiro
 * (`HALF_UP`); `null` fora das regras: sem dias, hoje fora do intervalo,
 * primeiro dia ou total não positivo.
 *
 * A média é a dos dias fechados (antes de hoje; ausente vale zero). Hoje e os
 * dias que faltam entram pelo maior entre essa média e o que já está lançado
 * neles. Os dias são contínuos do primeiro ao último.
 */
fun previsaoDoFim(dias: List<Pair<LocalDate, BigDecimal>>, total: BigDecimal, hoje: LocalDate): BigDecimal? {
    if (total <= ZERO) return null

    val porDia = HashMap<LocalDate, BigDecimal>()
    for ((data, gasto) in dias) porDia[data] = (porDia[data] ?: ZERO).add(gasto)

    val primeiro = porDia.keys.minOrNull() ?: return null
    val ultimo = porDia.keys.maxOrNull() ?: return null
    if (hoje <= primeiro || hoje > ultimo) return null

    val diasFechados = ChronoUnit.DAYS.between(primeiro, hoje).toInt()
    var gastoFechado = ZERO
    var cursor = primeiro
    repeat(diasFechados) {
        gastoFechado = gastoFechado.add(porDia[cursor] ?: ZERO)
        cursor = cursor.plusDays(1)
    }

    // A conta exata evita arredondar a média antes do saldo final: x > média
    // equivale a x * diasFechados > gastoFechado, e o denominador entra só na
    // divisão já arredondada para o real inteiro.
    var gastoAcimaDaMedia = ZERO
    var diasPelaMedia = 0
    val fechadosDecimal = BigDecimal(diasFechados)
    cursor = hoje
    while (cursor <= ultimo) {
        val gasto = porDia[cursor] ?: ZERO
        if (gasto.multiply(fechadosDecimal) > gastoFechado) {
            gastoAcimaDaMedia = gastoAcimaDaMedia.add(gasto)
        } else {
            diasPelaMedia++
        }
        cursor = cursor.plusDays(1)
    }

    val saldoVezesDiasFechados = total
        .subtract(gastoFechado)
        .subtract(gastoAcimaDaMedia)
        .multiply(fechadosDecimal)
        .subtract(gastoFechado.multiply(BigDecimal(diasPelaMedia)))
    return saldoVezesDiasFechados.divide(fechadosDecimal, 0, RoundingMode.HALF_UP)
}

internal fun sinalEInteiroDoSaldo(saldo: BigDecimal): Pair<Int, BigDecimal> {
    val inteiro = saldo.setScale(0, RoundingMode.HALF_UP)
    return inteiro.signum() to inteiro.abs()
}

/** A frase da previsão no Início: sobra, falta ou o total certinho. */
fun frasePrevisao(saldo: BigDecimal): String {
    val (sinal, inteiro) = sinalEInteiroDoSaldo(saldo)
    return when {
        sinal > 0 -> "No ritmo atual, você termina com ${formatarBRLCurto(inteiro)} sobrando."
        sinal < 0 -> "No ritmo atual, você passa ${formatarBRLCurto(inteiro)} do total."
        else -> "No ritmo atual, você gasta o total certinho."
    }
}
