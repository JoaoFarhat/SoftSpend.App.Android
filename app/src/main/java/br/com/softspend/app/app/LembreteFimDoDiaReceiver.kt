package br.com.softspend.app.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.TimeZone
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * O disparo do alarme do lembrete de fim do dia (`AgendadorDoAparelho`). Não
 * exportado: só o `PendingIntent` explícito do próprio app e os broadcasts do
 * sistema chegam aqui. Relê o banco e confere tudo de novo antes de notificar
 * (`LembreteFimDoDiaApp.aoDisparar`), depois agenda o próximo.
 *
 * Também ouve `ACTION_TIMEZONE_CHANGED` e `ACTION_TIME_CHANGED`: a hora local
 * das 20h mudou (ou a data virou pela mudança manual do relógio), então o
 * alarme é replanejado relendo o banco, pelo mesmo `replanejarAgora` da
 * abertura do app. Na troca de fuso, o cache do processo é limpo antes.
 */
class LembreteFimDoDiaReceiver(
    private val disparar: suspend (Context, String) -> Unit,
    private val replanejar: suspend (Context) -> Unit,
    private val limparFuso: () -> Unit,
) : BroadcastReceiver() {
    constructor() : this(
        disparar = { contexto, id ->
            (contexto.applicationContext as? SoftSpendApp)?.let { app ->
                app.lembreteFimDoDia.aoDisparar(id)
            }
        },
        replanejar = { contexto ->
            (contexto.applicationContext as? SoftSpendApp)?.let { app ->
                app.lembreteFimDoDia.replanejarAgora()
            }
        },
        limparFuso = { TimeZone.setDefault(null) },
    )

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACAO -> {
                val id = intent.getStringExtra(EXTRA_ID) ?: return
                emSegundoPlano(goAsync(), "disparo do lembrete") {
                    disparar(context.applicationContext, id)
                }
            }
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                // Mesmo cache do `RelogioDoDia` e do `SoftSpendHojeReceiver`: sem
                // limpar, o replanejamento poderia ler o fuso antigo do processo.
                if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) limparFuso()
                emSegundoPlano(goAsync(), "replanejamento do lembrete") {
                    replanejar(context.applicationContext)
                }
            }
            else -> return
        }
    }

    private fun emSegundoPlano(
        resultado: BroadcastReceiver.PendingResult,
        passo: String,
        trabalho: suspend () -> Unit,
    ) {
        escopo.launch {
            try {
                trabalho()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Só o tipo do erro: nada de cidade, viagem ou gasto no log.
                Log.w(TAG, "$passo falhou (${e::class.simpleName})")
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
