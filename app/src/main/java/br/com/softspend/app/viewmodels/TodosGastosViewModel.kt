package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FiltroGastos
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.SecaoGastosDia
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.contagemSemComprovante
import br.com.softspend.app.models.secoesTodosGastos
import br.com.softspend.app.models.subtituloViagem
import br.com.softspend.app.services.LimiteTexto
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.fusoDoCelular
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela Todos os gastos desenha (§7.7). */
data class EstadoTodosGastos(
    val viagem: Viagem? = null,
    val filtro: FiltroGastos = FiltroGastos.Todos,
    val busca: String = "",
    val secoes: List<SecaoGastosDia> = emptyList(),
    /** O número do chip "Sem foto (N)": a viagem inteira, sem filtro nem busca. */
    val semFoto: Int = 0,
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    val erro: MensagemDeErro? = null,
) {
    /** "Cuiabá · 20 a 25 de julho"; `null` sem viagem. */
    val subtitulo: String? get() = viagem?.let { subtituloViagem(it, fusoDoCelular()) }

    val categoriaEscolhida: Categoria? get() = (filtro as? FiltroGastos.PorCategoria)?.categoria

    /** "Nenhum gasto encontrado" com busca; "Nenhum gasto aqui" sem gastos ou com filtro sem resultado. */
    val textoVazio: String get() = if (busca.isEmpty()) "Nenhum gasto aqui" else "Nenhum gasto encontrado"
}

/**
 * O ViewModel de Todos os gastos (`TodosGastosView.swift` do iOS). Sem
 * `cicloId` mostra a viagem do Início (a raiz da aba Gastos); com ele, aquela
 * viagem (Detalhe da viagem, "Resolver" do Fechar viagem). Filtro e busca vão
 * para o [SavedStateHandle] (girar a tela não perde).
 */
class TodosGastosViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
    private val salvo: SavedStateHandle,
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(
        EstadoTodosGastos(
            filtro = FiltroGastos.daRota(salvo.get<String>(ARG_FILTRO)),
            busca = salvo.get<String>(K_BUSCA).orEmpty(),
        ),
    )
    val estado: StateFlow<EstadoTodosGastos> = _estado.asStateFlow()

    private var leitura: Job? = null

    init {
        coletarViagem()
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        coletarViagem()
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun coletarViagem() {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            fonte()
                .capturarErroDeLeitura {
                    _estado.update {
                        it.copy(carregando = false, leituraFalhou = true, erro = ERRO_LER_DADOS)
                    }
                }
                .collect { viagem -> _estado.update { recalcular(it.copy(viagem = viagem, carregando = false)) } }
        }
    }

    private fun fonte(): Flow<Viagem?> {
        val id = cicloId
        // Sem `cicloId` é a viagem do Início — observada sozinha (a escolha
        // entre as viagens lê só os intervalos, sem gastos).
        return if (id != null) {
            repositorio.observarViagem(id)
        } else {
            repositorio.observarViagemDoInicio(relogio.hoje)
        }
    }

    /** O campo "Buscar gasto ou local". */
    fun mudarBusca(texto: String) {
        val busca = LimiteTexto.cortarTitulo(texto)
        salvo[K_BUSCA] = busca
        _estado.update { recalcular(it.copy(busca = busca)) }
    }

    /** O "x" "Limpar busca". */
    fun limparBusca() = mudarBusca("")

    /** O chip "Todos" e o "Todas as categorias" do menu. */
    fun mostrarTodos() = mudarFiltro(FiltroGastos.Todos)

    /** "Sem foto (N)": tocar de novo volta a "Todos". */
    fun alternarSemFoto() = mudarFiltro(
        if (_estado.value.filtro == FiltroGastos.SemComprovante) FiltroGastos.Todos else FiltroGastos.SemComprovante,
    )

    fun escolherCategoria(categoria: Categoria) = mudarFiltro(FiltroGastos.PorCategoria(categoria))

    private fun mudarFiltro(filtro: FiltroGastos) {
        salvo[ARG_FILTRO] = filtro.naRota
        _estado.update { recalcular(it.copy(filtro = filtro)) }
    }

    private fun recalcular(e: EstadoTodosGastos): EstadoTodosGastos = e.copy(
        secoes = secoesTodosGastos(e.viagem, e.filtro, e.busca),
        semFoto = contagemSemComprovante(e.viagem),
    )

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        /** Argumentos da rota `todos_gastos?filtro={filtro}&cicloId={cicloId}` (e de `viagem/{cicloId}`). */
        const val ARG_FILTRO = "filtro"
        const val ARG_CICLO_ID = "cicloId"

        private const val K_BUSCA = "todos_gastos_busca"
    }
}
