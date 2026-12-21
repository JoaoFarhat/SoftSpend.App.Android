package br.com.softspend.app.app

import android.content.Intent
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
        // As do WorkManager (WAKE_LOCK, RECEIVE_BOOT_COMPLETED,
        // FOREGROUND_SERVICE), que vêm com o Glance do widget (fase 9c), saem
        // no manifesto do app e também não podem aparecer aqui.
        val pedidas = (pacote.requestedPermissions ?: emptyArray())
            .filterNot { it.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") }
            .toSet()

        // POST_NOTIFICATIONS: o aviso de diária (fase 6a). USE_BIOMETRIC e
        // USE_FINGERPRINT vêm do androidx.biometric (bloqueio do app): são
        // "normais", sem pergunta à pessoa. Nenhuma outra entra.
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.CAMERA",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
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

    /** O canal do lembrete de fim do dia também nasce na abertura do app. */
    @Test fun canalDoLembreteCriadoNaAbertura() {
        val contexto = RuntimeEnvironment.getApplication()
        val canal = contexto.getSystemService(android.app.NotificationManager::class.java)
            .getNotificationChannel(br.com.softspend.app.services.NotificacoesDoAparelho.CANAL_LEMBRETE)
        assertEquals("lembrete_fim_do_dia", canal.id)
        assertEquals("Lembrete de fim do dia", canal.name.toString())
    }

    /**
     * O lembrete de fim do dia é UM alarme inexato, sem permissão nova: nada
     * de alarme exato nem de reagendar na inicialização do aparelho (o
     * manifesto mesclado e o do código), e o receiver dele não é exportado.
     */
    @Test fun lembreteSemPermissaoNovaEReceiverNaoExportado() {
        val contexto = RuntimeEnvironment.getApplication()
        val pacote = contexto.packageManager.getPackageInfo(
            contexto.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS,
        )
        val pedidas = (pacote.requestedPermissions ?: emptyArray()).toSet()
        val proibidas = listOf(
            "android.permission.SCHEDULE_EXACT_ALARM",
            "android.permission.USE_EXACT_ALARM",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.FOREGROUND_SERVICE",
        )
        proibidas.forEach { assertFalse(it, it in pedidas) }

        val receptor = pacote.receivers.orEmpty().single { it.name == "br.com.softspend.app.app.LembreteFimDoDiaReceiver" }
        assertFalse(receptor.exported)

        val noXml = elementos(File("src/main/AndroidManifest.xml"), "receiver")
            .single { it.getAttributeNS(androidNs, "name") == ".app.LembreteFimDoDiaReceiver" }
        assertEquals("false", noXml.getAttributeNS(androidNs, "exported"))
        // Além do PendingIntent explícito do alarme, só as duas ações de
        // relógio/fuso do sistema (para replanejar as 20h no fuso novo). Sem BOOT_COMPLETED.
        val acoes = filhos(noXml, "intent-filter")
            .flatMap { filhos(it, "action") }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertEquals(
            setOf(
                "android.intent.action.TIME_SET",
                "android.intent.action.TIMEZONE_CHANGED",
            ),
            acoes,
        )

        // O manifesto do código não pede nenhuma das proibidas (o RECEIVE_BOOT_COMPLETED só aparece para ser removido).
        val doCodigo = elementos(File("src/main/AndroidManifest.xml"), "uses-permission")
            .filter { it.getAttributeNS("http://schemas.android.com/tools", "node") != "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
        proibidas.forEach { assertFalse(it, it in doCodigo) }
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
     * O widget "hoje" (fase 9c, §3.4 de docs/paridade-android.md): o receptor
     * é exportado (o Android exige) e só escuta o `APPWIDGET_UPDATE` e as
     * ações de data/hora/fuso da virada do dia.
     */
    @Test fun receptorDoWidgetSoComOsFiltrosDoWidget() {
        val contexto = RuntimeEnvironment.getApplication()
        val receptor = contexto.packageManager
            .getPackageInfo(contexto.packageName, PackageManager.GET_RECEIVERS)
            .receivers
            .orEmpty()
            .single { it.name == RECEPTOR_DO_WIDGET }
        assertTrue(receptor.exported)

        val receptorNoXml = elementos(File("src/main/AndroidManifest.xml"), "receiver")
            .single { it.getAttribute("android:name") == ".widget.SoftSpendHojeReceiver" }
        val acoes = filhos(receptorNoXml, "intent-filter")
            .flatMap { filhos(it, "action") }
            .map { it.getAttribute("android:name") }
            .toSet()
        assertEquals(
            setOf(
                "android.appwidget.action.APPWIDGET_UPDATE",
                "android.intent.action.DATE_CHANGED",
                "android.intent.action.TIME_SET",
                "android.intent.action.TIMEZONE_CHANGED",
            ),
            acoes,
        )
        val metaDados = filhos(receptorNoXml, "meta-data").single()
        assertEquals("android.appwidget.provider", metaDados.getAttribute("android:name"))
        assertEquals("@xml/widget_hoje_info", metaDados.getAttribute("android:resource"))
    }

    /**
     * Os componentes exportados do app são só a `MainActivity` (o ícone do
     * launcher), o bloco das Configurações rápidas, o receptor do widget e a
     * `ReceberNotaActivity` (o "Compartilhar"). Nenhum outro — nem os que o
     * Glance e o WorkManager trazem — fica aberto a outro app sem uma
     * permissão do sistema na frente.
     */
    @Test fun componentesExportadosSaoSoOsQuatroDoApp() {
        val contexto = RuntimeEnvironment.getApplication()
        val pacote = contexto.packageManager.getPackageInfo(
            contexto.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS,
        )
        // As atividades que só entram no build de debug para os testes de tela
        // (`ui-test-manifest`) e para as prévias (`ui-tooling`).
        val soDoDebug = setOf("androidx.activity.ComponentActivity", "androidx.compose.ui.tooling.PreviewActivity")
        val abertos = buildList {
            pacote.activities.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.receivers.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.services.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.providers.orEmpty().filter { it.exported && it.readPermission == null }.mapTo(this) { it.name }
        }.filterNot { it in soDoDebug }.toSet()

        assertEquals(
            setOf("br.com.softspend.app.app.MainActivity", RECEPTOR_DO_WIDGET, RECEBER_NOTA),
            abertos,
        )

        // Do próprio app, com ou sem permissão na frente: os mesmos três e o bloco
        // das Configurações rápidas (que só o sistema liga).
        val doApp = buildList {
            pacote.activities.orEmpty().filter { it.exported }.mapTo(this) { it.name }
            pacote.receivers.orEmpty().filter { it.exported }.mapTo(this) { it.name }
            pacote.services.orEmpty().filter { it.exported }.mapTo(this) { it.name }
            pacote.providers.orEmpty().filter { it.exported }.mapTo(this) { it.name }
        }.filter { it.startsWith("br.com.softspend.app.") }.toSet()

        assertEquals(
            setOf(
                "br.com.softspend.app.app.MainActivity",
                "br.com.softspend.app.app.RegistrarGastoTile",
                RECEPTOR_DO_WIDGET,
                RECEBER_NOTA,
            ),
            doApp,
        )
    }

    // region "Compartilhar" (docs/comprovante-android.md, "Receber pelo Compartilhar")

    /**
     * A porta de entrada: exportada, fora dos recentes, sem histórico e sem
     * tarefa própria, com um filtro só — `SEND` + `DEFAULT` para imagens (`image/` qualquer tipo) e
     * `application/pdf`. Sem `SEND_MULTIPLE` e sem texto.
     */
    @Test fun receberNotaSoComOFiltroDeUmArquivo() {
        val atividade = elementos(File("src/main/AndroidManifest.xml"), "activity")
            .single { it.getAttributeNS(androidNs, "name") == ".scenes.ReceberNotaActivity" }
        assertEquals("true", atividade.getAttributeNS(androidNs, "exported"))
        assertEquals("true", atividade.getAttributeNS(androidNs, "excludeFromRecents"))
        assertEquals("true", atividade.getAttributeNS(androidNs, "noHistory"))
        assertTrue(atividade.hasAttributeNS(androidNs, "taskAffinity"))
        assertEquals("", atividade.getAttributeNS(androidNs, "taskAffinity"))

        val filtro = filhos(atividade, "intent-filter").single()
        assertEquals(listOf("android.intent.action.SEND"), filhos(filtro, "action").map { it.getAttributeNS(androidNs, "name") })
        assertEquals(
            listOf("android.intent.category.DEFAULT"),
            filhos(filtro, "category").map { it.getAttributeNS(androidNs, "name") },
        )
        assertEquals(
            setOf("image/*", "application/pdf"),
            filhos(filtro, "data").map { it.getAttributeNS(androidNs, "mimeType") }.toSet(),
        )
        assertTrue(filhos(filtro, "data").none { it.hasAttributeNS(androidNs, "scheme") })
    }

    /** O Android só oferece o SoftSpend no "Compartilhar" de UM arquivo de imagem ou PDF. */
    @Test fun compartilharSoResolveImagemEPdf() {
        val contexto = RuntimeEnvironment.getApplication()
        fun resolve(acao: String, tipo: String): Boolean = contexto.packageManager
            .queryIntentActivities(Intent(acao).setType(tipo).setPackage(contexto.packageName), 0)
            .any { it.activityInfo.name == RECEBER_NOTA }

        assertTrue(resolve(Intent.ACTION_SEND, "image/jpeg"))
        assertTrue(resolve(Intent.ACTION_SEND, "image/png"))
        assertTrue(resolve(Intent.ACTION_SEND, "application/pdf"))
        assertFalse(resolve(Intent.ACTION_SEND, "text/plain"))
        assertFalse(resolve(Intent.ACTION_SEND, "application/zip"))
        assertFalse(resolve(Intent.ACTION_SEND_MULTIPLE, "image/jpeg"))
        assertFalse(resolve(Intent.ACTION_SEND_MULTIPLE, "application/pdf"))
    }

    /** A `MainActivity` continua só com o filtro do ícone: nada de fora chega a ela pelo "Compartilhar". */
    @Test fun mainActivityContinuaSoComOIcone() {
        val principal = elementos(File("src/main/AndroidManifest.xml"), "activity")
            .single { it.getAttributeNS(androidNs, "name") == ".app.MainActivity" }
        val acoes = filhos(principal, "intent-filter").flatMap { filhos(it, "action") }.map { it.getAttributeNS(androidNs, "name") }
        assertEquals(listOf("android.intent.action.MAIN"), acoes)
    }

    // endregion

    /** O serviço em primeiro plano do WorkManager sai junto com a permissão dele (o widget não usa). */
    @Test fun semServicoEmPrimeiroPlanoDoWorkManager() {
        val contexto = RuntimeEnvironment.getApplication()
        val servicos = contexto.packageManager
            .getPackageInfo(contexto.packageName, PackageManager.GET_SERVICES)
            .services
            .orEmpty()
            .map { it.name }

        assertFalse("androidx.work.impl.foreground.SystemForegroundService" in servicos)
    }

    /** O XML do widget: 2×1, redimensionável, 30 min, só na tela inicial. */
    @Test fun xmlDoWidget() {
        val info = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/widget_hoje_info.xml"))
            .documentElement

        assertEquals("appwidget-provider", info.tagName)
        assertEquals("110dp", info.getAttribute("android:minWidth"))
        assertEquals("40dp", info.getAttribute("android:minHeight"))
        assertEquals("horizontal|vertical", info.getAttribute("android:resizeMode"))
        assertEquals("1800000", info.getAttribute("android:updatePeriodMillis"))
        assertEquals("home_screen", info.getAttribute("android:widgetCategory"))
        assertEquals("Quanto posso gastar hoje", contexto().getString(br.com.softspend.app.R.string.widget_hoje_descricao))
    }

    private fun contexto() = RuntimeEnvironment.getApplication()

    private fun filhos(elemento: Element, tag: String): List<Element> =
        (0 until elemento.childNodes.length).map { elemento.childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.tagName == tag }

    private companion object {
        const val RECEPTOR_DO_WIDGET = "br.com.softspend.app.widget.SoftSpendHojeReceiver"
        const val RECEBER_NOTA = "br.com.softspend.app.scenes.ReceberNotaActivity"
    }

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
