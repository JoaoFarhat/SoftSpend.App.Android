package br.com.softspend.app.services

import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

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

    /**
     * Teto do relatório baixado: uma viagem longa com muitas fotos pode gerar
     * um PDF de centenas de MB. Acima disso a gravação é recusada em vez de
     * lotar o armazenamento do aparelho (a frase é a do `MuitoGrande` do
     * `ArquivoFatura`).
     */
    const val TAMANHO_MAXIMO = 100 * 1024 * 1024L

    /** O relatório baixado passou do [TAMANHO_MAXIMO]: recusado, sem sobra de arquivo. */
    class RelatorioMuitoGrande : IOException(
        "O arquivo passa do tamanho máximo (${TAMANHO_MAXIMO / (1024 * 1024)} MB).",
    )

    fun pasta(cacheDir: File): File = File(cacheDir, NOME)

    /**
     * Grava [conteudo] em `relatorios/[nome]` e devolve o arquivo. Escreve num
     * temporário da mesma pasta e renomeia (o `.atomic` do iOS): um relatório
     * pela metade nunca fica com o nome final.
     */
    fun gravar(cacheDir: File, nome: String, conteudo: ByteArray): File {
        val temporario = abrirTemporario(cacheDir, nome)
        try {
            temporario.writeBytes(conteudo)
            return trocar(temporario, File(pasta(cacheDir), nome))
        } finally {
            if (temporario.exists()) temporario.delete()
        }
    }

    /**
     * O [gravar] por streaming: o corpo baixado desce direto para o temporário
     * (não passa por `ByteArray` — um PDF de viagem grande fecharia o app por
     * falta de memória). [tamanhoAnunciado] é o `Content-Length` da resposta
     * (-1 se não veio): acima de [teto] recusa sem nem criar arquivo; durante
     * a cópia, passar de [teto] aborta com [RelatorioMuitoGrande]. O
     * cancelamento é conferido a cada pedaço (`ensureActive`): sair da tela
     * no meio do download não espera o fim do corpo. Erro ou cancelamento
     * apagam o parcial — nada fica em `relatorios/`.
     */
    suspend fun gravar(
        cacheDir: File,
        nome: String,
        fonte: InputStream,
        tamanhoAnunciado: Long = -1,
        teto: Long = TAMANHO_MAXIMO,
    ): File {
        if (tamanhoAnunciado > teto) throw RelatorioMuitoGrande()
        val temporario = abrirTemporario(cacheDir, nome)
        try {
            temporario.outputStream().buffered().use { saida ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val lidos = fonte.read(buffer)
                    if (lidos < 0) break
                    total += lidos
                    if (total > teto) throw RelatorioMuitoGrande()
                    saida.write(buffer, 0, lidos)
                }
            }
            return trocar(temporario, File(pasta(cacheDir), nome))
        } finally {
            if (temporario.exists()) temporario.delete()
        }
    }

    /** Apaga todos os relatórios (e a pasta). Falha não sobe: é limpeza. */
    fun apagarTodos(cacheDir: File) {
        runCatching { pasta(cacheDir).deleteRecursively() }
    }

    /** Pasta criada, nome conferido e temporário aberto (parte comum dos [gravar]). */
    private fun abrirTemporario(cacheDir: File, nome: String): File {
        val pasta = pasta(cacheDir)
        if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("Não foi possível criar a pasta do relatório")
        val destino = File(pasta, nome)
        // O nome já vem limpo (`nomeArquivoExportacao`), mas a pasta é a fronteira:
        // nada sai de `relatorios/`.
        if (destino.parentFile?.canonicalPath != pasta.canonicalPath) throw IOException("Nome de relatório inválido")
        return File.createTempFile("parcial_", ".tmp", pasta)
    }

    /** Temporário completo → nome final (o `.atomic` do iOS). */
    private fun trocar(temporario: File, destino: File): File {
        if (destino.exists() && !destino.delete()) throw IOException("Não foi possível trocar o relatório")
        if (!temporario.renameTo(destino)) throw IOException("Não foi possível gravar o relatório")
        return destino
    }
}
