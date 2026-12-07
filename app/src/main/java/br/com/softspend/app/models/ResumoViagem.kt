package br.com.softspend.app.models

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// `Tema/ResumoViagem.swift` do iOS (docs/telas-android.md §4.1). Datas de
// calendário em [LocalDate], dinheiro em [BigDecimal] (`compareTo`, nunca
// `equals`). O fuso entra por parâmetro para os testes.

private val PT_BR = Locale.forLanguageTag("pt-BR")
private val ZERO = BigDecimal.ZERO

/** Um dia da viagem, já com os valores derivados para as barras. */
data class DiaResumo(
    val data: LocalDate,
    val gasto: BigDecimal,
    val diaria: BigDecimal,
    val ehHoje: Boolean,
    val futuro: Boolean,
) {
    val passou: BigDecimal get() = ZERO.max(gasto.subtract(diaria))

    /** Sem diária (0) não há estouro, como em `SecaoGastosDia`. */
    val estourou: Boolean get() = diaria > ZERO && gasto > diaria

    /** gasto / diária, limitado a 0...1.25. Vale 0 quando a diária é zero. */
    val proporcao: Double get() {
        if (diaria <= ZERO) return 0.0
        val p = gasto.divide(diaria, 10, RoundingMode.HALF_UP).toDouble()
        return p.coerceIn(0.0, 1.25)
    }
}

sealed interface EstadoViagem {
    data object SemViagem : EstadoViagem
    data class Antes(val diasFaltando: Int) : EstadoViagem
    data class Durante(val dia: Int, val de: Int) : EstadoViagem
    data object Encerrada : EstadoViagem
}

/**
 * O que a passagem e o início mostram (`ResumoViagem` do iOS). Recebe as
 * viagens já no formato de domínio; os dias são contínuos do primeiro ao
 * último dia com dados.
 */
class ResumoViagem(viagem: Viagem?, hoje: LocalDate, fuso: ZoneId = ZoneId.systemDefault()) {
    val estado: EstadoViagem
    val dias: List<DiaResumo>
    val diaria: BigDecimal
    val total: BigDecimal
    val gastoTotal: BigDecimal
    val gastoHoje: BigDecimal
    val semComprovante: List<Gasto>
    val diasEstourados: Int

    val livreHoje: BigDecimal get() = diaria.subtract(gastoHoje)

    init {
        val intervalo = viagem?.let { intervaloDosDias(it) }
        if (viagem == null || intervalo == null) {
            estado = EstadoViagem.SemViagem; dias = emptyList()
            diaria = ZERO; total = ZERO; gastoTotal = ZERO; gastoHoje = ZERO
            semComprovante = emptyList(); diasEstourados = 0
        } else {
            val porDia = HashMap<LocalDate, MutableList<Gasto>>()
            for (dia in viagem.dias) porDia.getOrPut(dia.data) { mutableListOf() }.addAll(dia.gastos)

            val lista = ArrayList<DiaResumo>()
            var cursor = intervalo.first
            while (cursor <= intervalo.second) {
                lista.add(
                    DiaResumo(
                        data = cursor,
                        gasto = (porDia[cursor] ?: emptyList()).fold(ZERO) { acc, g -> acc.add(g.valor) },
                        diaria = viagem.diaria,
                        ehHoje = cursor == hoje,
                        futuro = cursor > hoje,
                    ),
                )
                cursor = cursor.plusDays(1)
            }
            estado = when {
                hoje < intervalo.first -> EstadoViagem.Antes(ChronoUnit.DAYS.between(hoje, intervalo.first).toInt())
                hoje > intervalo.second -> EstadoViagem.Encerrada
                else -> EstadoViagem.Durante(ChronoUnit.DAYS.between(intervalo.first, hoje).toInt() + 1, lista.size)
            }
            dias = lista
            diaria = viagem.diaria
            total = viagem.valorTotal
            gastoTotal = lista.fold(ZERO) { acc, d -> acc.add(d.gasto) }
            gastoHoje = lista.firstOrNull { it.ehHoje }?.gasto ?: ZERO
            diasEstourados = lista.count { it.estourou }
            // Mesma regra de Todos os gastos e Fechar viagem (remoção pendente conta).
            semComprovante = porDia.keys.sorted().flatMap { porDia[it] ?: emptyList() }.filter { !it.comprovanteAnexado }
        }
    }
}

/** Intervalo (primeiro ao último dia) só pelos dias vivos da viagem; `null` sem dias. */
private fun intervaloDosDias(viagem: Viagem): Pair<LocalDate, LocalDate>? {
    val datas = viagem.dias.map { it.data }
    val ini = datas.minOrNull() ?: return null
    return ini to (datas.maxOrNull() ?: ini)
}

private val formatoPeriodo = DateTimeFormatter.ofPattern("dd/MM")

/**
 * Primeiro e último dia da viagem: pelos dias dela; sem dias carregados, pelo
 * [Viagem.periodo] ("dd/MM - dd/MM"), no ano em que a viagem foi criada.
 */
