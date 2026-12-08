package br.com.softspend.app.services

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * Validação do arquivo da fatura no aparelho, antes de qualquer envio (o
 * `ArquivoFatura` de `ImportarFaturaViewModel.swift` do iOS;
 * docs/comprovante-android.md §9.2): o tipo vem da **extensão do nome** e o
 * tamanho é conferido aqui; o conteúdo quem confere é o servidor.
 *
 * Os bytes ficam só em memória (nunca vão para disco, cache ou log).
 */
object ArquivoFatura {
    enum class Tipo(val mime: String) {
        PDF("application/pdf"),

        /** OFX não tem tipo oficial: vai como binário, como no iOS. */
        OFX("application/octet-stream"),
        CSV("text/csv"),
    }

    /** Os erros do iOS, com a mesma frase ([message]). */
    sealed class Erro(mensagem: String) : Exception(mensagem) {
        data object Ilegivel : Erro("Não foi possível ler o arquivo escolhido.")

        data object Vazio : Erro("O arquivo está vazio.")

        data object TipoInvalido : Erro("Formato não reconhecido. Envie a fatura em PDF, OFX ou CSV.")

        data class MuitoGrande(val limiteMB: Int) : Erro("O arquivo passa do tamanho máximo ($limiteMB MB).")
    }

    /** O arquivo lido e validado. */
    class Aberto(val dados: ByteArray, val tipo: Tipo, val nome: String) {
        override fun toString(): String = "ArquivoFatura.Aberto(tipo=$tipo, ***)"
    }

    const val TAMANHO_MAXIMO_PDF = 10 * 1024 * 1024
    const val TAMANHO_MAXIMO_TEXTO = 2 * 1024 * 1024

    /**
     * Os tipos do seletor do sistema (`OpenDocument`). OFX não tem tipo oficial
     * (alguns apps entregam como `application/x-ofx`, outros como binário ou
     * texto): a validação de verdade é a extensão.
     */
    val TIPOS_DO_SELETOR = arrayOf(
        "application/pdf",
        "text/csv",
        "text/comma-separated-values",
        "text/plain",
        "application/x-ofx",
        "application/octet-stream",
    )

    /** O tipo e o limite de bytes pela extensão; `null` = formato não aceito. */
    fun tipoELimite(nomeArquivo: String): Pair<Tipo, Int>? =
        when (nomeArquivo.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "pdf" -> Tipo.PDF to TAMANHO_MAXIMO_PDF
            "ofx" -> Tipo.OFX to TAMANHO_MAXIMO_TEXTO
            "csv" -> Tipo.CSV to TAMANHO_MAXIMO_TEXTO
            else -> null
        }

    /**
     * Extensão + tamanho, sem abrir o conteúdo (o `validar` do iOS, na mesma
     * ordem: vazio, tipo, tamanho). No limite passa.
     */
    fun validar(dados: ByteArray, nomeArquivo: String): Tipo {
        if (dados.isEmpty()) throw Erro.Vazio
        val (tipo, limite) = tipoELimite(nomeArquivo) ?: throw Erro.TipoInvalido
        if (dados.size > limite) throw Erro.MuitoGrande(limite / (1024 * 1024))
        return tipo
    }

    /**
     * Lê no máximo [maximo] bytes de [entrada]: um arquivo enorme não estoura
     * a memória (quem chama pede o limite + 1 para saber que passou).
     */
    fun lerAteLimite(entrada: InputStream, maximo: Int): ByteArray {
        val saida = ByteArrayOutputStream(minOf(maximo, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < maximo) {
            val lidos = entrada.read(buffer, 0, minOf(buffer.size, maximo - total))
            if (lidos < 0) break
            saida.write(buffer, 0, lidos)
            total += lidos
        }
        return saida.toByteArray()
    }

    /**
     * Lê o arquivo escolhido no seletor pelo [ContentResolver] (nunca por
     * caminho) e valida. O nome vem de `OpenableColumns.DISPLAY_NAME`. Lê até
     * o limite do tipo + 1 byte; com extensão desconhecida, só 1 byte (para
     * distinguir "vazio" de "formato não reconhecido", na ordem do iOS).
     * Falha de leitura vira [Erro.Ilegivel].
     */
    fun abrir(resolvedor: ContentResolver, uri: Uri): Aberto {
        val nomeLido: String? = try {
            nomeDoArquivo(resolvedor, uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val nome = nomeLido ?: uri.lastPathSegment.orEmpty()
        val limite = tipoELimite(nome)?.second ?: 0
        val dados = try {
            resolvedor.openInputStream(uri)?.use { lerAteLimite(it, limite + 1) } ?: throw Erro.Ilegivel
        } catch (e: Erro) {
            throw e
        } catch (e: IOException) {
            throw Erro.Ilegivel
        } catch (e: SecurityException) {
            throw Erro.Ilegivel
        } catch (e: IllegalArgumentException) {
            throw Erro.Ilegivel
        }
        return Aberto(dados, validar(dados, nome), nome)
    }

    private fun nomeDoArquivo(resolvedor: ContentResolver, uri: Uri): String? =
        resolvedor.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val coluna = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (coluna >= 0 && cursor.moveToFirst()) cursor.getString(coluna) else null
        }
}
