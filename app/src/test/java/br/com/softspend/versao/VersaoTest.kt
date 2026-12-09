package br.com.softspend.versao

import br.com.softspend.app.BuildConfig
import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §3 de `docs/lancamento-play-store.md`: o versionCode é um número só, sempre
 * crescente — a Play recusa repetido, inclusive de envio rejeitado. A função
 * testada aqui é a mesma que o `app/build.gradle.kts` usa (o arquivo mora no
 * buildSrc e entra neste sourceSet pelo `java.srcDir` do script).
 */
class VersaoTest {

    @Test fun versaoInicialDaLoja() {
        assertEquals(1_000_001, calcularVersionCode(1, 0, 0, 1))
    }

    @Test fun patchValeMaisQueQualquerRebuild() {
        assertTrue(calcularVersionCode(1, 0, 1, 1) > calcularVersionCode(1, 0, 0, 99))
    }

    @Test fun tabelaDoDocumento() {
        assertEquals(1_000_002, calcularVersionCode(1, 0, 0, 2))
        assertEquals(1_000_101, calcularVersionCode(1, 0, 1, 1))
        assertEquals(1_010_001, calcularVersionCode(1, 1, 0, 1))
        assertEquals(2_000_001, calcularVersionCode(2, 0, 0, 1))
    }

    @Test fun recusaForaDaFaixa() {
        // MAJOR de 1 a 2000; MINOR e PATCH de 0 a 99; REBUILD de 1 a 99.
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(0, 0, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(2001, 0, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(2147, 0, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, 0, 100, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, 0, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, 100, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, -1, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, 0, -1, 1) }
        assertThrows(IllegalArgumentException::class.java) { calcularVersionCode(1, 0, 0, 100) }
        // Nos limites, passa.
        calcularVersionCode(2000, 0, 0, 1)
        calcularVersionCode(1, 99, 99, 99)
    }

    /** O que sobe à loja é o que está no `version.properties` — nem mais, nem menos. */
    @Test fun buildConfigBateComVersionProperties() {
        val props = Properties().apply {
            File("../version.properties").reader().use { load(it) }
        }
        val major = props.getProperty("MAJOR").trim().toInt()
        val minor = props.getProperty("MINOR").trim().toInt()
        val patch = props.getProperty("PATCH").trim().toInt()
        val rebuild = props.getProperty("REBUILD").trim().toInt()

        assertEquals("$major.$minor.$patch", BuildConfig.VERSION_NAME)
        assertEquals(calcularVersionCode(major, minor, patch, rebuild), BuildConfig.VERSION_CODE)
    }
}
