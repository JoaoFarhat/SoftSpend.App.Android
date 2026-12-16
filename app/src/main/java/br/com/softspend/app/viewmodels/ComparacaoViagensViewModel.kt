package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.services.ComparacaoViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.tema.formatarBRL
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// Modelo da tela "Comparar viagens" (`ViewModels/ComparacaoViagensViewModel.swift`
// do iOS): monta os números prontos para a tela, sem Compose e sem rede — só
// o que já está no aparelho (docs/telas-dividir-e-comparar.md §2.3).
//
// Diferenças com o iOS: sem `chaveGrafico`/`chaveViagem` (o gráfico do
// Android é desenhado à mão e usa o `id` da viagem direto) e o aviso diz
// "neste celular" em vez de "neste iPhone".

private val CEM = BigDecimal(100)

/** Uma categoria da viagem com a parte inteira que a tela mostra. */
data class CategoriaDaComparacao(
    val categoria: Categoria,
    val valor: BigDecimal,
    val porcentagem: Int,
)

/** Segmento de uma barra empilhada do gráfico; o [valor] segue em [BigDecimal]. */
data class SegmentoComparacao(
    val viagemId: UUID,
    val categoria: Categoria,
    val valor: BigDecimal,
)

/** Uma viagem pronta para a tabela, para o gráfico e para o TalkBack. */
data class ViagemNaComparacao(
    val id: UUID,
    val titulo: String,
    val tituloCurto: String,
    val dias: Int,
    val gastoTotal: BigDecimal,
    val mediaPorDia: BigDecimal,
    val diasAcimaDaDiaria: Int,
    /** Na ordem fixa de [Categoria.entries], para as pilhas terem a mesma ordem. */
    val segmentos: List<SegmentoComparacao>,
    /** Em ordem decrescente de valor, para o texto de porcentagens. */
    val categorias: List<CategoriaDaComparacao>,
) {
    val textoDias: String
        get() = if (dias == 1) "1 dia" else "$dias dias"

    val textoDiasAcima: String
        get() = when (diasAcimaDaDiaria) {
            0 -> "Nenhum dia acima da diária"
            1 -> "1 dia acima da diária"
            else -> "$diasAcimaDaDiaria dias acima da diária"
        }

    /** "Alimentação 42% · Transporte 30%". As partes vêm do maior resto e somam 100. */
    val textoPorcentagens: String
        get() = categorias.joinToString(" · ") { "${it.categoria.nomeLocalizado} ${it.porcentagem}%" }

    /** A frase única lida pelo TalkBack (§2.2): total e média sempre entram. */
    val descricaoAcessivel: String
        get() {
            val acima = if (diasAcimaDaDiaria == 0) "n" + textoDiasAcima.drop(1) else textoDiasAcima
            var texto = "$tituloCurto, $textoDias, total ${formatarBRL(gastoTotal)}, " +
                "média ${formatarBRL(mediaPorDia)} por dia, $acima."
            categorias.firstOrNull()?.let { maior ->
                texto += " Maior categoria: ${maior.categoria.nomeLocalizado}, ${maior.porcentagem}%."
            }
            return texto
        }
}

/**
 * O que a tela precisa depois da leitura local: as viagens comparáveis e
 * quantas ficaram de fora por estarem incompletas neste aparelho.
 */
