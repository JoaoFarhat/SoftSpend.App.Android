package br.com.softspend.app.app

import android.app.Application
import android.util.Log
import br.com.softspend.app.network.MonitorDeRede
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.PastaDeRelatorios
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.SyncManager
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * O `SoftexVamoApp` do iOS: o grafo de serviços do app. O `AuthService` (que
 * monta `NetworkManager` + cofre Keystore + usuário salvo) é criado preguiçoso
 * — quem não precisa de sessão não toca no Keystore.
 */
class SoftSpendApp : Application() {
    val authService: AuthService by lazy { AuthService.doAparelho(this) }

    override fun onCreate() {
        super.onCreate()
        // Relatório que sobrou de uma exportação anterior (o app foi fechado
        // com a folha aberta): dado financeiro não fica no cache (§7.4).
        Thread { PastaDeRelatorios.apagarTodos(cacheDir) }.start()
    }

    /** O `NetworkMonitor.shared` do iOS (`NWPathMonitor` aqui vira um `ConnectivityManager.NetworkCallback`). */
    val monitorDeRede: MonitorDeRede by lazy { MonitorDeRede(this) }

    /** O `SyncManager.shared` do iOS: gatilhos e fila de pedidos do sync (fase 3c, docs/sync-android.md §5). */
    val syncManager: SyncManager by lazy {
        SyncManager(
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            estaConectado = { monitorDeRede.isConnected },
            usuarioAtual = { authService.usuarioAtual?.id },
            mudancasDeRede = monitorDeRede.conectado,
        )
    }

    /** O "hoje" do app (docs/telas-android.md §2.2): único, lido por todos os ViewModels. */
    val relogio: RelogioDoDia by lazy { RelogioDoDia() }

    /** A fábrica manual das dependências das telas (docs/telas-android.md §4). */
    val container: ContainerDoApp by lazy {
        ContainerDoApp(
            authService = authService,
            syncManager = syncManager,
            relogio = relogio,
            estaConectado = { monitorDeRede.isConnected },
            contexto = this,
        )
    }

    /**
     * O `MainView.onAppear` do iOS (docs/sync-android.md §5): abre o banco
     * (fora da thread principal), liga o `SyncEngine` — o `configure` dispara
     * o `sync(forcar = true)` da abertura quando há conexão — e limpa os
     * registros mortos.
     */
    suspend fun prepararSync() {
        val banco = container.banco()
        val api = authService.apiDeSync
        if (api == null) {
            Log.w(TAG, "prepararSync: o NetworkManager não expõe SyncApi; sync não configurado")
        } else {
            syncManager.configure(banco, api)
        }
        container.prepararRepositorio(banco)
        syncManager.limparDadosMortos(banco, Instant.now())
    }

    private companion object {
        const val TAG = "SoftSpendApp"
    }
}
