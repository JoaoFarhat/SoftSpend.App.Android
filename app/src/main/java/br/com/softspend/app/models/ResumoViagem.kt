package br.com.softspend.app.models

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

// `Tema/ResumoViagem.swift` do iOS (docs/telas-android.md §4.1). Datas de
// calendário em [LocalDate], dinheiro em [BigDecimal] (`compareTo`, nunca
// `equals`). O dia da viagem não tem fuso; o fuso só entra, explícito e sem
// valor padrão, para ler o `criadoEm` (um instante) quando a viagem não
// tem dias e o intervalo sai do `periodo` (docs/fuso-horario.md §3).

private val PT_BR = Locale.forLanguageTag("pt-BR")
private val ZERO = BigDecimal.ZERO
private val MARCAS = Regex("\\p{M}+")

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
class ResumoViagem(viagem: Viagem?, hoje: LocalDate) {
    val estado: EstadoViagem
    val dias: List<DiaResumo>
    val diaria: BigDecimal
    val total: BigDecimal
    val gastoTotal: BigDecimal
    /** Saldo previsto no fim pela `previsaoDoFim`; `null` fora das regras dela. */
    val saldoPrevisto: BigDecimal?
    val gastoHoje: BigDecimal
    val semComprovante: List<Gasto>
    val diasEstourados: Int

    val livreHoje: BigDecimal get() = diaria.subtract(gastoHoje)

