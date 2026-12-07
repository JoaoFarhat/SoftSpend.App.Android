package br.com.softspend.app.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * O manifesto final só pode pedir INTERNET e ACCESS_NETWORK_STATE (a consulta
 * de conectividade do `MonitorDeRede`, fase 3c) e fica com o backup desligado
 * (`allowBackup="false"` + regras de extração vazias).
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ManifestTest {
    @Test fun soPedeInternet() {
        val contexto = RuntimeEnvironment.getApplication()
        val pacote = contexto.packageManager.getPackageInfo(
            contexto.packageName, PackageManager.GET_PERMISSIONS,
        )

        // O merge de manifesto do AGP injeta a permissão de assinatura
        // `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` em todo
        // app; ela não é um pedido real de permissão e entra de fora da conta.
        val pedidas = (pacote.requestedPermissions ?: emptyArray())
            .filterNot { it.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") }
            .toSet()

        assertEquals(
            setOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"),
            pedidas,
        )
    }

    @Test fun backupDesligado() {
        val flags = RuntimeEnvironment.getApplication().applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
}
