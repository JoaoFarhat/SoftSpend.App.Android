package br.com.softspend.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * O receptor do widget "hoje" (§3.4 de docs/paridade-android.md). Além do
 * `APPWIDGET_UPDATE` (o `updatePeriodMillis` de 30 min e a inclusão na tela
 * inicial), escuta a virada do dia e a troca de hora/fuso, para o widget
 * mostrar o dia novo sem esperar o próximo ciclo. O resumo não é regravado:
 * o widget recalcula a situação na hora de desenhar.
 *
 * O Android entrega `TIME_SET` e `TIMEZONE_CHANGED` a receptores do manifesto
 * (estão na lista de exceções das transmissões implícitas desde a API 26);
 * o `DATE_CHANGED` não está nessa lista — quando ele não chega, vale o
 * `updatePeriodMillis` (até 30 min de atraso na virada à meia-noite).
 */
class SoftSpendHojeReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SoftSpendHojeWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // Sessão ainda aberta só recompõe: o sinal faz ela reler o relógio.
        SinalDoWidget.mudou()
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val acao = intent.action ?: return
        if (acao !in ACOES_DE_RELOGIO) return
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
