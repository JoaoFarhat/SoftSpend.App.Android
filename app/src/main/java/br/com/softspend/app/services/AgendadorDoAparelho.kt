package br.com.softspend.app.services

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import br.com.softspend.app.app.LembreteFimDoDiaReceiver
import java.time.Instant

/**
 * O [AgendadorDeLembretes] do aparelho: UM alarme inexato
 * (`AlarmManager.set` com `RTC`, como a virada do widget em
 * `widget/ViradaDoDiaDoWidget.kt`) — sem `_WAKEUP`, sem alarme exato e sem
 * permissão nova. O `PendingIntent` é imutável, explícito (para o
 * [LembreteFimDoDiaReceiver], não exportado) e tem `requestCode` próprio:
 * agendar de novo substitui o anterior, então nunca há dois.
 */
class AgendadorDoAparelho(
    contexto: Context,
    private val notificacoes: NotificacoesDoAparelho,
) : AgendadorDeLembretes {
    private val contexto = contexto.applicationContext

    override fun agendar(instante: Instant, id: String) {
        val alarmes = contexto.getSystemService(AlarmManager::class.java) ?: return
        alarmes.set(AlarmManager.RTC, instante.toEpochMilli(), pendente(id))
    }

    override fun cancelar() {
        val alarmes = contexto.getSystemService(AlarmManager::class.java) ?: return
        val pendente = pendente(null)
        alarmes.cancel(pendente)
        pendente.cancel()
    }

    override fun notificar(id: String, titulo: String, corpo: String) =
        notificacoes.notificarLembrete(id, titulo, corpo)

    override fun cancelarNotificacoes() = notificacoes.cancelarLembretes()

    override fun permitida(): Boolean = notificacoes.permitida(NotificacoesDoAparelho.CANAL_LEMBRETE)

    /**
     * Sempre a mesma identidade (componente, ação e `requestCode`; os extras
     * não contam): agendar substitui e cancelar acha o mesmo. O id do lembrete
     * vai no extra (só a viagem e a data, sem cidade).
     */
    private fun pendente(id: String?): PendingIntent {
        val intent = Intent(contexto, LembreteFimDoDiaReceiver::class.java)
            .setAction(LembreteFimDoDiaReceiver.ACAO)
        if (id != null) intent.putExtra(LembreteFimDoDiaReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            contexto,
            PEDIDO_LEMBRETE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        /** O `requestCode` do alarme do lembrete (o da virada do widget é 0, em outro receiver). */
        const val PEDIDO_LEMBRETE = 1
    }
}
