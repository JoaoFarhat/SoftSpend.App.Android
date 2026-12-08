package br.com.softspend.app.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import br.com.softspend.app.R
import br.com.softspend.app.scenes.RegistrarGastoActivity

/**
 * O bloco "Registrar gasto" das Configurações rápidas (fase 6b,
 * docs/open-finance-e-atalhos-android.md §4.5). É um botão, não um
 * interruptor: fica sempre em [Tile.STATE_INACTIVE]. Não lê banco, token nem
 * nada do usuário — só abre a [RegistrarGastoActivity].
 */
class RegistrarGastoTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { bloco ->
            bloco.state = Tile.STATE_INACTIVE
            bloco.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        tocarNoBloco(this, portaDoTileService(this))
    }
}

/** O que o toque no bloco usa do `TileService` (o teste troca por um falso). */
internal interface PortaDoBloco {
    /** `unlockAndRun`: com a tela travada, pede o desbloqueio antes de [acao]. */
    fun desbloquearEExecutar(acao: () -> Unit)

    /** `startActivityAndCollapse(PendingIntent)` — API 34 em diante. */
    fun abrirComPendingIntent(pendingIntent: PendingIntent)

    /** `startActivityAndCollapse(Intent)` — API 26 a 33. */
    fun abrirComIntent(intent: Intent)
}

/**
 * O toque no bloco: desbloqueia (nunca abre o formulário por cima da tela
 * travada) e abre a [RegistrarGastoActivity] fechando o painel.
 *
 * Fonte (lida em 07/12/2026): developer.android.com/reference/android/service/quicksettings/TileService —
 * "startActivityAndCollapse(Intent): This method was deprecated in API level 34.
 * For versions UPSIDE_DOWN_CAKE and up, use startActivityAndCollapse(PendingIntent)
 * instead" (este app é `targetSdk` 36: da 34 em diante só a versão com `PendingIntent`).
 * `unlockAndRun`: "Prompts the user to unlock the device before executing the
 * Runnable" (não roda se a pessoa cancelar).
 */
internal fun tocarNoBloco(contexto: Context, porta: PortaDoBloco, sdk: Int = Build.VERSION.SDK_INT) {
    porta.desbloquearEExecutar {
        val intent = Intent(contexto, RegistrarGastoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            porta.abrirComPendingIntent(
                PendingIntent.getActivity(
                    contexto,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            porta.abrirComIntent(intent)
        }
    }
}

/**
 * Sugere o bloco nas Configurações rápidas (Android 13+, `requestAddTileService`):
 * o sistema pergunta à pessoa; o app não consegue colocá-lo sozinho. [aoResponder]
 * recebe `true` quando o bloco ficou (ou já estava) no painel.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun sugerirBlocoNasConfiguracoesRapidas(contexto: Context, aoResponder: (Boolean) -> Unit) {
    val gerenciador = contexto.getSystemService(StatusBarManager::class.java) ?: return
    gerenciador.requestAddTileService(
        ComponentName(contexto, RegistrarGastoTile::class.java),
        contexto.getString(R.string.registrar_gasto),
        Icon.createWithResource(contexto, R.drawable.ic_registrar_gasto),
        contexto.mainExecutor,
    ) { resultado ->
        aoResponder(
            resultado == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                resultado == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED,
        )
    }
}

private fun portaDoTileService(servico: TileService): PortaDoBloco = object : PortaDoBloco {
    override fun desbloquearEExecutar(acao: () -> Unit) = servico.unlockAndRun { acao() }

    @SuppressLint("NewApi")
    override fun abrirComPendingIntent(pendingIntent: PendingIntent) =
        servico.startActivityAndCollapse(pendingIntent)

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun abrirComIntent(intent: Intent) = servico.startActivityAndCollapse(intent)
}
