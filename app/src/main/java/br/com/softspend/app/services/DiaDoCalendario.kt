package br.com.softspend.app.services

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * O dia da viagem como data de calendário pura (`LocalDate`, `"yyyy-MM-dd"`),
 * sem hora nem fuso (docs/fuso-horario.md §3; `Services/DiaDoCalendario.swift`
 * do iOS). É assim no domínio, no Room (`dia.data` é TEXT `"yyyy-MM-dd"` desde
 * a versão 3 do banco) e no fio (`data_local`): "21/07" é 21/07 em qualquer
 * lugar do mundo e não se mexe quando o celular troca de fuso.
 *
 * O fuso só aparece para converter um **instante de verdade** (a hora de um
 * gasto, o `recebidaEm` de uma compra) na data em que ele caiu, e sempre
 * passado por quem chama ([diaDoInstante]): nenhuma função daqui tem fuso padrão.
 */
object DiaDoCalendario {

    private val formato = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Hora UTC a partir da qual um instante sem `data_local` é a meia-noite do dia seguinte. */
    private const val HORA_DO_DIA_SEGUINTE = 11

    /** `"yyyy-MM-dd"` do [dia]: o `data_local` do fio e o valor da coluna `dia.data`. */
    fun texto(dia: LocalDate): String =
        // Locale.ROOT: algarismos ASCII em qualquer idioma do aparelho.
        String.format(Locale.ROOT, "%04d-%02d-%02d", dia.year, dia.monthValue, dia.dayOfMonth)

    /** A data de um `"yyyy-MM-dd"`; `null` se o texto não é uma data válida
     *  nesse formato (resposta fora do esperado não derruba a leitura). */
    fun data(texto: String): LocalDate? {
        if (!formato.matches(texto)) return null
        return try {
            val (ano, mes, dia) = texto.split("-").map(String::toInt)
            LocalDate.of(ano, mes, dia)
        } catch (e: DateTimeException) {
            null
        }
    }

    /**
     * A data em que o instante [instante] cai no [fuso] (a hora de um gasto,
     * a chegada de uma compra, o "agora" do relógio). O [fuso] é obrigatório:
     * quem chama diz qual é (o do celular no momento da conta, `fusoDoCelular()`).
     */
    fun diaDoInstante(instante: Instant, fuso: ZoneId): LocalDate = instante.atZone(fuso).toLocalDate()

    /**
     * O `data` (instante) que o fio leva junto do `data_local`: a meia-noite
     * UTC do [dia] (`…T00:00:00Z`). O servidor novo usa o `data_local`; o antigo,
     * que só lê `data`, lê 00:00Z como o mesmo dia (docs/fuso-horario.md §3).
     */
    fun instanteNoFio(dia: LocalDate): Instant = dia.atStartOfDay(ZoneOffset.UTC).toInstant()

    /**
     * A data de calendário de um instante que é a meia-noite de **algum** fuso
     * (dia que chega do servidor antigo sem `data_local` e as migrações do
     * Room; `docs/data-do-dia.md` §4 do iOS): hora UTC ≥ 11 → dia UTC seguinte
     * (meia-noite de um fuso a leste, como Paris às 22:00Z ou a Índia às
     * 18:30Z); senão, o próprio dia UTC (meia-noite UTC ou de um fuso a oeste,
     * como São Paulo às 03:00Z). Meia-noite UTC fica como está, então aplicar
     * de novo não muda nada.
     */
    fun diaDeCalendario(instante: Instant): LocalDate {
        val utc = instante.atZone(ZoneOffset.UTC)
        val dia = utc.toLocalDate()
        return if (utc.hour >= HORA_DO_DIA_SEGUINTE) dia.plusDays(1) else dia
    }
}
