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
        // As do WorkManager (WAKE_LOCK, RECEIVE_BOOT_COMPLETED,
        // FOREGROUND_SERVICE), que vêm com o Glance do widget (fase 9c), saem
        // no manifesto do app e também não podem aparecer aqui.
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
     * Fora a `MainActivity` (o ícone do launcher) e o receptor do widget,
     * nenhum componente do app — nem os que o Glance e o WorkManager trazem —
     * fica aberto a outro app sem uma permissão do sistema na frente.
     */
    @Test fun receptorDoWidgetEOUnicoComponenteNovoExportado() {
        val contexto = RuntimeEnvironment.getApplication()
        val pacote = contexto.packageManager.getPackageInfo(
            contexto.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS,
        )
        val abertos = buildList {
            pacote.activities.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.receivers.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.services.orEmpty().filter { it.exported && it.permission == null }.mapTo(this) { it.name }
            pacote.providers.orEmpty().filter { it.exported && it.readPermission == null }.mapTo(this) { it.name }
        }
            // A atividade vazia do `ui-test-manifest`, que só entra no build de debug para os testes de tela.
            .filterNot { it == "androidx.activity.ComponentActivity" }
            .toSet()

        assertEquals(setOf("br.com.softspend.app.app.MainActivity", RECEPTOR_DO_WIDGET), abertos)
    }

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

    private fun elementos(xml: File, tag: String): List<Element> {
        val nos = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml).getElementsByTagName(tag)
        return (0 until nos.length).map { nos.item(it) }.filterIsInstance<Element>()
    }

    private fun filhos(elemento: Element, tag: String): List<Element> =
        (0 until elemento.childNodes.length).map { elemento.childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.tagName == tag }

    private companion object {
        const val RECEPTOR_DO_WIDGET = "br.com.softspend.app.widget.SoftSpendHojeReceiver"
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
