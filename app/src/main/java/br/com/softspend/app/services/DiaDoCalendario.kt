package br.com.softspend.app.services

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * O dia da viagem como data de calendário (`"yyyy-MM-dd"`), sem hora nem fuso
 * (`Services/DiaDoCalendario.swift` e `docs/data-do-dia.md` do iOS).
 *
 * `DiaSoftex.data` é um instante — a meia-noite local de quando o dia foi
 * criado. O dia trafega também como `data_local`, a data que o usuário vê, e
 * ao receber o app reconstrói `data` como o início daquele dia no fuso do
 * aparelho. O fuso entra por parâmetro para os testes não dependerem do fuso
 * da máquina.
 */
object DiaDoCalendario {

    private val formato = Regex("""\d{4}-\d{2}-\d{2}""")

    /** `"yyyy-MM-dd"` de [data] no [fuso]: a data de calendário que a tela mostra. */
    fun texto(data: Instant, fuso: ZoneId = ZoneId.systemDefault()): String {
        val dia = data.atZone(fuso).toLocalDate()
        // Locale.ROOT: algarismos ASCII em qualquer idioma do aparelho.
        return String.format(Locale.ROOT, "%04d-%02d-%02d", dia.year, dia.monthValue, dia.dayOfMonth)
    }

    /** O início do dia [texto] no [fuso]; `null` se o texto não é uma data
     *  válida nesse formato (resposta fora do esperado não derruba a leitura). */
    fun inicioDoDia(texto: String, fuso: ZoneId = ZoneId.systemDefault()): Instant? {
        if (!formato.matches(texto)) return null
        return try {
            val (ano, mes, dia) = texto.split("-").map(String::toInt)
            LocalDate.of(ano, mes, dia).atStartOfDay(fuso).toInstant()
        } catch (e: DateTimeException) {
            null
        }
    }
}
