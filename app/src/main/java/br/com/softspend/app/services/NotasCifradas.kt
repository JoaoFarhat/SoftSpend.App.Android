package br.com.softspend.app.services

import android.util.Log
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.network.gravarArquivoAtomico
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * As notas cifradas no aparelho (docs/comprovante-android.md §4.1, D1).
 *
 * A nota fica num arquivo `<raiz>/comprovantes/<userId>/<ponteiro>.enc` com o
 * conteúdo do [ComprovanteCrypto.criptografar]; a coluna
 * `comprovanteDataCriptografado` do gasto guarda só o **ponteiro** (os 16
 * bytes de um UUID novo por anexo). Assim nenhuma linha do Room passa da
 * janela de 2 MB do `CursorWindow`, e o ponteiro novo a cada anexo mantém a
 * "foto" do sync funcionando (anexo novo durante o upload = ponteiro diferente).
 *
 * Regras:
 * - **gravar** cifra, escreve `.tmp`, força o disco e troca atômica; só depois
 *   quem chamou grava a linha (e apaga o arquivo se a linha falhar);
 * - **apagar** só depois de a linha estar gravada sem o ponteiro; falha ao
 *   apagar só vai para o log (a varredura pega o órfão);
 * - a **varredura** nunca apaga o que uma linha ainda aponta (mesmo que não abra);
 * - nenhum byte de nota, nome de arquivo ou tamanho vai para o log.
 *
 * [raiz] é o `noBackupFilesDir` no app (a nota nunca vai para o backup).
 */
