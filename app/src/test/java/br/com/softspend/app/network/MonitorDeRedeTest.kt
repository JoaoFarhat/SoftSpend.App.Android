package br.com.softspend.app.network

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/**
 * O que conta como "conectado" para o gatilho do sync: internet de verdade,
 * não a rede de hotel ou aeroporto que ainda abre uma página de login. As
 * capacidades montadas aqui não trazem `NET_CAPABILITY_VALIDATED` — ele não
 * pode ser exigido, porque há internet funcionando sem essa marca do Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitorDeRedeTest {
    private val contexto = RuntimeEnvironment.getApplication()
    private val conectividade = contexto.getSystemService(ConnectivityManager::class.java)
    private val sombraConectividade = shadowOf(conectividade)
    private var monitor: MonitorDeRede? = null

    @After fun pararMonitor() {
        monitor?.parar()
    }

    @Test fun redeComInternetPublicaConectado() {
        ligarRede(capacidades(NetworkCapabilities.NET_CAPABILITY_INTERNET))

        val monitor = novoMonitor()

        assertTrue(monitor.conectado.value)
        assertTrue(monitor.isConnected)
    }

    @Test fun redeComInternetEPortalCativoPublicaDesconectado() {
        ligarRede(
            capacidades(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            ),
        )

        val monitor = novoMonitor()

        assertFalse(monitor.conectado.value)
        assertFalse(monitor.isConnected)
    }

    /** A borda que dispara o envio: a pessoa entra na página do hotel e o portal cativo some. */
    @Test fun onCapabilitiesChangedSemPortalCativoPublicaConectado() {
        val rede = ligarRede(
            capacidades(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            ),
        )
        val monitor = novoMonitor()
        assertFalse(monitor.conectado.value)

        callbackRegistrado().onCapabilitiesChanged(
            rede,
            capacidades(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        )

        assertTrue(monitor.conectado.value)
        assertTrue(monitor.isConnected)
    }

    @Test fun onLostPublicaDesconectado() {
        val rede = ligarRede(capacidades(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        val monitor = novoMonitor()
        assertTrue(monitor.conectado.value)

        callbackRegistrado().onLost(rede)

        assertFalse(monitor.conectado.value)
        assertFalse(monitor.isConnected)
    }

    private fun novoMonitor(): MonitorDeRede = MonitorDeRede(contexto).also { monitor = it }

    private fun callbackRegistrado(): ConnectivityManager.NetworkCallback =
        sombraConectividade.networkCallbacks.single()

    /** Liga um Wi-Fi sombreado como rede padrão com as [caps] dadas. */
    private fun ligarRede(caps: NetworkCapabilities): Network {
        sombraConectividade.setActiveNetworkInfo(
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,
                0,
                true,
                true,
            ),
        )
        val rede = checkNotNull(conectividade.activeNetwork)
        sombraConectividade.setNetworkCapabilities(rede, caps)
        return rede
    }

    private fun capacidades(vararg capacidades: Int): NetworkCapabilities {
        val caps = ShadowNetworkCapabilities.newInstance()
        val sombra = shadowOf(caps)
        sombra.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        capacidades.forEach(sombra::addCapability)
        return caps
    }
}
