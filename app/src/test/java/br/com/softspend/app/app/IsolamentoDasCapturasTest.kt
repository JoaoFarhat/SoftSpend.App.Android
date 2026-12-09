package br.com.softspend.app.app

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O modo de capturas da Play Store é só do build de debug (fase 10e): nenhum
 * arquivo do app principal pode citá-lo, e o APK release não pode carregar a
 * classe nem o provedor do `ServiceLoader`.
 */
class IsolamentoDasCapturasTest {
    /** Os testes de unidade rodam com a pasta do módulo (`app/`) como diretório atual. */
    private val raizDoModulo = File(".")

    @Test fun nenhumArquivoDoAppPrincipalCitaOModoDeCapturas() {
        val raiz = File(raizDoModulo, "src/main")
        assertTrue("src/main não encontrado", raiz.isDirectory)
        val agulha = "Modo" + "Demo"
        val achados = raiz.walkTopDown()
            .filter { it.isFile }
            .flatMap { arquivo ->
                arquivo.readLines().mapIndexedNotNull { i, linha ->
                    if (linha.contains(agulha)) "${arquivo.path}:${i + 1}: ${linha.trim()}" else null
                }
            }
            .toList()

        assertTrue("Referência fora do build de debug:\n${achados.joinToString("\n")}", achados.isEmpty())
    }

    @Test fun apkReleaseNaoTemOModoDeCapturas() {
        val apk = File(raizDoModulo, "build/outputs/apk/release/app-release.apk")
        assertTrue("APK release não encontrado em ${apk.absolutePath}", apk.isFile)
        val agulhas = listOf(
            "br/com/softspend/app/debug/Modo" + "Demo",
            "br.com.softspend.app.debug.Modo" + "Demo",
            "ArranqueDeCapturas",
            "br.com.softspend.app.app.ArranqueAlternativo",
        ).map { it.toByteArray(Charsets.UTF_8) }

        ZipFile(apk).use { zip ->
            val achados = mutableListOf<String>()
            val entradas = zip.entries()
            while (entradas.hasMoreElements()) {
                val entrada = entradas.nextElement()
                if (entrada.isDirectory || entrada.size > 64L * 1024L * 1024L) continue
                val bytes = zip.getInputStream(entrada).readBytes()
                for ((i, agulha) in agulhas.withIndex()) {
                    if (contem(bytes, agulha)) achados += "${entrada.name} (agulha $i)"
                }
            }
            assertTrue("Modo de capturas encontrado no release: ${achados.joinToString(", ")}", achados.isEmpty())
        }

        // Sem o arquivo do ServiceLoader, nem um arranque esquecido por retenção do R8 entra em execução.
        ZipFile(apk).use { zip ->
            assertFalse(zip.entries().asSequence().any { it.name.startsWith("META-INF/services/") })
        }
    }

    private fun contem(bytes: ByteArray, agulha: ByteArray): Boolean {
        if (agulha.isEmpty() || bytes.size < agulha.size) return false
        for (i in 0..bytes.size - agulha.size) {
            var igual = true
            for (j in agulha.indices) {
                if (bytes[i + j] != agulha[j]) {
                    igual = false
                    break
                }
            }
            if (igual) return true
        }
        return false
    }
}