class NotasCifradas(
    private val raiz: File,
    private val crypto: ComprovanteCrypto,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
    /** A troca atômica do `.tmp` pelo destino (os testes simulam disco cheio aqui). */
    private val trocar: (Path, Path) -> Unit = { origem, destino ->
        Files.move(origem, destino, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    /** A pasta das notas de [userId]. */
    fun pasta(userId: String): File = pastaDoUsuario(raiz, userId)

    /**
     * Cifra e grava [bytes] num arquivo novo e devolve o ponteiro dele.
     * Lança [ErroDeComprovante.FalhaAoProteger] (cifra ou escrita falhou) ou
     * [ErroSemEspaco] (disco cheio): nos dois casos nada fica pela metade.
     */
    fun gravar(userId: String, bytes: ByteArray): ComprovanteCifrado {
        val cifrado = crypto.criptografar(bytes)
        return gravarCifrado(userId, cifrado)
    }

    /** Abre a nota do [ponteiro]. Ponteiro inválido ou sem arquivo = [ResultadoLeitura.NaoAbre]. */
    fun ler(userId: String, ponteiro: ComprovanteCifrado): ResultadoLeitura {
        val arquivo = arquivo(userId, ponteiro) ?: return ResultadoLeitura.NaoAbre
        if (!arquivo.isFile) return ResultadoLeitura.NaoAbre
        val cifrado = try {
            arquivo.readBytes()
        } catch (e: IOException) {
            registrar("ler nota: falhou (${e::class.simpleName})")
            return ResultadoLeitura.Indisponivel(e)
        }
        return crypto.descriptografar(cifrado)
    }

    /**
     * Copia o arquivo cifrado de [ponteiro] para um ponteiro novo, sem
     * decifrar (a deduplicação: apagar um nunca quebra o outro). `null` se o
     * arquivo de origem não existe ou a cópia falhou.
     */
    fun copiar(userId: String, ponteiro: ComprovanteCifrado): ComprovanteCifrado? {
        val origem = arquivo(userId, ponteiro)?.takeIf { it.isFile } ?: return null
        return try {
            gravarCifrado(userId, origem.readBytes())
        } catch (e: Exception) {
            registrar("copiar nota: falhou (${e::class.simpleName})")
            null
        }
    }

    /** Apaga o arquivo do [ponteiro]. Só chamar depois de a linha não apontar mais para ele. */
    fun apagar(userId: String, ponteiro: ComprovanteCifrado) {
        val arquivo = arquivo(userId, ponteiro) ?: return
        if (arquivo.exists() && !arquivo.delete()) registrar("apagar nota: falhou, fica para a varredura")
    }

    /**
     * Varredura de órfãos ao abrir o app (§4.1): apaga o `.enc` que nenhum
     * gasto de [userId] aponta ([ponteirosVivos]) e o `.tmp` mais velho que
     * [IDADE_MINIMA]. Arquivo mais novo que isso fica: pode ser um anexo cuja
     * linha ainda está sendo gravada agora. Devolve quantos saíram.
     */
    fun varrerOrfaos(userId: String, ponteirosVivos: Collection<ComprovanteCifrado>, agora: Instant): Int {
        val vivos = ponteirosVivos.mapNotNull { uuidDoPonteiro(it) }.toSet()
        val limite = agora.minus(IDADE_MINIMA).toEpochMilli()
        var apagados = 0
        for (arquivo in pasta(userId).listFiles().orEmpty()) {
            if (!arquivo.isFile || arquivo.lastModified() >= limite) continue
            val orfao = when {
                arquivo.name.endsWith(SUFIXO_TMP) -> true
                arquivo.name.endsWith(SUFIXO) -> {
                    val id = runCatching { UUID.fromString(arquivo.name.removeSuffix(SUFIXO)) }.getOrNull()
                    // Nome que não é de nota: não é nosso, fica.
                    id != null && id !in vivos
                }
                else -> false
            }
            if (orfao && arquivo.delete()) apagados++
        }
        if (apagados > 0) registrar("varredura: $apagados arquivo(s) de nota órfão(s) apagado(s)")
        return apagados
    }

    private fun gravarCifrado(userId: String, cifrado: ByteArray): ComprovanteCifrado {
        val id = UUID.randomUUID()
        val pasta = pasta(userId)
        try {
            if (!pasta.isDirectory && !pasta.mkdirs()) throw IOException("pasta das notas não foi criada")
            gravarArquivoAtomico(pasta, id.toString() + SUFIXO, cifrado, trocar)
        } catch (e: Exception) {
            registrar("gravar nota: falhou (${e::class.simpleName})")
            if (ehDiscoCheio(e)) throw ErroSemEspaco()
            throw ErroDeComprovante.FalhaAoProteger(e)
        }
        return ponteiroDe(id)
    }

    private fun arquivo(userId: String, ponteiro: ComprovanteCifrado): File? =
        uuidDoPonteiro(ponteiro)?.let { File(pasta(userId), it.toString() + SUFIXO) }

    companion object {
        private const val TAG = "NotasCifradas"

        /** A pasta das notas dentro da raiz (`noBackupFilesDir`). */
        const val PASTA = "comprovantes"
        private const val SUFIXO = ".enc"
        private const val SUFIXO_TMP = ".tmp"

        /** Arquivo mais novo que isto nunca sai na varredura (nem `.tmp`, nem `.enc`). */
        val IDADE_MINIMA: Duration = Duration.ofHours(1)

        /** `<raiz>/comprovantes/<userId>`; o `userId` vira nome de pasta seguro. */
        fun pastaDoUsuario(raiz: File, userId: String): File =
            File(File(raiz, PASTA), userId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "_" })

        /**
         * Apaga todas as notas de [userId] (o `apagarDadosLocais`). A pasta de
         * outra conta do aparelho fica. A chave do Keystore **não** sai
         * (outra conta pode ter notas; o iOS também não apaga).
         */
        fun apagarDoUsuario(raiz: File, userId: String): Boolean {
            val pasta = pastaDoUsuario(raiz, userId)
            return !pasta.exists() || pasta.deleteRecursively()
        }

        /** Os 16 bytes do ponteiro (o UUID do arquivo). */
        fun ponteiroDe(id: UUID): ComprovanteCifrado =
            ComprovanteCifrado(
                ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array(),
            )

        /** O UUID do ponteiro; `null` se a coluna não guarda um ponteiro (16 bytes). */
        fun uuidDoPonteiro(ponteiro: ComprovanteCifrado): UUID? {
            if (ponteiro.bytes.size != 16) return null
            val buffer = ByteBuffer.wrap(ponteiro.bytes)
            return UUID(buffer.long, buffer.long)
        }

        /** `ENOSPC` em qualquer ponto da cadeia de causas. */
        internal fun ehDiscoCheio(erro: Throwable): Boolean =
            generateSequence(erro) { it.cause }.take(8).any { e ->
                val texto = e.message.orEmpty()
                texto.contains("ENOSPC") || texto.contains("No space left on device", ignoreCase = true)
            }
    }
}