fun intervaloViagem(
    viagem: Viagem,
    fuso: ZoneId = ZoneId.systemDefault(),
): Pair<LocalDate, LocalDate>? {
    intervaloDosDias(viagem)?.let { return it }
    val partes = viagem.periodo.split("-").map { it.trim() }
    if (partes.size != 2) return null
    val ano = viagem.criadoEm.atZone(fuso).year
    fun data(texto: String, ano: Int): LocalDate? = try {
        LocalDate.parse("$texto/$ano", DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    } catch (e: Exception) { null }
    val ini = data(partes[0], ano) ?: return null
    var fim = data(partes[1], ano) ?: return null
    if (fim < ini) data(partes[1], ano + 1)?.let { fim = it }
    return ini to fim
}

/**
 * A viagem que o início mostra: a que contém hoje (em sobreposição, a que
 * começou primeiro); senão a próxima; senão a última encerrada.
 */
fun cicloDoInicio(viagens: List<Viagem>, hoje: LocalDate, fuso: ZoneId = ZoneId.systemDefault()): Viagem? {
    val comIntervalo = viagens.mapNotNull { v -> intervaloViagem(v, fuso)?.let { Triple(v, it.first, it.second) } }
    comIntervalo.filter { it.second <= hoje && hoje <= it.third }
        .minWithOrNull { a, b -> if (comecouAntes(a.first, a.second, b.first, b.second)) -1 else 1 }
        ?.let { return it.first }
    comIntervalo.filter { it.second > hoje }.minByOrNull { it.second }?.let { return it.first }
    return comIntervalo.maxByOrNull { it.third }?.first
}

/** Ordem da sobreposição: primeiro dia mais antigo; no empate, a criada antes. */
fun comecouAntes(a: Viagem, iniA: LocalDate, que: Viagem, iniB: LocalDate): Boolean =
    if (iniA != iniB) iniA < iniB else a.criadoEm < que.criadoEm

object ValoresViagem {
    /** Diária = total / dias, arredondada a 2 casas (`HALF_UP`). `dias <= 0` devolve 0. */
    fun diaria(total: BigDecimal, dias: Int): BigDecimal =
        if (dias <= 0) ZERO else total.divide(BigDecimal(dias), 2, RoundingMode.HALF_UP)

    fun total(diaria: BigDecimal, dias: Int): BigDecimal =
        if (dias <= 0) ZERO else diaria.multiply(BigDecimal(dias))
}

/** Código de 3 letras da cidade: sem acento, maiúsculas, ignorando ", UF". */
fun codigoCidade(titulo: String): String {
    val cidade = titulo.split(",", limit = 2).first()
    val letras = Normalizer.normalize(cidade, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")
        .filter { it.isLetter() }
        .uppercase(PT_BR)
    return if (letras.isEmpty()) "---" else letras.take(3)
}

/** "Cuiabá" a partir de "Cuiabá, MT". */
fun nomeCidade(titulo: String): String =
    titulo.split(",", limit = 2).first().trim()

/** "20 a 25 de julho"; "28 de julho a 2 de agosto"; "20 de julho" para um dia só. */
fun periodoPorExtenso(inicio: LocalDate, fim: LocalDate): String =
    when {
        inicio == fim -> diaPorExtenso(inicio)
        inicio.month == fim.month -> "${inicio.dayOfMonth} a ${diaPorExtenso(fim)}"
        else -> "${diaPorExtenso(inicio)} a ${diaPorExtenso(fim)}"
    }

/** "21 de julho", sempre em português. */
fun diaPorExtenso(data: LocalDate): String =
    data.format(DateTimeFormatter.ofPattern("d 'de' MMMM", PT_BR))

private val NOMES_DA_SEMANA = listOf("Segunda", "Terça", "Quarta", "Quinta", "Sexta", "Sábado", "Domingo")

/**
 * "Sexta", sempre em português e sem "-feira" (`diaDaSemana` do
 * `AvisoDiaria.swift` do iOS, que o cabeçalho de Todos os gastos usa).
 */
fun diaDaSemana(data: LocalDate): String = NOMES_DA_SEMANA[data.dayOfWeek.value - 1]

/** "Quarta, 23/07": a opção do menu "Data" do Lançar (`diaComSemana` do iOS). */
fun diaComSemana(data: LocalDate): String = "${diaDaSemana(data)}, ${dataCurta(data)}"

/** "13/11" em pt-BR. */
fun dataCurta(data: LocalDate): String = data.format(formatoPeriodo.withLocale(PT_BR))

/**
 * Viagens fora do "Agora" (`gruposViagens` do `ViagensView.swift`): as
 * próximas da mais perto para a mais longe; as anteriores da mais recente
 * para a mais antiga (sem datas, no fim, na ordem que vieram).
 */
data class GruposViagens(val proximas: List<Viagem>, val anteriores: List<Viagem>)

fun gruposViagens(viagens: List<Viagem>, agora: Viagem?, hoje: LocalDate, fuso: ZoneId = ZoneId.systemDefault()): GruposViagens {
    val outras = viagens.filter { it.id != agora?.id }
        .map { it to intervaloViagem(it, fuso) }
    val proximas = outras.filter { (it.second?.first ?: LocalDate.MIN) > hoje }
        .sortedBy { it.second!!.first }.map { it.first }
    val anteriores = outras.filter { (it.second?.first ?: LocalDate.MIN) <= hoje }
        .mapIndexed { i, p -> Triple(i, p.first, p.second) }
        .sortedWith { a, b ->
            when {
                a.third != null && b.third != null -> if (a.third!!.first == b.third!!.first) a.first - b.first else b.third!!.first.compareTo(a.third!!.first)
                a.third != null -> -1
                b.third != null -> 1
                else -> a.first - b.first
            }
        }
        .map { it.second }
    return GruposViagens(proximas, anteriores)
}
