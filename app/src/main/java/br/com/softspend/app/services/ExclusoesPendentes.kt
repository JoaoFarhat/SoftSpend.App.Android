package br.com.softspend.app.services

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// O marcador "apagar dados de <userId> pendente" da exclusão de conta
// (docs/exclusao-de-conta.md). Gravado ANTES do `DELETE /auth/conta`: se a
// limpeza local falhar, ou se a resposta do DELETE se perder, ele continua no
// disco e a limpeza é retomada (a cada abertura e a cada saída de sessão) até
// concluir. Só sai quando tudo do usuário foi apagado.

/**
 * Uma exclusão de conta à espera da limpeza local.
 *
 * - [confirmada]: o servidor respondeu 2xx ao DELETE — a conta não existe
 *   mais, então a limpeza roda mesmo com a pessoa ainda logada (o processo
 *   morreu entre o DELETE e a saída).
 * - Não confirmada: o DELETE saiu, mas a resposta não chegou (sem rede no
 *   meio, timeout, 5xx do proxy). Com a pessoa ainda logada, a limpeza
 *   espera: o próximo pedido dá 401, o refresh é recusado (a conta não
 *   existe) e a saída da sessão dispara a limpeza.
 */
data class ExclusaoPendente(val userId: String, val confirmada: Boolean)

/** Onde mora o marcador. No aparelho, [ExclusoesPendentesNoArquivo]; nos testes, `ExclusoesPendentesEmMemoria` (só nas fontes de teste). */
interface ExclusoesPendentes {
    /** As exclusões pendentes. Lança [IOException] se o marcador não pôde ser lido. */
    fun ler(): List<ExclusaoPendente>

    /** Grava (ou atualiza) a pendência de [userId]. Lança [IOException] se não gravou. */
    fun marcar(userId: String, confirmada: Boolean)

    /** Tira a pendência de [userId]. Lança [IOException] se não conseguiu. */
    fun remover(userId: String)
}

/**
 * O marcador em `noBackupFilesDir/exclusao-de-conta-pendente` (fora do
 * backup e fora das SharedPreferences, que a própria limpeza apaga). Uma
 * linha por conta: `<userId>\t<1|0>` (confirmada ou não). Sem pendência, o
 * arquivo não existe. A gravação é atômica (arquivo temporário + troca de
 * nome): o processo morrer no meio não deixa marcador pela metade.
 *
 * Linha ilegível (estragada no disco) não some em silêncio: [ler] devolve só
 * as válidas e deixa "linha ilegível no marcador" no [registrar] (sem o
 * conteúdo, que pode ter o id); [marcar] e [remover] regravam a linha
 * ilegível como estava. Linha em branco não carrega nada e é descartada.
 */
class ExclusoesPendentesNoArquivo(
    private val arquivo: File,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
) : ExclusoesPendentes {

    /** O conteúdo do arquivo: as pendências válidas e as linhas ilegíveis, intactas. */
    private class Conteudo(val validas: List<ExclusaoPendente>, val ilegiveis: List<String>)

    @Synchronized
    override fun ler(): List<ExclusaoPendente> = lerConteudo().validas

    @Synchronized
    override fun marcar(userId: String, confirmada: Boolean) {
        require(idValido(userId)) { "userId inválido para o marcador" }
        val conteudo = lerConteudo()
        val outras = conteudo.validas.filter { it.userId != userId }
        gravar(outras + ExclusaoPendente(userId, confirmada), conteudo.ilegiveis)
    }

    @Synchronized
    override fun remover(userId: String) {
        val conteudo = lerConteudo()
        val restantes = conteudo.validas.filter { it.userId != userId }
        if (restantes.isEmpty() && conteudo.ilegiveis.isEmpty()) {
            if (arquivo.exists() && !arquivo.delete() && arquivo.exists()) {
                throw IOException("O marcador da exclusão não saiu.")
            }
        } else if (restantes.size != conteudo.validas.size) {
            gravar(restantes, conteudo.ilegiveis)
        }
    }

    private fun lerConteudo(): Conteudo {
        if (!arquivo.exists()) return Conteudo(emptyList(), emptyList())
        val validas = mutableListOf<ExclusaoPendente>()
        val ilegiveis = mutableListOf<String>()
        for (linha in arquivo.readLines(Charsets.UTF_8)) {
            if (linha.isBlank()) continue
            val partes = linha.split('\t')
            if (partes.size != 2 || !idValido(partes[0])) {
                ilegiveis += linha
                registrar("linha ilegível no marcador")
            } else {
                validas += ExclusaoPendente(partes[0], partes[1] == "1")
            }
        }
        return Conteudo(validas, ilegiveis)
    }

    private fun gravar(pendentes: List<ExclusaoPendente>, ilegiveis: List<String>) {
        val pasta = arquivo.absoluteFile.parentFile ?: throw IOException("Pasta do marcador inexistente.")
        if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("Pasta do marcador não foi criada.")
        val temporario = File(pasta, arquivo.name + ".tmp")
        val linhas = ilegiveis + pendentes.map { "${it.userId}\t${if (it.confirmada) "1" else "0"}" }
        temporario.writeText(linhas.joinToString(separator = "") { "$it\n" }, Charsets.UTF_8)
        try {
            Files.move(
                temporario.toPath(), arquivo.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temporario.toPath(), arquivo.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val NOME_ARQUIVO = "exclusao-de-conta-pendente"
        private const val TAG = "ExclusoesPendentes"

        /** O id vira uma linha do arquivo: sem quebra de linha nem tabulação. */
        private fun idValido(userId: String) =
            userId.isNotEmpty() && userId.none { it == '\t' || it == '\n' || it == '\r' }
    }
}
