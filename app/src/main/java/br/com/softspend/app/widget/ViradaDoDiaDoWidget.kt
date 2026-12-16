package br.com.softspend.app.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Ação do alarme da virada; o intent é explícito, então não entra no filtro do manifesto. */
internal const val ACAO_VIRADA_DO_DIA = "br.com.softspend.app.widget.VIRADA_DO_DIA"

private const val PEDIDO_VIRADA_DO_DIA = 0
private val HORA_DEPOIS_DA_VIRADA = LocalTime.of(0, 1)

/**
 * 00:01 do dia civil seguinte a [agora] no [fuso]. A conta é feita na data
 * local e convertida de volta (não é "+24h"): em dia de horário de verão o
 * horário continua sendo o do relógio da parede. Se 00:01 não existir porque
 * o relógio pulou à meia-noite, o `atZone` desloca para o horário válido
 * equivalente (01:01 num salto de uma hora).
 */
internal fun proximaVirada(agora: Instant, fuso: ZoneId): Instant {
    val amanha = agora.atZone(fuso).toLocalDate().plusDays(1)
    return amanha.atTime(HORA_DEPOIS_DA_VIRADA).atZone(fuso).toInstant()
}

/**
 * Agenda a próxima virada com alarme inexato: `AlarmManager.set` (desde a
 * API 19 ele já é inexato) e `RTC`, sem `_WAKEUP` e sem permissão de alarme
 * exato. O celular pode acordar alguns minutos depois; o widget recalcula o
 * dia ao desenhar, então o atraso não muda o resultado.
 */
internal fun agendar(contexto: Context, agora: Instant, fuso: ZoneId) {
    val alarmes = contexto.getSystemService(AlarmManager::class.java) ?: return
    alarmes.set(
        AlarmManager.RTC,
        proximaVirada(agora, fuso).toEpochMilli(),
        pendente(contexto),
    )
}

/** Cancela o alarme da virada (o último widget saiu da tela inicial). */
internal fun cancelar(contexto: Context) {
    val alarmes = contexto.getSystemService(AlarmManager::class.java) ?: return
    val pendente = pendente(contexto)
    alarmes.cancel(pendente)
    pendente.cancel()
}

/** O broadcast explícito do alarme; sempre a mesma identidade para agendar de novo ou cancelar. */
private fun pendente(contexto: Context): PendingIntent {
    val intent = Intent(contexto, SoftSpendHojeReceiver::class.java)
        .setAction(ACAO_VIRADA_DO_DIA)
    return PendingIntent.getBroadcast(
        contexto,
        PEDIDO_VIRADA_DO_DIA,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
