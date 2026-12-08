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
 * de conectividade do `MonitorDeRede`, fase 3c), CAMERA (o comprovante, fase
 * 5b — com a câmera opcional) e POST_NOTIFICATIONS (o aviso de diária, fase
 * 6a), e fica com o backup desligado
 * (`allowBackup="false"` + regras de extração vazias). O manifesto lido aqui é
 * o mesclado: o CameraX e o ML Kit não podem trazer permissão nenhuma.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ManifestTest {
    @Test fun soPedeInternetRedeECamera() {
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
                "android.permission.CAMERA",
                "android.permission.POST_NOTIFICATIONS",
            ),
            pedidas,
        )
        // Nenhuma de mídia, armazenamento, microfone ou localização (D5): fotos e arquivos vêm dos seletores do sistema.
        val proibidas = listOf("STORAGE", "MEDIA", "RECORD_AUDIO", "LOCATION")
        assertTrue(pedidas.none { p -> proibidas.any { p.contains(it) } })
    }

    /**
     * A câmera é opcional (§7.1): `uses-feature` da câmera e do foco automático
     * com `required="false"`, para celular sem câmera e Chromebook instalarem.
     * Lido do `AndroidManifest.xml` do código (as bibliotecas não declaram `uses-feature`).
     */
    @Test fun cameraEOpcional() {
        val documento = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml"))
        val android = "http://schemas.android.com/apk/res/android"
        val recursos = documento.getElementsByTagName("uses-feature").let { nos ->
            (0 until nos.length).map { nos.item(it) as Element }
        }.associate { it.getAttributeNS(android, "name") to it.getAttributeNS(android, "required") }

        assertEquals("false", recursos["android.hardware.camera"])
        assertEquals("false", recursos["android.hardware.camera.autofocus"])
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

    // region Atalho "Registrar gasto" (fase 6b, docs/open-finance-e-atalhos-android.md §4.6)

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun elementos(xml: File, tag: String): List<Element> {
        val documento = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(xml)
        val nos = documento.getElementsByTagName(tag)
        return (0 until nos.length).map { nos.item(it) as Element }
    }

    /** O formulário rápido não é exportado: outro app do celular não o abre. */
    @Test fun formularioRapidoNaoExportado() {
        val contexto = RuntimeEnvironment.getApplication()
        val info = contexto.packageManager.getActivityInfo(
            android.content.ComponentName(contexto, "br.com.softspend.app.scenes.RegistrarGastoActivity"),
            0,
        )
        assertFalse(info.exported)

        val atividade = elementos(File("src/main/AndroidManifest.xml"), "activity")
            .single { it.getAttributeNS(androidNs, "name") == ".scenes.RegistrarGastoActivity" }
        assertEquals("false", atividade.getAttributeNS(androidNs, "exported"))
        assertTrue(atividade.hasAttributeNS(androidNs, "taskAffinity"))
        assertEquals("", atividade.getAttributeNS(androidNs, "taskAffinity"))
        assertEquals("true", atividade.getAttributeNS(androidNs, "excludeFromRecents"))
        // Sem intent-filter: nada de fora chega a ela.
        assertEquals(0, atividade.getElementsByTagName("intent-filter").length)
    }

    /** O atalho estático do ícone está no MainActivity e aponta para o formulário, sem extra nenhum. */
    @Test fun atalhoEstaticoApontaParaOFormulario() {
        val contexto = RuntimeEnvironment.getApplication()
        val principal = contexto.packageManager.getActivityInfo(
            android.content.ComponentName(contexto, MainActivity::class.java),
            PackageManager.GET_META_DATA,
        )
        assertTrue(principal.metaData?.containsKey("android.app.shortcuts") == true)

        val pacotes = mapOf(
            "src/main/res/xml/atalhos.xml" to "br.com.softspend.app",
            "src/debug/res/xml/atalhos.xml" to "br.com.softspend.app.debug",
        )
        for ((caminho, pacote) in pacotes) {
            val xml = File(caminho)
            val intent = elementos(xml, "intent").single()
            assertEquals(caminho, "br.com.softspend.app.scenes.RegistrarGastoActivity", intent.getAttributeNS(androidNs, "targetClass"))
            assertEquals(caminho, pacote, intent.getAttributeNS(androidNs, "targetPackage"))
            assertEquals(caminho, 0, elementos(xml, "extra").size)
            assertEquals(caminho, "registrar_gasto", elementos(xml, "shortcut").single().getAttributeNS(androidNs, "shortcutId"))
        }
    }

    /** O bloco das Configurações rápidas: só o sistema liga (BIND_QUICK_SETTINGS_TILE). */
    @Test fun blocoDasConfiguracoesRapidasSoOSistemaLiga() {
        val contexto = RuntimeEnvironment.getApplication()
        val servico = contexto.packageManager.getServiceInfo(
            android.content.ComponentName(contexto, RegistrarGastoTile::class.java),
            0,
        )
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", servico.permission)
    }

    // endregion

    /**
     * O que o `FileProvider` entrega: só `cacheDir/relatorios/` e `cacheDir/camera/`
     * (a câmera do sistema, §7.4) — nada de `files/`, `no_backup/`, banco ou outro canto.
     */
    @Test fun fileProviderSoEntregaRelatoriosECameraDoCache() {
        val xml = File("src/main/res/xml/arquivos_compartilhados.xml")
        val documento = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        val caminhos = documento.documentElement.childNodes.let { nos ->
            (0 until nos.length).map { nos.item(it) }.filterIsInstance<Element>()
        }

        assertEquals(listOf("cache-path", "cache-path"), caminhos.map { it.tagName })
        assertEquals(setOf("relatorios/", "camera/"), caminhos.map { it.getAttribute("path") }.toSet())
    }
}
