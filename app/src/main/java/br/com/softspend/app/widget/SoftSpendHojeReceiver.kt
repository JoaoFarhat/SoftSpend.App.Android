package br.com.softspend.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import br.com.softspend.app.services.fusoDoCelular
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * O receptor do widget "hoje" (§3.4 de docs/paridade-android.md). Além do
 * `APPWIDGET_UPDATE` (o `updatePeriodMillis` de 30 min e a inclusão na tela
 * inicial), um alarme inexato logo depois da meia-noite redesenha no dia novo
 * sem depender do ciclo de 30 min (que o Android atrasa com o celular parado).
 * O resumo não é regravado: o widget recalcula a situação na hora de desenhar.
 *
 * O Android entrega `TIME_SET` e `TIMEZONE_CHANGED` a receptores do manifesto
 * (estão na lista de exceções das transmissões implícitas desde a API 26);
 * o `DATE_CHANGED` não está nessa lista. Por isso a virada vem do alarme de
 * [ACAO_VIRADA_DO_DIA], cujo intent explícito não precisa de filtro no
 * manifesto.
 */
class SoftSpendHojeReceiver(
    /** Relógio e fuso injetáveis nos testes; o Android usa o construtor vazio. */
    private val agora: () -> Instant,
    private val fuso: () -> ZoneId,
) : GlanceAppWidgetReceiver() {
    constructor() : this({ Instant.now() }, ::fusoDoCelular)

    override val glanceAppWidget: GlanceAppWidget = SoftSpendHojeWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        agendarVirada(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        agendarVirada(context)
        // Sessão ainda aberta só recompõe: o sinal faz ela reler o relógio.
        SinalDoWidget.mudou()
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }

    override fun onDisabled(context: Context) {
        cancelar(context.applicationContext)
        super.onDisabled(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val acao = intent.action ?: return
        // O receptor precisa ser exportado para o widget; a ação da virada só
        // vale no intent explícito do próprio alarme. Sem isto, qualquer app
        // poderia mandar a ação e causar um redesenho extra.
        if (acao == ACAO_VIRADA_DO_DIA && intent.component != ComponentName(context, SoftSpendHojeReceiver::class.java)) return
        if (acao != ACAO_VIRADA_DO_DIA && acao !in ACOES_DE_RELOGIO) return
        if (acao == Intent.ACTION_TIMEZONE_CHANGED) {
            // Mesmo cache do `RelogioDoDia`: sem limpar, o fuso velho pode
            // continuar no processo e a virada seria agendada para a hora errada.
            TimeZone.setDefault(null)
        }
        agendarVirada(context)
        val pendente = goAsync()
        escopo.launch {
            try {
                redesenharWidgets(context.applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Widget não redesenhou na troca de data: ${e::class.simpleName}")
            } finally {
                pendente.finish()
            }
        }
    }

    private fun agendarVirada(context: Context) {
        agendar(context.applicationContext, agora(), fuso())
    }

    private companion object {
        const val TAG = "SoftSpendHojeReceiver"

        val ACOES_DE_RELOGIO = setOf(
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )

        val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
