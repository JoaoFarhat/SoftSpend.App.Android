package br.com.softspend.app.services

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O "hoje" sem fuso guardado (docs/fuso-horario.md §4.2): o [RelogioDoDia] lê
 * o fuso a cada [RelogioDoDia.atualizar], então a troca de fuso muda o dia.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class RelogioDoDiaTest {
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val paris = ZoneId.of("Europe/Paris")
    private val honolulu = ZoneId.of("Pacific/Honolulu")

    private fun relogioEm(instante: String): Clock = Clock.fixed(Instant.parse(instante), ZoneOffset.UTC)

    /** 21/07 01:30Z: dia 20 em São Paulo, 21 em Paris; antes da correção ficava 20 nos dois. */
    @Test fun trocarOFusoMudaOHoje() {
        var fuso = saoPaulo
        val relogio = RelogioDoDia(relogioEm("2026-07-21T01:30:00Z")) { fuso }
        assertEquals(LocalDate.of(2026, 7, 20), relogio.hoje.value)

        fuso = paris
        relogio.atualizar()
        assertEquals(LocalDate.of(2026, 7, 21), relogio.hoje.value)

        fuso = saoPaulo
        relogio.atualizar()
        assertEquals(LocalDate.of(2026, 7, 20), relogio.hoje.value)
    }

    /** O fuso é lido na criação e de novo em cada `atualizar()`, nunca guardado. */
    @Test fun oFusoELidoACadaAtualizar() {
        var leituras = 0
        val relogio = RelogioDoDia(relogioEm("2026-07-21T12:00:00Z")) {
            leituras++
            saoPaulo
        }
        assertEquals(1, leituras)
        relogio.atualizar()
        relogio.atualizar()
        assertEquals(3, leituras)
    }

    /** São Paulo → Honolulu às 12:00Z: a data continua 21/07 e o fluxo não emite de novo. */
    @Test fun trocaDeFusoSemMudarADataNaoEmiteRepetido() = runTest(UnconfinedTestDispatcher()) {
        var fuso = saoPaulo
        val relogio = RelogioDoDia(relogioEm("2026-07-21T12:00:00Z")) { fuso }
        val emitidos = mutableListOf<LocalDate>()
        val coleta = launch { relogio.hoje.collect { emitidos += it } }

        fuso = honolulu
        relogio.atualizar()

        assertEquals(listOf(LocalDate.of(2026, 7, 21)), emitidos)
        coleta.cancel()
    }

    /** Sem emitir data nova, o broadcast de fuso ainda avisa quem replaneja a hora local (o lembrete). */
    @Test fun broadcastDeFusoChamaReplanejamentoMesmoSemMudarAData() {
        val contexto = ApplicationProvider.getApplicationContext<android.content.Context>()
        val original = TimeZone.getDefault()
        var chamadas = 0
        val relogio = RelogioDoDia(
            relogioEm("2026-07-21T12:00:00Z"),
            fuso = { saoPaulo },
            aoTrocarFuso = { chamadas++ },
        )
        val receiver = relogio.registrar(contexto)
        try {
            receiver.onReceive(contexto, Intent(Intent.ACTION_TIMEZONE_CHANGED))
            assertEquals(1, chamadas)

            receiver.onReceive(contexto, Intent(Intent.ACTION_TIME_CHANGED))
            assertEquals(1, chamadas)
        } finally {
            contexto.unregisterReceiver(receiver)
            TimeZone.setDefault(original)
        }
    }
}
