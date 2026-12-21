package br.com.softspend.app.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * O disparo do alarme do lembrete de fim do dia (`AgendadorDoAparelho`). Não
 * exportado: só o `PendingIntent` explícito do próprio app chega aqui. Relê o
 * banco e confere tudo de novo antes de notificar (`LembreteFimDoDiaApp.aoDisparar`),
 * depois agenda o próximo.
 */
class LembreteFimDoDiaReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACAO) return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val app = context.applicationContext as? SoftSpendApp ?: return
        val resultado = goAsync()
        escopo.launch {
            try {
                app.lembreteFimDoDia.aoDisparar(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Só o tipo do erro: nada de cidade, viagem ou gasto no log.
                Log.w(TAG, "disparo do lembrete falhou (${e::class.simpleName})")
            } finally {
                resultado.finish()
            }
        }
    }

    companion object {
        const val ACAO = "br.com.softspend.app.LEMBRETE_FIM_DO_DIA"
        const val EXTRA_ID = "id"
        private const val TAG = "LembreteFimDoDia"
        private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
