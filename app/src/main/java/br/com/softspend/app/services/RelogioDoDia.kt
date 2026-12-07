package br.com.softspend.app.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * O "hoje" do app (docs/telas-android.md §2.2 — o `MainView.agora` do iOS):
 * um `StateFlow<LocalDate>` que todos os ViewModels leem, nunca
 * `LocalDate.now()` solto (a virada do dia tem que atualizar a tela e os
 * testes injetam o [relogio]). Atualiza em [atualizar] — chamado no
 * `ON_RESUME` da atividade — e nos broadcasts `ACTION_DATE_CHANGED`,
 * `ACTION_TIME_CHANGED` e `ACTION_TIMEZONE_CHANGED` ([registrar]).
 */
class RelogioDoDia(
    private val relogio: Clock = Clock.systemDefaultZone(),
    private val fuso: ZoneId = ZoneId.systemDefault(),
) {
    private val _hoje = MutableStateFlow(LocalDate.now(relogio.withZone(fuso)))
    val hoje: StateFlow<LocalDate> = _hoje.asStateFlow()

    /** Relê o relógio (retomada do app, virada do dia, troca de fuso). */
    fun atualizar() {
        _hoje.value = LocalDate.now(relogio.withZone(fuso))
    }

    /** Liga os broadcasts de data/hora/fuso; devolve o receiver para desligar se precisar. */
    fun registrar(contexto: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = atualizar()
        }
        contexto.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
        )
        return receiver
    }
}
