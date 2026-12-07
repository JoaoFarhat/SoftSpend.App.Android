package br.com.softspend.app.models

import br.com.softspend.app.tema.formatarBRLCurto
import java.math.BigDecimal
import java.text.Normalizer

// Lógica pura do Fechar viagem (docs/telas-android.md §4.1 e §7.4):
// `fraseFechamento` do `FecharViagemView.swift` e `nomeArquivoExportacao` do
// `CiclosViewModel.swift` do iOS.

/** Formato do relatório (`ExportFormato` do iOS): o valor vai no `?formato=` do export. */
enum class FormatoExportacao(val valor: String, val extensao: String, val mime: String) {
    PDF("pdf", "pdf", "application/pdf"),
    CSV("csv", "csv", "text/csv"),
}

/** "Sobrou R$ 315,40. Um dia passou da diária." — a frase do resumo de Fechar viagem. */
fun fraseFechamento(gasto: BigDecimal, total: BigDecimal, diasEstourados: Int): String {
    val sobra = total.subtract(gasto)
    val saldo = when {
        sobra.signum() > 0 -> "Sobrou ${formatarBRLCurto(sobra)}."
        sobra.signum() < 0 -> "Passou ${formatarBRLCurto(sobra.negate())} do total."
        else -> "Gastou o total certinho."
    }
    val dias = when (diasEstourados) {
        0 -> "Nenhum dia passou da diária."
        1 -> "Um dia passou da diária."
        else -> "$diasEstourados dias passaram da diária."
    }
    return "$saldo $dias"
}

/**
 * Nome do arquivo do relatório. O título pode ter "/" (viraria subpasta) e
 * pode ser comprido demais para um nome de arquivo: só letra, número, "-" e
 * "_" ficam, o resto vira "-"; repetições e pontas são aparadas e o nome é
 * cortado em 60 caracteres, com "viagem" quando nada sobra.
 *
 * O título é normalizado (NFC) antes: um "ã" digitado como "a" + til
 * combinante conta como uma letra só, como o `Character` do Swift.
 */
fun nomeArquivoExportacao(titulo: String, formato: FormatoExportacao): String {
    val normalizado = Normalizer.normalize(titulo, Normalizer.Form.NFC)
    val nome = StringBuilder()
    var ultimoFoiTraco = false
    var i = 0
    while (i < normalizado.length) {
        val ponto = normalizado.codePointAt(i)
        i += Character.charCount(ponto)
        val valido = Character.isLetter(ponto) || Character.isDigit(ponto) ||
            ponto == '-'.code || ponto == '_'.code
        val saida = if (valido) ponto else '-'.code
        if (saida == '-'.code && ultimoFoiTraco) continue
        ultimoFoiTraco = saida == '-'.code
        nome.appendCodePoint(saida)
    }
    val aparado = nome.toString().trim('-')
    // Corta em 60 pontos de código (nunca no meio de um par substituto).
    val cortado = if (aparado.codePointCount(0, aparado.length) > LIMITE_NOME) {
        aparado.substring(0, aparado.offsetByCodePoints(0, LIMITE_NOME))
    } else {
        aparado
    }
    return "relatorio_${cortado.ifEmpty { "viagem" }}.${formato.extensao}"
}

private const val LIMITE_NOME = 60

/** Título do diálogo de pendências do exportar (§7.4, passo 3). */
fun textoPendenciasExportacao(quantidade: Int): String =
    if (quantidade == 1) {
        "1 alteração ainda não foi enviada e fica fora do relatório"
    } else {
        "$quantidade alterações ainda não foram enviadas e ficam fora do relatório"
    }

/** "1 gasto com comprovante" / "N gastos com comprovante" (checklist do Fechar viagem). */
fun textoGastosComComprovante(quantidade: Int): String =
    if (quantidade == 1) "1 gasto com comprovante" else "$quantidade gastos com comprovante"
