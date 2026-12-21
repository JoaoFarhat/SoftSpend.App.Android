package br.com.softspend.app.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * O receiver do lembrete respondendo às três entradas: o alarme e as duas
 * ações de relógio/fuso. As lambdas injetadas ficam no lugar do
 * `LembreteFimDoDiaApp` de verdade; a ordem "limpa o cache → replaneja" é o
 * que importa na troca de fuso.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class LembreteFimDoDiaReceiverTest {
    private val contexto: Context = ApplicationProvider.getApplicationContext()

    private class Bancada {
        val eventos = CopyOnWriteArrayList<String>()
        val concluido = CompletableDeferred<Unit>()
        val receiver = LembreteFimDoDiaReceiver(
            disparar = { _, id ->
                eventos += "disparar:$id"
                concluido.complete(Unit)
            },
            replanejar = {
                eventos += "replanejar"
                concluido.complete(Unit)
            },
            limparFuso = { eventos += "limpar" },
        )
    }

    /** Manda o broadcast de verdade: o `goAsync` recebe o `PendingResult`, como no aparelho. */
    private fun mandar(receiver: LembreteFimDoDiaReceiver, intent: Intent) {
        val filtro = IntentFilter().apply {
            addAction(LembreteFimDoDiaReceiver.ACAO)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        shadowOf(contexto as Application).clearRegisteredReceivers()
        ContextCompat.registerReceiver(contexto, receiver, filtro, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            contexto.sendBroadcast(intent)
            ShadowLooper.idleMainLooper()
        } finally {
            contexto.unregisterReceiver(receiver)
            shadowOf(contexto as Application).clearRegisteredReceivers()
        }
    }

    @Test fun acaoDoAlarmeDisparaSemReplanejarDireto() = runBlocking {
        val b = Bancada()

        mandar(
            b.receiver,
            Intent(LembreteFimDoDiaReceiver.ACAO).putExtra(LembreteFimDoDiaReceiver.EXTRA_ID, "lembrete-v-2026-07-21"),
        )
        withTimeout(1_000) { b.concluido.await() }

        assertEquals(listOf("disparar:lembrete-v-2026-07-21"), b.eventos)
    }

    @Test fun trocaDeFusoLimpaCacheAntesDeReplanejar() = runBlocking {
        val b = Bancada()

        mandar(b.receiver, Intent(Intent.ACTION_TIMEZONE_CHANGED))
        withTimeout(1_000) { b.concluido.await() }

        assertEquals(listOf("limpar", "replanejar"), b.eventos)
    }

    @Test fun mudancaDeHoraReplanejaSemLimparFuso() = runBlocking {
        val b = Bancada()

        mandar(b.receiver, Intent(Intent.ACTION_TIME_CHANGED))
        withTimeout(1_000) { b.concluido.await() }

        assertEquals(listOf("replanejar"), b.eventos)
        assertFalse("limpar" in b.eventos)
    }
}
