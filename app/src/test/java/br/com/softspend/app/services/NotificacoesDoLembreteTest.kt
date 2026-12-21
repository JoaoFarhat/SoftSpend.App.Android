package br.com.softspend.app.services

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import br.com.softspend.app.app.LembreteFimDoDiaReceiver
import java.time.Instant
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A notificação de verdade do lembrete de fim do dia (`NotificacoesDoAparelho`):
 * canal próprio, versão pública sem a cidade e o cancelamento que tira só os
 * lembretes — o aviso de diária fica na bandeja.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class NotificacoesDoLembreteTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sistema = app.getSystemService(NotificationManager::class.java)
    private val notificacoes = NotificacoesDoAparelho(app)

    @Before fun preparar() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificacoes.criarCanal()
        sistema.cancelAll()
    }

    @Test fun lembreteSaiNoCanalProprioSemACidadeNaTelaTravada() {
        notificacoes.notificarLembrete("lembrete-v-2026-07-21", "Você não lançou nada hoje em Cuiabá", "Lance agora.")

        val ativa = sistema.activeNotifications.single()
        assertEquals(NotificacoesDoAparelho.ETIQUETA_LEMBRETE, ativa.tag)
        assertEquals("lembrete-v-2026-07-21".hashCode(), ativa.id)
        val n = ativa.notification
        assertEquals(NotificacoesDoAparelho.CANAL_LEMBRETE, n.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        val publica = n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals("Você não lançou nada hoje", publica)
        assertFalse(publica.contains("Cuiabá"))
        assertTrue(n.contentIntent != null)
    }

    @Test fun oMesmoLembreteNaoDuplica() {
        notificacoes.notificarLembrete("lembrete-v-2026-07-21", "t", "c")
        notificacoes.notificarLembrete("lembrete-v-2026-07-21", "t", "c")

        assertEquals(1, sistema.activeNotifications.size)
    }

    @Test fun cancelarLembretesNuncaTiraOAvisoDeDiaria() {
        notificacoes.notificar("80-v-2026-07-21", ConteudoAviso("Você usou 80% da diária de hoje", "Ainda dá."))
        notificacoes.notificarLembrete("lembrete-v-2026-07-21", "t", "c")
        assertEquals(2, sistema.activeNotifications.size)

        notificacoes.cancelarLembretes()

        val restantes = sistema.activeNotifications
        assertEquals(1, restantes.size)
        assertEquals(NotificacoesDoAparelho.CANAL, restantes.single().notification.channelId)
    }

    @Test fun permitidaConfereOCanalPedido() {
        assertTrue(notificacoes.permitida(NotificacoesDoAparelho.CANAL_LEMBRETE))

        // A pessoa desligou só o canal do lembrete nas configurações.
        val canal = sistema.getNotificationChannel(NotificacoesDoAparelho.CANAL_LEMBRETE)
        canal.importance = NotificationManager.IMPORTANCE_NONE
        sistema.createNotificationChannel(canal)

        assertFalse(notificacoes.permitida(NotificacoesDoAparelho.CANAL_LEMBRETE))
        assertTrue(notificacoes.permitida())
    }

    /** O alarme real: um só, `RTC` (inexato, sem acordar o celular), imutável e explícito para o receiver. */
    @Test fun agendadorDeixaUmAlarmeRtcSoEImutavel() {
        val alarmes = shadowOf(app.getSystemService(AlarmManager::class.java))
        val agendador = AgendadorDoAparelho(app, notificacoes)
        val noite = Instant.parse("2026-07-21T23:00:00Z")

        agendador.agendar(noite, "lembrete-v-2026-07-21")
        agendador.agendar(noite, "lembrete-v-2026-07-21")
        agendador.agendar(noite.plusSeconds(86_400), "lembrete-v-2026-07-22")

        val alarme = alarmes.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC, alarme.getType())
        assertEquals(noite.plusSeconds(86_400).toEpochMilli(), alarme.getTriggerAtMs())
        @Suppress("DEPRECATION")
        val pendente = shadowOf(alarme.operation)
        assertTrue(pendente.isBroadcast)
        assertTrue(pendente.isImmutable)
        assertEquals(LembreteFimDoDiaReceiver.ACAO, pendente.savedIntent.action)
        assertEquals(ComponentName(app, LembreteFimDoDiaReceiver::class.java), pendente.savedIntent.component)
        assertEquals("lembrete-v-2026-07-22", pendente.savedIntent.getStringExtra(LembreteFimDoDiaReceiver.EXTRA_ID))

        agendador.cancelar()
        assertTrue(alarmes.scheduledAlarms.isEmpty())
    }

    @Test fun agendadorUsaOCanalDoLembrete() {
        val agendador = AgendadorDoAparelho(app, notificacoes)
        assertTrue(agendador.permitida())

        agendador.notificar("lembrete-v-2026-07-22", "t", "c")
        notificacoes.notificar("passou-v-2026-07-22", ConteudoAviso("Passou", "x"))
        agendador.cancelarNotificacoes()

        assertEquals(listOf(NotificacoesDoAparelho.CANAL), sistema.activeNotifications.map { it.notification.channelId })
    }
}
