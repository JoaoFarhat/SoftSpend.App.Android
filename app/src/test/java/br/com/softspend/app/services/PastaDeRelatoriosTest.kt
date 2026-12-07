package br.com.softspend.app.services

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * O relatório só mora em `cacheDir/relatorios/` (docs/telas-android.md §7.4,
 * passo 5): grava inteiro (sem sobra de temporário), troca o de mesmo nome e
 * some com a limpeza.
 */
class PastaDeRelatoriosTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun gravaDentroDeRelatoriosSemSobraDeTemporario() {
        val cache = tmp.newFolder("cache")

        val arquivo = PastaDeRelatorios.gravar(cache, "relatorio_Cuiaba.pdf", byteArrayOf(1, 2, 3))

        assertEquals(File(cache, "relatorios/relatorio_Cuiaba.pdf").canonicalPath, arquivo.canonicalPath)
        assertArrayEquals(byteArrayOf(1, 2, 3), arquivo.readBytes())
        assertEquals(listOf("relatorio_Cuiaba.pdf"), File(cache, "relatorios").list()!!.toList())
    }

    @Test fun segundaGeracaoTrocaOArquivo() {
        val cache = tmp.newFolder("cache")
        PastaDeRelatorios.gravar(cache, "relatorio_x.csv", "velho".toByteArray())

        val arquivo = PastaDeRelatorios.gravar(cache, "relatorio_x.csv", "novo".toByteArray())

        assertEquals("novo", arquivo.readText())
    }

    @Test fun nomeQueSaiDaPastaERecusado() {
        val cache = tmp.newFolder("cache")
        try {
            PastaDeRelatorios.gravar(cache, "../fora.pdf", byteArrayOf(1))
            throw AssertionError("devia recusar")
        } catch (e: IOException) {
            assertFalse(File(cache, "fora.pdf").exists())
        }
    }

    @Test fun apagarTodosLevaAPasta() {
        val cache = tmp.newFolder("cache")
        PastaDeRelatorios.gravar(cache, "relatorio_a.pdf", byteArrayOf(1))
        PastaDeRelatorios.gravar(cache, "relatorio_b.csv", byteArrayOf(2))
        val outro = File(cache, "outro.txt").apply { writeText("fica") }

        PastaDeRelatorios.apagarTodos(cache)

        assertFalse(File(cache, "relatorios").exists())
        assertTrue(outro.exists())
    }
}