    init {
        val intervalo = viagem?.let { intervaloDosDias(it) }
        if (viagem == null || intervalo == null) {
            estado = EstadoViagem.SemViagem; dias = emptyList()
            diaria = ZERO; total = ZERO; gastoTotal = ZERO; saldoPrevisto = null; gastoHoje = ZERO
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
            saldoPrevisto = previsaoDoFim(lista.map { it.data to it.gasto }, viagem.valorTotal, hoje)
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
 * [Viagem.periodo] ("dd/MM - dd/MM"), com o ano escolhido a partir do
 * `criadoEm` lido no [fuso] (quem chama passa o `fusoDoCelular()`).
 */
fun intervaloViagem(
    viagem: Viagem,
    fuso: ZoneId,
): Pair<LocalDate, LocalDate>? =
    intervaloDosDias(viagem) ?: intervaloDoPeriodo(viagem.periodo, viagem.criadoEm, fuso)

/**
 * O `periodo` ("dd/MM - dd/MM") em datas (o fallback do [intervaloViagem]
 * para viagem sem dias vivos). Testa os anos do [criadoEm] lido no [fuso]
 * menos 1, igual e mais 1, e fica com o cuja ida está mais perto do dia do
 * [criadoEm]; no empate, com o mais novo. Data inválida pula o ano.
 */
fun intervaloDoPeriodo(periodo: String, criadoEm: Instant, fuso: ZoneId): Pair<LocalDate, LocalDate>? {
    val partes = periodo.split("-").map { it.trim() }
    if (partes.size != 2) return null
    fun diaMes(texto: String): MonthDay? {
        val p = texto.split("/").mapNotNull { it.toIntOrNull() }
        if (p.size != 2) return null
        return runCatching { MonthDay.of(p[1], p[0]) }.getOrNull()
    }
    fun data(diaMes: MonthDay, ano: Int): LocalDate? =
        runCatching { LocalDate.of(ano, diaMes.monthValue, diaMes.dayOfMonth) }.getOrNull()

    val idaDigitada = diaMes(partes[0]) ?: return null
    val voltaDigitada = diaMes(partes[1]) ?: return null
    val diaDaCriacao = criadoEm.atZone(fuso).toLocalDate()
    val anoDaCriacao = diaDaCriacao.year
    var melhor: Triple<Int, LocalDate, LocalDate>? = null
    var melhorDistancia = Long.MAX_VALUE
    for (ano in listOf(anoDaCriacao - 1, anoDaCriacao, anoDaCriacao + 1)) {
        val ida = data(idaDigitada, ano) ?: continue
        val anoDaVolta = if (voltaDigitada < idaDigitada) ano + 1 else ano
        val volta = data(voltaDigitada, anoDaVolta) ?: continue
        val distancia = abs(ChronoUnit.DAYS.between(diaDaCriacao, ida))
        val atual = melhor
        if (atual == null || distancia < melhorDistancia || (distancia == melhorDistancia && ano > atual.first)) {
            melhor = Triple(ano, ida, volta)
            melhorDistancia = distancia
        }
    }
    return melhor?.let { it.second to it.third }
}

/**
 * A viagem reduzida ao que a escolha do início precisa (o `observarIntervalos`
 * do DAO): id, `criadoEm` e o `intervaloViagem` já resolvido — sem dias nem
 * gastos, para a escolha não arrastar o histórico inteiro.
 */
data class IntervaloDeViagem(
    val id: UUID,
    val criadoEm: Instant,
    /** `null` = sem dias vivos e `periodo` ilegível (não entra na escolha). */
    val intervalo: Pair<LocalDate, LocalDate>?,
    /** O papel de quem está logado; o início não usa, o destino dos atalhos usa. */
    val papel: String = PapelNaViagem.DONO,
)

/**
 * O `cicloDoInicio` sobre os intervalos: a que contém hoje (em sobreposição,
 * a que começou primeiro); senão a próxima; senão a última encerrada —
 * devolvendo o **id**, sem montar dias nem gastos.
 */
fun cicloIdDoInicio(intervalos: List<IntervaloDeViagem>, hoje: LocalDate): UUID? {
    val comIntervalo = intervalos.mapNotNull { v -> v.intervalo?.let { Triple(v, it.first, it.second) } }
    comIntervalo.filter { it.second <= hoje && hoje <= it.third }
        .minWithOrNull { a, b -> if (comecouAntes(a.first.criadoEm, a.second, b.first.criadoEm, b.second)) -1 else 1 }
        ?.let { return it.first.id }
    comIntervalo.filter { it.second > hoje }.minByOrNull { it.second }?.let { return it.first.id }
    return comIntervalo.maxByOrNull { it.third }?.first?.id
}

const val DIAS_PROXIMA_DO_PAINEL = 2

/**
 * A viagem que o painel também guarda para a virada: a primeira que passa do
 * fim da [cicloAtualId] e começa até [DIAS_PROXIMA_DO_PAINEL] dias depois
 * desse fim. Uma sobreposta também vale — sem ela o widget ficaria preso na
 * viagem que acabou.
 */
fun cicloIdProximoDoPainel(intervalos: List<IntervaloDeViagem>, cicloAtualId: UUID?): UUID? {
    if (cicloAtualId == null) return null
    val comIntervalo = intervalos.mapNotNull { v -> v.intervalo?.let { Triple(v, it.first, it.second) } }
    val atual = comIntervalo.firstOrNull { it.first.id == cicloAtualId } ?: return null
    val fimAtual = atual.third
    val limite = fimAtual.plusDays(DIAS_PROXIMA_DO_PAINEL.toLong())
    val ordem = compareBy<Triple<IntervaloDeViagem, LocalDate, LocalDate>> { it.second }
        .thenBy { it.first.criadoEm }
        .thenBy { it.first.id }
    return comIntervalo
        .filter { it.first.id != cicloAtualId && it.third > fimAtual && it.second <= limite }
        .minWithOrNull(ordem)
        ?.first?.id
}

/** A [cicloIdProximoDoPainel] sobre viagens inteiras, para quem já tem a lista. */
fun proximaViagemDoPainel(viagens: List<Viagem>, atual: Viagem?, fuso: ZoneId): Viagem? {
    val id = cicloIdProximoDoPainel(
        viagens.map { IntervaloDeViagem(it.id, it.criadoEm, intervaloViagem(it, fuso), it.papel) },
        atual?.id,
    )
    return viagens.firstOrNull { it.id == id }
}

/**
 * A viagem que o início mostra: a que contém hoje (em sobreposição, a que
 * começou primeiro); senão a próxima; senão a última encerrada.
 */
fun cicloDoInicio(viagens: List<Viagem>, hoje: LocalDate, fuso: ZoneId): Viagem? {
    val id = cicloIdDoInicio(
        viagens.map { IntervaloDeViagem(it.id, it.criadoEm, intervaloViagem(it, fuso), it.papel) },
        hoje,
    )
    return viagens.firstOrNull { it.id == id }
}

/** Ordem da sobreposição: primeiro dia mais antigo; no empate, a criada antes. */
fun comecouAntes(a: Viagem, iniA: LocalDate, que: Viagem, iniB: LocalDate): Boolean =
    comecouAntes(a.criadoEm, iniA, que.criadoEm, iniB)

/** O mesmo desempate pelos `criadoEm` crus (a escolha leve do início, `cicloIdDoInicio`). */
fun comecouAntes(criadoA: Instant, iniA: LocalDate, criadoB: Instant, iniB: LocalDate): Boolean =
    if (iniA != iniB) iniA < iniB else criadoA < criadoB

/**
 * Ordem da sobreposição nos atalhos: a viagem que não é de convidado vence a
 * de convidado; entre duas do mesmo tipo vale o [comecouAntes]. Devolve
 * `true` quando a primeira das duas viagens é a escolhida.
 */
fun vencePrimeiro(
    papelA: String,
    criadoA: Instant,
    iniA: LocalDate,
    papelB: String,
    criadoB: Instant,
    iniB: LocalDate,
): Boolean {
    val convidadoA = papelA == PapelNaViagem.CONVIDADO
    val convidadoB = papelB == PapelNaViagem.CONVIDADO
    if (convidadoA != convidadoB) return !convidadoA
    return comecouAntes(criadoA, iniA, criadoB, iniB)
}

fun <T> ordemDosAtalhos(
    papel: (T) -> String,
    criadoEm: (T) -> Instant,
    inicio: (T) -> LocalDate,
): Comparator<T> = Comparator { a, b ->
    when {
        vencePrimeiro(
            papel(a), criadoEm(a), inicio(a),
            papel(b), criadoEm(b), inicio(b),
        ) -> -1
        vencePrimeiro(
            papel(b), criadoEm(b), inicio(b),
            papel(a), criadoEm(a), inicio(a),
        ) -> 1
        else -> 0
    }
}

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
        .replace(MARCAS, "")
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
        inicio.year == fim.year && inicio.month == fim.month -> "${inicio.dayOfMonth} a ${diaPorExtenso(fim)}"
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

fun gruposViagens(viagens: List<Viagem>, agora: Viagem?, hoje: LocalDate, fuso: ZoneId): GruposViagens {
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
