package br.com.softspend.app.services

import br.com.softspend.app.models.Dia
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Aviso antes de encurtar a viagem (`Services/EncurtarViagem.swift` do iOS):
 * [RepositorioViagens.editarViagem] apaga os dias fora das novas datas e os
 * gastos deles. A tela conta quantos gastos estão em risco e pede confirmação
 * em vez de excluir sem aviso.
 */
object EncurtarViagem {
    /**
     * Número de gastos dos dias que ficam fora de `ida...volta`. Mesma regra do
     * `editarViagem`: o dia sobrevive se a data dele é uma das novas datas
     * (ida + i dias, no mínimo 1). Os dias e gastos do domínio já são só os
     * vivos (o repositório não entrega o que tem `deletadoEm`).
     */
    fun gastosForaDoPeriodo(dias: List<Dia>, ida: LocalDate, volta: LocalDate): Int {
        val quantidade = maxOf(ChronoUnit.DAYS.between(ida, volta).toInt() + 1, 1)
        val novasDatas = (0 until quantidade).map { ida.plusDays(it.toLong()) }.toSet()
        return dias.filter { it.data !in novasDatas }.sumOf { it.gastos.size }
    }
}