data class ModeloComparacaoViagens(
    val viagens: List<ViagemNaComparacao>,
    val incompletas: Int,
) {
    /** Comparação é entre pelo menos duas viagens; com 0 ou 1 a tela mostra o estado vazio. */
    val comparavel: Boolean get() = viagens.size >= 2

    val segmentos: List<SegmentoComparacao> get() = viagens.flatMap { it.segmentos }

    val avisoIncompletas: String?
        get() = when {
            incompletas <= 0 -> null
            incompletas == 1 ->
                "1 viagem ficou de fora porque os dados dela ainda não estão completos neste celular."
            else ->
                "$incompletas viagens ficaram de fora porque os dados delas ainda não estão completos neste celular."
        }

    fun viagem(id: UUID?): ViagemNaComparacao? = id?.let { procurado -> viagens.firstOrNull { it.id == procurado } }

    companion object {
        /**
         * Aplica primeiro a regra de dados completos e só depois o
         * [ComparacaoViagens.comparar]: uma viagem encerrada cuja soma dos
         * gastos vivos não bate com o `gasto_total` fica fora, com aviso, em
         * vez de mostrar uma média calculada sobre uma leitura incompleta.
         */
        fun montar(viagens: List<Viagem>, hoje: LocalDate): ModeloComparacaoViagens {
            val (incompletas, completas) =
                viagens.partition { ComparacaoViagens.viagemIncompletaParaComparacao(it, hoje) }
            val lista = ComparacaoViagens.comparar(completas, hoje).map { comparada ->
                val segmentos = Categoria.entries.mapNotNull { categoria ->
                    val valor = comparada.porCategoria[categoria]
                    if (valor == null || valor.signum() <= 0) null
                    else SegmentoComparacao(comparada.cicloId, categoria, valor)
                }
                val nome = nomeCidade(comparada.titulo)
                ViagemNaComparacao(
                    id = comparada.cicloId,
                    titulo = comparada.titulo,
                    tituloCurto = nome.ifEmpty { comparada.titulo },
                    dias = comparada.dias,
                    gastoTotal = comparada.gastoTotal,
                    mediaPorDia = comparada.mediaPorDia,
                    diasAcimaDaDiaria = comparada.diasAcimaDaDiaria,
                    segmentos = segmentos,
                    categorias = porcentagens(comparada.porCategoria, comparada.gastoTotal),
                )
            }
            return ModeloComparacaoViagens(lista, incompletas.size)
        }

        /**
         * Percentuais inteiros pelo método do maior resto: primeiro o chão de
         * cada parte; os pontos que faltam vão para os maiores restos, com
         * desempate pelo valor e depois pela ordem das categorias. Só
         * categorias com valor positivo entram; a soma final é 100.
         *
         * O resto é guardado como numerador exato (`valor × 100 − base × total`):
         * como o denominador é o mesmo [total] para todas, comparar os
         * numeradores é comparar os restos, sem divisão que não termina.
         */
        fun porcentagens(porCategoria: Map<Categoria, BigDecimal>, total: BigDecimal): List<CategoriaDaComparacao> {
            if (total.signum() <= 0) return emptyList()

            data class Bruta(val categoria: Categoria, val valor: BigDecimal, val base: Int, val resto: BigDecimal)

            val brutas = Categoria.entries.mapNotNull { categoria ->
                val valor = porCategoria[categoria]
                if (valor == null || valor.signum() <= 0) return@mapNotNull null
                val centuplo = valor.multiply(CEM)
                val base = centuplo.divide(total, 0, RoundingMode.DOWN)
                Bruta(categoria, valor, base.intValueExact(), centuplo.subtract(base.multiply(total)))
            }
            if (brutas.isEmpty()) return emptyList()

            val faltam = 100 - brutas.sumOf { it.base }
            val extras = HashMap<Categoria, Int>()
            if (faltam > 0) {
                val porMaiorResto = brutas.sortedWith(
                    compareByDescending<Bruta> { it.resto }
                        .thenByDescending { it.valor }
                        .thenBy { it.categoria.ordinal },
                )
                for (indice in 0 until faltam) {
                    val categoria = porMaiorResto[indice % porMaiorResto.size].categoria
                    extras[categoria] = (extras[categoria] ?: 0) + 1
                }
            }

            return brutas
                .map { CategoriaDaComparacao(it.categoria, it.valor, it.base + (extras[it.categoria] ?: 0)) }
                .sortedWith(
                    compareByDescending<CategoriaDaComparacao> { it.valor }
                        .thenByDescending { it.porcentagem }
                        .thenBy { it.categoria.ordinal },
                )
        }
    }
}

/** Estado da tela, separado para os testes compararem o erro sem depender da tela. */
sealed interface EstadoComparacaoViagens {
    data object Carregando : EstadoComparacaoViagens
    data class Erro(val mensagem: String) : EstadoComparacaoViagens
    data class Pronto(val modelo: ModeloComparacaoViagens) : EstadoComparacaoViagens
}

/**
 * O ViewModel de "Comparar viagens". Lê só o que já está no aparelho
 * ([Repositorio.observarViagens]); **não** chama `atualizar()` nem nada de
 * rede. A lista acompanha o banco e a virada do dia. Sem log de título ou
 * valor (`AGENTS.md`).
 */
class ComparacaoViagensViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
) : ViewModel() {

    private val _estado = MutableStateFlow<EstadoComparacaoViagens>(EstadoComparacaoViagens.Carregando)
    val estado: StateFlow<EstadoComparacaoViagens> = _estado.asStateFlow()

    private val _selecionada = MutableStateFlow<UUID?>(null)
    val selecionada: StateFlow<UUID?> = _selecionada.asStateFlow()

    private var leitura: Job? = null

    init {
        carregar()
    }

    /** Depois de um erro de leitura, tenta ler de novo. */
    fun tentarDeNovo() {
        carregar()
    }

    private fun carregar() {
        leitura?.cancel()
        _estado.value = EstadoComparacaoViagens.Carregando
        leitura = viewModelScope.launch {
            try {
                combine(repositorio.observarViagens(), relogio.hoje) { viagens, hoje ->
                    ModeloComparacaoViagens.montar(viagens, hoje)
                }.collect { modelo ->
                    val atual = _selecionada.value
                    if (atual != null && modelo.viagem(atual) == null) _selecionada.value = null
                    _estado.value = EstadoComparacaoViagens.Pronto(modelo)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _selecionada.value = null
                _estado.value = EstadoComparacaoViagens.Erro(MENSAGEM_ERRO_LEITURA)
            }
        }
    }

    /** Barra ou linha tocada: a primeira vez destaca; repetir tira o destaque. */
    fun alternarSelecao(id: UUID) {
        _selecionada.value = if (_selecionada.value == id) null else id
    }

    /** 1 sem seleção e para a selecionada; 0,4 para as outras. */
    fun opacidade(id: UUID): Float {
        val atual = _selecionada.value ?: return 1f
        return if (atual == id) 1f else 0.4f
    }

    companion object {
        const val MENSAGEM_ERRO_LEITURA = "Não foi possível ler suas viagens agora. Tente de novo."
    }
}
