package br.com.softspend.app.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * O manifesto final só pode pedir INTERNET, ACCESS_NETWORK_STATE (a consulta
 * de conectividade do `MonitorDeRede`, fase 3c) e POST_NOTIFICATIONS (o aviso
 * de diária, fase 6a) e fica com o backup desligado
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

        // POST_NOTIFICATIONS: o aviso de diária (fase 6a). Nenhuma outra entra.
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.POST_NOTIFICATIONS",
            ),
            pedidas,
        )
    }

    /** O canal dos avisos é criado na abertura do app (sem canal, a notificação não aparece). */
    @Test fun canalDosAvisosCriadoNaAbertura() {
        val contexto = RuntimeEnvironment.getApplication()
        val canal = contexto.getSystemService(android.app.NotificationManager::class.java)
            .getNotificationChannel(br.com.softspend.app.services.NotificacoesDoAparelho.CANAL)
        assertEquals("Avisos de diária", canal.name.toString())
        assertEquals(android.app.NotificationManager.IMPORTANCE_DEFAULT, canal.importance)
    }

    @Test fun backupDesligado() {
        val flags = RuntimeEnvironment.getApplication().applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    /**
     * O `FileProvider` do relatório (fase 4e, docs/telas-android.md §7.4):
     * não exportado, com a leitura liberada só por pedido, na autoridade
     * `${applicationId}.arquivos`. Não é permissão: o [soPedeInternet] continua.
     */
    @Test fun fileProviderDoRelatorioNaoExportado() {
        val contexto = RuntimeEnvironment.getApplication()
        val provedores = contexto.packageManager
            .getPackageInfo(contexto.packageName, PackageManager.GET_PROVIDERS)
            .providers
            .orEmpty()
            .filter { it.name == "androidx.core.content.FileProvider" }

        assertEquals(1, provedores.size)
        val provedor = provedores.single()
        assertEquals("${contexto.packageName}.arquivos", provedor.authority)
        assertFalse(provedor.exported)
        assertTrue(provedor.grantUriPermissions)
    }

    /** O que o `FileProvider` entrega: só `cacheDir/relatorios/` — nada de `files/`, banco ou outro canto. */
    @Test fun fileProviderSoEntregaRelatoriosDoCache() {
        val xml = File("src/main/res/xml/arquivos_compartilhados.xml")
        val documento = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        val caminhos = documento.documentElement.childNodes.let { nos ->
            (0 until nos.length).map { nos.item(it) }.filterIsInstance<Element>()
        }

        assertEquals(listOf("cache-path"), caminhos.map { it.tagName })
        assertEquals("relatorios/", caminhos.single().getAttribute("path"))
    }
}
