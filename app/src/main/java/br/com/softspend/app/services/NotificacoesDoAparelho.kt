package br.com.softspend.app.services

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import br.com.softspend.app.R
import br.com.softspend.app.app.MainActivity

/**
 * A notificação dos avisos de diária no Android (docs/open-finance-e-atalhos-android.md §3.3):
 * canal `avisos_diaria`, conteúdo escondido na tela travada, toque abre o app.
 *
 * O pedido da permissão (Android 13+) não sai daqui: a `MainActivity` liga o
 * [pedidor] enquanto existe ([ligarPedido]/[desligarPedido]).
 */
class NotificacoesDoAparelho(contexto: Context) : NotificadorDeAvisos, PermissaoDeNotificacao {
    private val contexto = contexto.applicationContext
    private val gerente = NotificationManagerCompat.from(this.contexto)

    @Volatile private var pedidor: (suspend () -> Boolean)? = null

    override val versaoSdk: Int get() = Build.VERSION.SDK_INT

    /**
     * Chamado no `SoftSpendApp.onCreate`: sem canal, a notificação não aparece
     * (API 26+). Cria o dos avisos de diária e o do lembrete de fim do dia.
     */
    fun criarCanal() {
        val sistema = contexto.getSystemService(NotificationManager::class.java) ?: return
        sistema.createNotificationChannel(
            NotificationChannel(CANAL, NOME_CANAL, NotificationManager.IMPORTANCE_DEFAULT),
        )
        sistema.createNotificationChannel(
            NotificationChannel(CANAL_LEMBRETE, NOME_CANAL_LEMBRETE, NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /** As notificações do app e o canal dos avisos de diária estão ligados. */
    override fun permitida(): Boolean = permitida(CANAL)

    /** As notificações do app e o [canal] estão ligados (o canal que a pessoa desligou não conta). */
    fun permitida(canal: String): Boolean {
        if (!gerente.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(contexto, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val doCanal = gerente.getNotificationChannel(canal)
        return doCanal == null || doCanal.importance != NotificationManager.IMPORTANCE_NONE
    }

    override suspend fun pedir(): Boolean? = pedidor?.invoke()

    fun ligarPedido(novo: suspend () -> Boolean) {
        pedidor = novo
    }

    /** Só desliga se ainda é o mesmo (uma `Activity` nova pode ter ligado o dela). */
    fun desligarPedido(antigo: suspend () -> Boolean) {
        if (pedidor === antigo) pedidor = null
    }

    @SuppressLint("MissingPermission") // conferida logo acima, em `permitida()`
    override fun notificar(chave: String, conteudo: ConteudoAviso) {
        if (!permitida()) return
        val abrir = PendingIntent.getActivity(
            contexto,
            0,
            Intent(contexto, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Tela travada: o valor gasto é dado financeiro; aparece só o aviso genérico.
        val publica = NotificationCompat.Builder(contexto, CANAL)
            .setSmallIcon(R.drawable.ic_aviso_diaria)
            .setContentTitle(TITULO_PUBLICO)
            .build()
        val notificacao = NotificationCompat.Builder(contexto, CANAL)
            .setSmallIcon(R.drawable.ic_aviso_diaria)
            .setContentTitle(conteudo.titulo)
            .setContentText(conteudo.corpo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(conteudo.corpo))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publica)
            .setAutoCancel(true)
            .setContentIntent(abrir)
            .build()
        try {
            gerente.notify(chave.hashCode(), notificacao)
        } catch (e: SecurityException) {
            // A permissão caiu entre a conferência e o envio. Nada de texto do aviso no log.
            Log.w(TAG, "aviso de diária não saiu (permissão)")
        }
    }

    /**
     * O lembrete de fim do dia (`LembreteFimDoDiaApp`): canal próprio, conteúdo
     * escondido na tela travada (a versão pública não tem a cidade), toque abre
     * o app. Sem valor em dinheiro. A etiqueta [ETIQUETA_LEMBRETE] separa estas
     * das dos avisos de diária na hora de cancelar.
     */
    @SuppressLint("MissingPermission") // conferida logo abaixo, em `permitida(CANAL_LEMBRETE)`
    fun notificarLembrete(id: String, titulo: String, corpo: String) {
        if (!permitida(CANAL_LEMBRETE)) return
        val abrir = PendingIntent.getActivity(
            contexto,
            PEDIDO_ABRIR_LEMBRETE,
            Intent(contexto, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val publica = NotificationCompat.Builder(contexto, CANAL_LEMBRETE)
            .setSmallIcon(R.drawable.ic_aviso_diaria)
            .setContentTitle(TITULO_PUBLICO_LEMBRETE)
            .build()
        val notificacao = NotificationCompat.Builder(contexto, CANAL_LEMBRETE)
            .setSmallIcon(R.drawable.ic_aviso_diaria)
            .setContentTitle(titulo)
            .setContentText(corpo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(corpo))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publica)
            .setAutoCancel(true)
            .setContentIntent(abrir)
            .build()
        try {
            gerente.notify(ETIQUETA_LEMBRETE, id.hashCode(), notificacao)
        } catch (e: SecurityException) {
            // Nada de cidade nem texto do lembrete no log.
            Log.w(TAG_LEMBRETE, "lembrete não saiu (permissão)")
        }
    }

    /** Tira da bandeja só os lembretes de fim do dia; os avisos de diária ficam. */
    fun cancelarLembretes() {
        val sistema = contexto.getSystemService(NotificationManager::class.java) ?: return
        sistema.activeNotifications
            .filter { it.tag == ETIQUETA_LEMBRETE || it.notification.channelId == CANAL_LEMBRETE }
            .forEach { gerente.cancel(it.tag, it.id) }
    }

    /** Sair e apagar conta: nenhum valor de gasto fica na bandeja de quem saiu. */
    fun cancelarTodas() {
        gerente.cancelAll()
    }

    companion object {
        const val CANAL = "avisos_diaria"
        const val NOME_CANAL = "Avisos de diária"
        const val TITULO_PUBLICO = ConteudoAviso.TITULO_SEM_VALORES
        private const val TAG = "AvisosDeDiaria"

        /** O canal do lembrete de fim do dia (`LembreteFimDoDiaApp`). */
        const val CANAL_LEMBRETE = "lembrete_fim_do_dia"
        const val NOME_CANAL_LEMBRETE = "Lembrete de fim do dia"

        /** A tela travada mostra só isto (sem a cidade). */
        const val TITULO_PUBLICO_LEMBRETE = "Você não lançou nada hoje"

        /** A etiqueta das notificações do lembrete (o id é o `hashCode` do id do lembrete). */
        const val ETIQUETA_LEMBRETE = "lembrete_fim_do_dia"

        private const val PEDIDO_ABRIR_LEMBRETE = 1
        private const val TAG_LEMBRETE = "LembreteFimDoDia"

        /** "Abrir configurações" do Perfil: as notificações deste app nas configurações do Android. */
        fun intentConfiguracoes(contexto: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, contexto.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
