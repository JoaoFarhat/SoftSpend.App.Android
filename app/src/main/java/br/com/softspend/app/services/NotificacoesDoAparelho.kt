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

    /** Chamado no `SoftSpendApp.onCreate`: sem canal, a notificação não aparece (API 26+). */
    fun criarCanal() {
        val canal = NotificationChannel(CANAL, NOME_CANAL, NotificationManager.IMPORTANCE_DEFAULT)
        contexto.getSystemService(NotificationManager::class.java)?.createNotificationChannel(canal)
    }

    override fun permitida(): Boolean {
        if (!gerente.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(contexto, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val canal = gerente.getNotificationChannel(CANAL)
        return canal == null || canal.importance != NotificationManager.IMPORTANCE_NONE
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

    /** Sair e apagar conta: nenhum valor de gasto fica na bandeja de quem saiu. */
    fun cancelarTodas() {
        gerente.cancelAll()
    }

    companion object {
        const val CANAL = "avisos_diaria"
        const val NOME_CANAL = "Avisos de diária"
        const val TITULO_PUBLICO = ConteudoAviso.TITULO_SEM_VALORES
        private const val TAG = "AvisosDeDiaria"

        /** "Abrir configurações" do Perfil: as notificações deste app nas configurações do Android. */
        fun intentConfiguracoes(contexto: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, contexto.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
