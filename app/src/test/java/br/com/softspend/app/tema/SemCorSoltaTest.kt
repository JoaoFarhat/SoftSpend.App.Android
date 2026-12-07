package br.com.softspend.app.tema

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §9.15 de `docs/telas-android.md` (regra do `AGENTS.md`): as telas e os
 * componentes só usam as cores do `Tema` (`coresTema`/`coresSoftSpend`),
 * nunca `Color(0x…)` solto. Lê os `.kt` de `scenes/` e `componentes/`.
 */
class SemCorSoltaTest {
    /** Os testes de unidade rodam com a pasta do módulo (`app/`) como diretório atual. */
    private val raiz = File("src/main/java/br/com/softspend/app")

    @Test fun nenhumaCorSoltaNasTelasENosComponentes() {
        val pastas = listOf("scenes", "componentes").map { File(raiz, it) }
        pastas.forEach { assertTrue("pasta não encontrada: ${it.absolutePath}", it.isDirectory) }

        val arquivos = pastas.flatMap { pasta -> pasta.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        assertTrue("nenhum .kt lido", arquivos.isNotEmpty())

        val corSolta = Regex("""Color\(\s*0x""")
        val achados = arquivos.flatMap { arquivo ->
            arquivo.readLines().mapIndexedNotNull { i, linha ->
                if (corSolta.containsMatchIn(linha)) "${arquivo.name}:${i + 1}: ${linha.trim()}" else null
            }
        }
        assertEquals("Cor solta fora de tema/ (use coresTema):\n${achados.joinToString("\n")}", emptyList<String>(), achados)
    }
}
