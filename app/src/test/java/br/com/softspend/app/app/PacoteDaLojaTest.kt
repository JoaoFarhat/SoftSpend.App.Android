package br.com.softspend.app.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class PacoteDaLojaTest {
    @Test fun idiomasNaoSaoSeparadosNoAppBundle() {
        val script = File("build.gradle.kts").readText()

        assertTrue(
            Regex("bundle\\s*\\{\\s*language\\s*\\{\\s*enableSplit\\s*=\\s*false\\s*\\}\\s*\\}")
                .containsMatchIn(script),
        )
    }
}
