package br.com.softspend.app.services

import java.io.File
import java.io.IOException

/**
 * Onde o relatório baixado fica até a folha de compartilhar (docs/telas-android.md
 * §7.4, passo 5): `cacheDir/relatorios/`, nunca `files/`. É a única pasta que
 * o `FileProvider` expõe (`res/xml/arquivos_compartilhados.xml`).
 *
 * O arquivo contém dado financeiro: a pasta é esvaziada ao abrir o app, ao
 * sair da conta e ao excluir a conta ([ApagarDadosLocais]).
 */
object PastaDeRelatorios {
    const val NOME = "relatorios"

    fun pasta(cacheDir: File): File = File(cacheDir, NOME)

    /**
     * Grava [conteudo] em `relatorios/[nome]` e devolve o arquivo. Escreve num
     * temporário da mesma pasta e renomeia (o `.atomic` do iOS): um relatório
     * pela metade nunca fica com o nome final.
     */
    fun gravar(cacheDir: File, nome: String, conteudo: ByteArray): File {
        val pasta = pasta(cacheDir)
        if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("Não foi possível criar a pasta do relatório")
        val destino = File(pasta, nome)
        // O nome já vem limpo (`nomeArquivoExportacao`), mas a pasta é a fronteira:
        // nada sai de `relatorios/`.
        if (destino.parentFile?.canonicalPath != pasta.canonicalPath) throw IOException("Nome de relatório inválido")
        val temporario = File.createTempFile("parcial_", ".tmp", pasta)
        try {
            temporario.writeBytes(conteudo)
            if (destino.exists() && !destino.delete()) throw IOException("Não foi possível trocar o relatório")
            if (!temporario.renameTo(destino)) throw IOException("Não foi possível gravar o relatório")
        } finally {
            if (temporario.exists()) temporario.delete()
        }
        return destino
    }

    /** Apaga todos os relatórios (e a pasta). Falha não sobe: é limpeza. */
    fun apagarTodos(cacheDir: File) {
        runCatching { pasta(cacheDir).deleteRecursively() }
    }
}
