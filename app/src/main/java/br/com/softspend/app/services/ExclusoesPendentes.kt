package br.com.softspend.app.services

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

/** Onde mora o marcador. No aparelho, [ExclusoesPendentesNoArquivo]; nos testes, [ExclusoesPendentesEmMemoria]. */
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
 */
class ExclusoesPendentesNoArquivo(private val arquivo: File) : ExclusoesPendentes {

    @Synchronized
    override fun ler(): List<ExclusaoPendente> {
        if (!arquivo.exists()) return emptyList()
        return arquivo.readLines(Charsets.UTF_8).mapNotNull { linha ->
            val partes = linha.split('\t')
            if (partes.size != 2 || !idValido(partes[0])) return@mapNotNull null
            ExclusaoPendente(partes[0], partes[1] == "1")
        }
    }

    @Synchronized
    override fun marcar(userId: String, confirmada: Boolean) {
        require(idValido(userId)) { "userId inválido para o marcador" }
        val outras = ler().filter { it.userId != userId }
        gravar(outras + ExclusaoPendente(userId, confirmada))
    }

    @Synchronized
    override fun remover(userId: String) {
        val restantes = ler().filter { it.userId != userId }
        if (restantes.isEmpty()) {
            if (arquivo.exists() && !arquivo.delete() && arquivo.exists()) {
                throw IOException("O marcador da exclusão não saiu.")
            }
        } else {
            gravar(restantes)
        }
    }

    private fun gravar(pendentes: List<ExclusaoPendente>) {
        val pasta = arquivo.absoluteFile.parentFile ?: throw IOException("Pasta do marcador inexistente.")
        if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("Pasta do marcador não foi criada.")
        val temporario = File(pasta, arquivo.name + ".tmp")
        temporario.writeText(
            pendentes.joinToString(separator = "") { "${it.userId}\t${if (it.confirmada) "1" else "0"}\n" },
            Charsets.UTF_8,
        )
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

        /** O id vira uma linha do arquivo: sem quebra de linha nem tabulação. */
        private fun idValido(userId: String) =
            userId.isNotEmpty() && userId.none { it == '\t' || it == '\n' || it == '\r' }
    }
}

/** O marcador só em memória: testes e telas de prévia (no aparelho ele precisa sobreviver ao processo). */
class ExclusoesPendentesEmMemoria : ExclusoesPendentes {
    private val itens = LinkedHashMap<String, Boolean>()

    /** Liga para simular o disco recusando gravar o marcador. */
    @Volatile var recusarGravacao = false

    @Synchronized
    override fun ler(): List<ExclusaoPendente> = itens.map { (id, confirmada) -> ExclusaoPendente(id, confirmada) }

    @Synchronized
    override fun marcar(userId: String, confirmada: Boolean) {
        if (recusarGravacao) throw IOException("disco")
        itens[userId] = confirmada
    }

    @Synchronized
    override fun remover(userId: String) {
        if (recusarGravacao) throw IOException("disco")
        itens.remove(userId)
    }
}
