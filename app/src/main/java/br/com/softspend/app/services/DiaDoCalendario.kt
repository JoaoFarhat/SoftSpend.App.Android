package br.com.softspend.app.services

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * O fuso em que o app guarda o dia da viagem (docs/fuso-horario.md §3): o dia
 * é uma data de calendário, sem fuso, e o Room guarda a **meia-noite UTC**
 * dessa data. Não depende do fuso do celular: "21/07" gravado em Paris é
 * "21/07" lido em São Paulo ou em Honolulu.
 */
val FusoDoDia: ZoneId = ZoneOffset.UTC

/**
 * O dia da viagem como data de calendário (`"yyyy-MM-dd"`), sem hora nem fuso
 * (`Services/DiaDoCalendario.swift` e `docs/data-do-dia.md` do iOS).
 *
 * `DiaSoftex.data` é um instante: a meia-noite UTC do dia ([FusoDoDia]). O dia
 * trafega também como `data_local`, a data que o usuário vê; ao receber, o app
 * guarda a meia-noite UTC daquela data. O fuso continua como parâmetro só para
 * os testes.
 */
object DiaDoCalendario {

    private val formato = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Hora UTC a partir da qual um instante sem `data_local` é a meia-noite do dia seguinte. */
    private const val HORA_DO_DIA_SEGUINTE = 11

    /** `"yyyy-MM-dd"` de [data] no [fuso]: a data de calendário que a tela mostra. */
    fun texto(data: Instant, fuso: ZoneId = FusoDoDia): String {
        val dia = data.atZone(fuso).toLocalDate()
        // Locale.ROOT: algarismos ASCII em qualquer idioma do aparelho.
        return String.format(Locale.ROOT, "%04d-%02d-%02d", dia.year, dia.monthValue, dia.dayOfMonth)
    }

    /** O início do dia [texto] no [fuso]; `null` se o texto não é uma data
     *  válida nesse formato (resposta fora do esperado não derruba a leitura). */
    fun inicioDoDia(texto: String, fuso: ZoneId = FusoDoDia): Instant? {
        if (!formato.matches(texto)) return null
        return try {
            val (ano, mes, dia) = texto.split("-").map(String::toInt)
            LocalDate.of(ano, mes, dia).atStartOfDay(fuso).toInstant()
        } catch (e: DateTimeException) {
            null
        }
    }

    /**
     * A data de calendário de um instante que é a meia-noite de **algum** fuso
     * (dia sem `data_local` e a migração do Room 1 → 2; `docs/data-do-dia.md`
     * §4 do iOS): hora UTC ≥ 11 → dia UTC seguinte (meia-noite de um fuso a
     * leste, como Paris às 22:00Z ou a Índia às 18:30Z); senão, o próprio dia
     * UTC (meia-noite UTC ou de um fuso a oeste, como São Paulo às 03:00Z).
     * Meia-noite UTC fica como está, então aplicar de novo não muda nada.
     */
    fun diaDeCalendario(instante: Instant): LocalDate {
        val utc = instante.atZone(ZoneOffset.UTC)
        val dia = utc.toLocalDate()
        return if (utc.hour >= HORA_DO_DIA_SEGUINTE) dia.plusDays(1) else dia
    }

    /** O instante que o Room guarda para a data [dia]: a meia-noite UTC. */
    fun instanteDoDia(dia: LocalDate): Instant = dia.atStartOfDay(FusoDoDia).toInstant()

    /** A data de calendário de um `dia.data` do Room (meia-noite UTC). */
    fun dataDoInstante(instante: Instant): LocalDate = instante.atZone(FusoDoDia).toLocalDate()
}
