package br.com.softspend.app.services

import android.Manifest
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import br.com.softspend.app.app.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O aviso de diária de verdade no emulador (API 33+, docs/open-finance-e-atalhos-android.md §3.4):
 * a notificação aparece no canal `avisos_diaria`, com o conteúdo escondido
 * na tela travada, e o toque abre o app.
 *
 * Rodar com o emulador ligado: `./gradlew connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class NotificacoesDoAparelhoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val gerente = contexto.getSystemService(NotificationManager::class.java)
    private val notificacoes = NotificacoesDoAparelho(contexto)
    private val chave = "80-11111111-2222-3333-4444-555555555555-2025-07-21"

    @Before fun preparar() {
        assumeTrue("o pedido de permissão só existe no Android 13+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        instrumentacao.uiAutomation.grantRuntimePermission(contexto.packageName, Manifest.permission.POST_NOTIFICATIONS)
        notificacoes.criarCanal()
        gerente.cancelAll()
    }

    @After fun limpar() {
        gerente.cancelAll()
    }

    private fun aguardar(descricao: String, condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < limite) {
            if (condicao()) return
            Thread.sleep(100)
        }
        throw AssertionError("Não aconteceu em 10 s: $descricao")
    }

    /**
     * O toque na notificação: o sistema manda o `PendingIntent`. Aqui quem
     * manda é o teste, que roda sem tela à frente; no Android 14+ isso só
     * abre activity com a liberação explícita (é o que a bandeja tem).
     */
    @Suppress("DEPRECATION")
    private fun tocar(notificacao: Notification) {
        val opcoes = ActivityOptions.makeBasic().apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
        }.toBundle()
        instrumentacao.uiAutomation.adoptShellPermissionIdentity()
        try {
            notificacao.contentIntent.send(contexto, 0, null, null, null, null, opcoes)
        } finally {
            instrumentacao.uiAutomation.dropShellPermissionIdentity()
        }
    }

    private fun aviso(): Notification? =
        gerente.activeNotifications.firstOrNull { it.id == chave.hashCode() }?.notification

    @Test fun notificacaoApareceNoCanalCertoEOToqueAbreOApp() {
        assertTrue(notificacoes.permitida())

        notificacoes.notificar(
            chave,
            ConteudoAviso("Você usou 80% da diária de hoje", "Ainda dá para gastar R$ 90,00 em Cuiabá."),
        )
        aguardar("a notificação aparecer") { aviso() != null }

        val notificacao = aviso()!!
        assertEquals(NotificacoesDoAparelho.CANAL, notificacao.channelId)
        assertEquals("Você usou 80% da diária de hoje", notificacao.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        // Tela travada: só "Aviso de diária", sem valor.
        assertEquals(Notification.VISIBILITY_PRIVATE, notificacao.visibility)
        assertEquals(
            NotificacoesDoAparelho.TITULO_PUBLICO,
            notificacao.publicVersion?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertTrue(notificacao.publicVersion?.extras?.getCharSequence(Notification.EXTRA_TEXT) == null)
        assertTrue("toque fecha a notificação", notificacao.flags and Notification.FLAG_AUTO_CANCEL != 0)

        // O toque: o PendingIntent da notificação abre a MainActivity.
        assertNotNull(notificacao.contentIntent)
        tocar(notificacao)
        aguardar("a MainActivity abrir") {
            var aberta = false
            instrumentacao.runOnMainSync {
                aberta = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .any { it is MainActivity }
            }
            aberta
        }
        instrumentacao.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() }
        }
    }

    @Test fun mesmaChaveNaoDuplicaNaBandeja() {
        val conteudo = ConteudoAviso("Passou R$ 38,00 da diária", "Segunda, 21/07. Os próximos dias continuam com R$ 450.")
        notificacoes.notificar(chave, conteudo)
        notificacoes.notificar(chave, conteudo)
        aguardar("a notificação aparecer") { aviso() != null }
        assertEquals(1, gerente.activeNotifications.count { it.id == chave.hashCode() })
    }

    @Test fun cancelarTodasLimpaABandeja() {
        notificacoes.notificar(chave, ConteudoAviso("Você usou 80% da diária de hoje", "Ainda dá para gastar R$ 90,00 em Cuiabá."))
        aguardar("a notificação aparecer") { aviso() != null }

        notificacoes.cancelarTodas()
        aguardar("a bandeja esvaziar") { aviso() == null }
    }
}
