package br.com.softspend.app.services

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** O marcador "apagar dados de <userId> pendente" em arquivo (docs/exclusao-de-conta.md). */
class ExclusoesPendentesNoArquivoTest {

    private val pasta: File = Files.createTempDirectory("exclusoes").toFile()
    private val arquivo = File(pasta, ExclusoesPendentesNoArquivo.NOME_ARQUIVO)

    @After fun limpar() {
        pasta.deleteRecursively()
    }

    @Test fun semArquivoNaoHaPendencia() {
        assertEquals(emptyList<ExclusaoPendente>(), ExclusoesPendentesNoArquivo(arquivo).ler())
    }

    @Test fun marcarConfirmarERemoverSobrevivemAUmaNovaLeitura() {
        val marcador = ExclusoesPendentesNoArquivo(arquivo)
        marcador.marcar("u1", confirmada = false)
        marcador.marcar("u2", confirmada = true)
        // Outra instância = o processo seguinte.
        assertEquals(
            listOf(ExclusaoPendente("u1", false), ExclusaoPendente("u2", true)),
            ExclusoesPendentesNoArquivo(arquivo).ler(),
        )

        marcador.marcar("u1", confirmada = true)
        assertEquals(
            setOf(ExclusaoPendente("u1", true), ExclusaoPendente("u2", true)),
            ExclusoesPendentesNoArquivo(arquivo).ler().toSet(),
        )

        marcador.remover("u1")
        assertEquals(listOf(ExclusaoPendente("u2", true)), ExclusoesPendentesNoArquivo(arquivo).ler())

        // A última pendência leva o arquivo junto: nada do usuário sobra no disco.
        marcador.remover("u2")
        assertFalse(arquivo.exists())
        assertFalse(File(pasta, arquivo.name + ".tmp").exists())
    }

    @Test fun removerSemPendenciaNaoFalha() {
        ExclusoesPendentesNoArquivo(arquivo).remover("u1")
        assertFalse(arquivo.exists())
    }

    @Test fun linhaEstragadaEIgnorada() {
        arquivo.writeText("u1\t1\nlixo\n\t0\nu2\t0\n")
        assertEquals(
            listOf(ExclusaoPendente("u1", true), ExclusaoPendente("u2", false)),
            ExclusoesPendentesNoArquivo(arquivo).ler(),
        )
    }

    @Test fun naoGravouLanca() {
        // A "pasta" do marcador é um arquivo: a gravação não tem onde acontecer.
        val bloqueio = File(pasta, "bloqueio").apply { writeText("x") }
        val marcador = ExclusoesPendentesNoArquivo(File(bloqueio, ExclusoesPendentesNoArquivo.NOME_ARQUIVO))
        try {
            marcador.marcar("u1", confirmada = false)
            fail("devia lançar")
        } catch (e: IOException) {
            assertTrue(marcador.ler().isEmpty())
        }
    }
}
