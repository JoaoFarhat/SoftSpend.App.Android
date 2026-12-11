package br.com.softspend.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * O `NetworkMonitor.swift` do iOS (`NWPathMonitor`): conectividade consultada
 * antes de chamar a rede (sem ela o `SyncManager.sync` sai cedo, sem pedido) e
 * observada para o gatilho "a rede voltou" (docs/sync-android.md §5).
 *
 * [conectado] publica o estado da rede padrão (`NET_CAPABILITY_INTERNET` sem
 * `NET_CAPABILITY_CAPTIVE_PORTAL` — o `.satisfied` do `NWPathMonitor`); quem
 * observa (o `SyncManager`) dispara o sync forçado só na borda desconectado →
 * conectado.
 */
class MonitorDeRede(contexto: Context) {
    private val conectividade = contexto.getSystemService(ConnectivityManager::class.java)
    private val _conectado = MutableStateFlow(lerConectado())

    /** O `$isConnected` do iOS: cada mudança da rede padrão. */
    val conectado: StateFlow<Boolean> = _conectado.asStateFlow()

    /** O `isConnected` do iOS: o último estado publicado. */
    val isConnected: Boolean get() = _conectado.value

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = atualizar(conectividade.getNetworkCapabilities(network))

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = atualizar(caps)

        override fun onLost(network: Network) {
            _conectado.value = false
        }

        override fun onUnavailable() {
            _conectado.value = false
        }
    }

    init {
        conectividade.registerDefaultNetworkCallback(callback)
    }

    /** O `monitor.cancel()` do `deinit` do iOS. */
    fun parar() = conectividade.unregisterNetworkCallback(callback)

    private fun lerConectado(): Boolean =
        internetUsavel(conectividade.getNetworkCapabilities(conectividade.activeNetwork))

    private fun atualizar(caps: NetworkCapabilities?) {
        _conectado.value = caps?.let(::internetUsavel) ?: lerConectado()
    }
}

/**
 * Internet de fato utilizável: o Android anuncia `NET_CAPABILITY_INTERNET` já
 * no Wi-Fi de hotel ou aeroporto que ainda pede login, marcando essa rede com
 * `NET_CAPABILITY_CAPTIVE_PORTAL`. Nada de exigir `NET_CAPABILITY_VALIDATED`:
 * em algumas redes a validação falha com a internet funcionando.
 */
internal fun internetUsavel(caps: NetworkCapabilities?): Boolean =
    caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
