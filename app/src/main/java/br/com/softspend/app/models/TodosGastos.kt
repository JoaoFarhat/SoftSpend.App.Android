package br.com.softspend.app.models

import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

// A lógica pura de "Todos os gastos" (`TodosGastosView.swift` do iOS,
// docs/telas-android.md §4.1 e §7.7).

/** Filtro da lista (o chip escolhido). Vai na rota como `todos`, `sem_comprovante` ou `categoria:<NOME>`. */
sealed interface FiltroGastos {
    data object Todos : FiltroGastos
    data object SemComprovante : FiltroGastos
    data class PorCategoria(val categoria: Categoria) : FiltroGastos

    fun aceita(gasto: Gasto): Boolean = when (this) {
        Todos -> true
        SemComprovante -> !gasto.comprovanteAnexado
        is PorCategoria -> gasto.categoria == categoria
    }

    /** O texto da rota `todos_gastos?filtro=...`. */
    val naRota: String
        get() = when (this) {
            Todos -> "todos"
            SemComprovante -> "sem_comprovante"
            is PorCategoria -> "categoria:${categoria.valorServidor}"
        }

    companion object {
        /** Lê o argumento da rota; desconhecido ou vazio = "Todos". */
        fun daRota(texto: String?): FiltroGastos = when {
            texto == "sem_comprovante" -> SemComprovante
            texto != null && texto.startsWith("categoria:") ->
                Categoria.deValorServidor(texto.removePrefix("categoria:"))?.let { PorCategoria(it) } ?: Todos
            else -> Todos
        }
    }
}

/**
 * Um dia de "Todos os gastos" (`SecaoGastosDia` do iOS): o total do dia
 * **inteiro** contra a diária e só os gastos que passam no filtro.
 */
data class SecaoGastosDia(
    val data: LocalDate,
    val total: BigDecimal,
    val diaria: BigDecimal,
    val gastos: List<Gasto>,
) {
    val estourou: Boolean get() = diaria > BigDecimal.ZERO && total > diaria
    val passou: BigDecimal get() = BigDecimal.ZERO.max(total.subtract(diaria))

    /** "Terça, 23". */
    val titulo: String get() = "${diaDaSemana(data)}, ${data.dayOfMonth}"

    /** "80,00 de 450" (o "+38" do estouro vai à parte, em `estouro`). */
    val textoGasto: String get() = "${formatarValorSemSimbolo(total)} de ${valorCurtoSemSimbolo(diaria)}"

    /** "+38" quando passou da diária. */
    val textoPassou: String? get() = if (estourou) "+${valorCurtoSemSimbolo(passou)}" else null

    /** "Terça, 23: R$ 80,00 de R$ 450, passou R$ 38" (cabeçalho de acessibilidade). */
    val rotuloAcessivel: String
        get() {
            val base = "$titulo: ${formatarBRL(total)} de ${formatarBRLCurto(diaria)}"
            return if (estourou) "$base, passou ${formatarBRLCurto(passou)}" else base
        }
}

/** "450" ou "147,70": o valor curto, sem "R$". */
fun valorCurtoSemSimbolo(valor: BigDecimal): String = formatarBRLCurto(valor).replace("R$ ", "")

private val PT_BR = Locale.forLanguageTag("pt-BR")
private val MARCAS = Regex("\\p{M}+")

/** Minúsculas e sem acento: a comparação do `localizedStandardContains` do iOS. */
private fun normalizarBusca(texto: String): String =
    Normalizer.normalize(texto, Normalizer.Form.NFD)
        .replace(MARCAS, "")
        .lowercase(PT_BR)

/** O título contém o termo, ignorando maiúsculas e acentos. */
fun tituloContem(titulo: String, termo: String): Boolean = normalizarBusca(titulo).contains(normalizarBusca(termo))

/**
 * Seções da lista, do dia mais recente para o mais antigo; dentro do dia, do
 * gasto mais recente para o mais antigo. Dias sem gasto que passe no filtro (ou
 * na busca, pelo título, sem espaços nas pontas) ficam de fora. Duas linhas de
 * dia na mesma data (duplicata antiga) viram uma seção só.
 */
fun secoesTodosGastos(viagem: Viagem?, filtro: FiltroGastos, busca: String): List<SecaoGastosDia> {
    if (viagem == null) return emptyList()
    val porDia = LinkedHashMap<LocalDate, MutableList<Gasto>>()
    for (dia in viagem.dias) porDia.getOrPut(dia.data) { mutableListOf() }.addAll(dia.gastos)
    val termo = busca.trim()
    val termoNormalizado = normalizarBusca(termo)
    return porDia.keys.sortedDescending().mapNotNull { data ->
        val doDia = porDia[data].orEmpty()
        val visiveis = doDia
            .filter { filtro.aceita(it) && (termo.isEmpty() || normalizarBusca(it.titulo).contains(termoNormalizado)) }
            .sortedByDescending { it.criadoEm }
        if (visiveis.isEmpty()) {
            null
        } else {
            SecaoGastosDia(
                data = data,
                total = doDia.fold(BigDecimal.ZERO) { acc, g -> acc.add(g.valor) },
                diaria = viagem.diaria,
                gastos = visiveis,
            )
        }
    }
}

/** Quantos gastos vivos da viagem estão sem comprovante (o número do chip "Sem foto"; remoção pendente conta). */
fun contagemSemComprovante(viagem: Viagem?): Int =
    viagem?.dias.orEmpty().flatMap { it.gastos }.count { !it.comprovanteAnexado }

/** "Cuiabá · 20 a 25 de julho" (o subtítulo da barra); sem datas, só a cidade. [fuso]: o do `intervaloViagem`. */
fun subtituloViagem(viagem: Viagem, fuso: ZoneId): String {
    val cidade = nomeCidade(viagem.titulo)
    val datas = intervaloViagem(viagem, fuso) ?: return cidade
    return "$cidade · ${periodoPorExtenso(datas.first, datas.second)}"
}

/** A frase única do TalkBack da linha compacta: "{título}, {categoria}, {BRL}{, falta a foto}{, aguardando envio}". */
fun rotuloAcessivelLinhaCompacta(gasto: Gasto): String {
    val faltaFoto = if (!gasto.comprovanteAnexado) ", falta a foto" else ""
    val envio = gasto.estadoEnvio.rotuloAcessivel?.let { ", $it" } ?: ""
    return "${gasto.titulo}, ${gasto.categoria.nomeLocalizado}, ${formatarBRL(gasto.valor)}$faltaFoto$envio"
}
