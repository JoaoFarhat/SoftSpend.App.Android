package br.com.softspend.app.widget

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLooper

/**
 * A virada do widget "hoje": a conta civil de 00:01 e o alarme inexato que a
 * entrega sem permissão nova. O Robolectric fica no SDK 34 porque o build roda
 * em Java 17 (o SDK 36 do targetSdk pediria Java 21).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViradaDoDiaDoWidgetTest {
    private val novaYork: ZoneId = ZoneId.of("America/New_York")
    private val havana: ZoneId = ZoneId.of("America/Havana")
    private val saoPaulo: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val paris: ZoneId = ZoneId.of("Europe/Paris")
    private val contexto: Context = ApplicationProvider.getApplicationContext()

    private fun instante(fuso: ZoneId, dataHora: LocalDateTime): Instant = dataHora.atZone(fuso).toInstant()

    /** 23:59, 00:00 e 12:00 agendam a mesma 00:01 do dia civil seguinte. */
    @Test fun proximaViradaNasHorasDaBordaENoMeioDoDia() {
        val esperado = instante(novaYork, LocalDateTime.of(2026, 7, 21, 0, 1))
        for (hora in listOf(23 to 59, 0 to 0, 12 to 0)) {
            val agora = instante(novaYork, LocalDateTime.of(2026, 7, 20, hora.first, hora.second))

            assertEquals("às ${hora.first}:%02d".format(hora.second), esperado, proximaVirada(agora, novaYork))
        }
    }

    /** No dia curto do horário de verão, a virada continua sendo 00:01 no relógio da parede. */
    @Test fun proximaViradaNoDiaDeHorarioDeVeraoUsaHoraCivil() {
        val agora = instante(novaYork, LocalDateTime.of(2026, 3, 8, 12, 0))
        val esperado = instante(novaYork, LocalDateTime.of(2026, 3, 9, 0, 1))

        assertEquals(esperado, proximaVirada(agora, novaYork))
    }

    /** Havana pula de 00:00 para 01:00; 00:01 não existe e vira o equivalente válido, 01:01. */
    @Test fun proximaViradaQuando001NaoExisteNoSaltoDeHorario() {
        val agora = instante(havana, LocalDateTime.of(2026, 3, 7, 12, 0))
        val esperado = instante(havana, LocalDateTime.of(2026, 3, 8, 1, 1))

        assertEquals(esperado, proximaVirada(agora, havana))
    }

    /** O mesmo instante é 20/07 em São Paulo e 21/07 em Paris: o fuso novo decide a data. */
    @Test fun proximaViradaDepoisDeTrocarDeFusoUsaOFusoNovo() {
        val instante = Instant.parse("2026-07-21T01:30:00Z")

        val emSaoPaulo = proximaVirada(instante, saoPaulo).atZone(saoPaulo).toLocalDateTime()
        val depoisDaTroca = proximaVirada(instante, paris).atZone(paris).toLocalDateTime()

        assertEquals(LocalDateTime.of(2026, 7, 21, 0, 1), emSaoPaulo)
        assertEquals(LocalDateTime.of(2026, 7, 22, 0, 1), depoisDaTroca)
    }

    /** O `onUpdate` deixa um alarme de relógio de parede (RTC), não-wakeup, para a próxima virada. */
    @Test fun onUpdateDeixaAlarmeNaoWakeupParaProximaVirada() {
        val agora = Instant.parse("2026-07-20T15:00:00Z")
        val receptor = receptorEm(agora)

        mandarUpdateDoWidget(receptor)

        val alarme = alarmes().single()
        assertEquals(AlarmManager.RTC, alarme.getType())
        assertNotEquals(AlarmManager.RTC_WAKEUP, alarme.getType())
        assertNotEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarme.getType())
        assertEquals(proximaVirada(agora, novaYork).toEpochMilli(), alarme.getTriggerAtMs())

        val pendente = shadowOf(operacaoPendente(alarme))
        assertTrue(pendente.isBroadcast)
        assertTrue(pendente.isImmutable)
        assertEquals(ACAO_VIRADA_DO_DIA, pendente.savedIntent.action)
        assertEquals(ComponentName(contexto, SoftSpendHojeReceiver::class.java), pendente.savedIntent.component)
    }

    /** Ao tocar às 00:01, a própria ação agenda a virada seguinte (sem acumular alarmes). */
    @Test fun acaoDaViradaReagendaParaODiaSeguinte() {
        var agora = Instant.parse("2026-07-20T15:00:00Z")
        val receptor = SoftSpendHojeReceiver(agora = { agora }, fuso = { novaYork })
        mandarUpdateDoWidget(receptor)
        val primeira = alarmes().single()
        assertEquals(
            LocalDateTime.of(2026, 7, 21, 0, 1),
            Instant.ofEpochMilli(primeira.getTriggerAtMs()).atZone(novaYork).toLocalDateTime(),
        )

        agora = Instant.ofEpochMilli(primeira.getTriggerAtMs())
        mandarAcaoDaVirada(receptor)

        val nova = alarmes().single()
        assertEquals(proximaVirada(agora, novaYork).toEpochMilli(), nova.getTriggerAtMs())
        assertEquals(
            LocalDateTime.of(2026, 7, 22, 0, 1),
            Instant.ofEpochMilli(nova.getTriggerAtMs()).atZone(novaYork).toLocalDateTime(),
        )
    }

    /** A mesma ação sem o componente do alarme (um broadcast de fora) não agenda nem redesenha. */
    @Test fun acaoDaViradaSemComponenteEhIgnorada() {
        val receptor = receptorEm(Instant.parse("2026-07-20T15:00:00Z"))

        comReceptorRegistrado(receptor) {
            contexto.sendBroadcast(Intent(ACAO_VIRADA_DO_DIA))
            ShadowLooper.idleMainLooper()
        }

        assertTrue(alarmes().isEmpty())
    }

    /** O primeiro widget agenda e a saída do último cancela. */
    @Test fun onEnabledAgendaEOnDisabledCancela() {
        val receptor = receptorEm(Instant.parse("2026-07-20T15:00:00Z"))

        receptor.onEnabled(contexto)
        assertEquals(1, alarmes().size)

        receptor.onDisabled(contexto)
        assertTrue(alarmes().isEmpty())
    }

    private fun receptorEm(agora: Instant): SoftSpendHojeReceiver =
        SoftSpendHojeReceiver(agora = { agora }, fuso = { novaYork })

    /**
     * Manda o broadcast de verdade pelo Robolectric (não chama `onUpdate` na
     * mão): assim o `goAsync` do Glance recebe o `PendingResult` que o Android
     * daria no aparelho.
     */
    private fun mandarUpdateDoWidget(receptor: SoftSpendHojeReceiver) = comReceptorRegistrado(receptor) {
        contexto.sendBroadcast(
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(1)),
        )
        ShadowLooper.idleMainLooper()
    }

    private fun mandarAcaoDaVirada(receptor: SoftSpendHojeReceiver) = comReceptorRegistrado(receptor) {
        contexto.sendBroadcast(Intent(contexto, SoftSpendHojeReceiver::class.java).setAction(ACAO_VIRADA_DO_DIA))
        ShadowLooper.idleMainLooper()
    }

    private fun comReceptorRegistrado(receptor: SoftSpendHojeReceiver, bloco: () -> Unit) {
        val filtro = IntentFilter().apply {
            addAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            addAction(ACAO_VIRADA_DO_DIA)
        }
        // O envio precisa cair só neste receptor (com o relógio fixo): outro
        // SoftSpendHojeReceiver registrado no Application agendaria o mesmo PendingIntent.
        shadowOf(contexto as Application).clearRegisteredReceivers()
        ContextCompat.registerReceiver(contexto, receptor, filtro, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            bloco()
        } finally {
            contexto.unregisterReceiver(receptor)
            shadowOf(contexto as Application).clearRegisteredReceivers()
        }
    }

    private fun alarmes() = shadowOf(contexto.getSystemService(AlarmManager::class.java)).scheduledAlarms

    // O Shadow ainda expõe a operação só pelo campo (não há `getOperation`).
    @Suppress("DEPRECATION")
    private fun operacaoPendente(alarme: ShadowAlarmManager.ScheduledAlarm) = alarme.operation
}
