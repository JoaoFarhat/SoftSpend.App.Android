package br.com.softspend.app.viewmodels

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.FaixaDiaria
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.diaDeHoje
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.faixaDaDiaria
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela Lançar gasto / Editar gasto desenha (§7.5). */
data class EstadoLancarGasto(
    val hoje: LocalDate,
    val rascunho: RascunhoGasto,
    /** A viagem do gasto como está no banco agora; `null` enquanto carrega ou se sumiu. */
    val viagem: Viagem? = null,
    /** As opções do menu "Data" (um dia por data, §7.5). */
    val dias: List<Dia> = emptyList(),
    /** O dia escolhido no rascunho, para o texto "Quarta, 23/07". */
    val diaEscolhido: Dia? = null,
    val faixa: FaixaDiaria? = null,
    /** Editar: o gasto ainda não chegou do banco. */
    val carregando: Boolean = true,
    /** Editar: o gasto foi apagado (aqui ou no sync). */
    val gastoNaoEncontrado: Boolean = false,
    /** Salvou: a tela fecha. */
    val concluido: Boolean = false,
) {
    val editando: Boolean get() = rascunho.editando
}

/**
 * O ViewModel de Lançar gasto / Editar gasto, só o caminho **sem foto** (a
 * etapa "confirmar" do `LancarGastoView` do iOS com `comFoto: false`). O que
 * foi digitado vive no [SavedStateHandle] (§2.1); o comprovante, que é da fase
 * 5, nunca vai para lá.
 *
 * Rotas: `lancar/{cicloId}` (novo) e `lancar/{cicloId}/{gastoId}` (editar);
 * a navegação já põe os dois argumentos no [SavedStateHandle].
 */
class LancarGastoViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
    private val salvo: SavedStateHandle,
    /** O aviso de diária (fase 6a); `null` nos testes que não o usam. */
    private val avisos: AvisosDeDiaria? = null,
) : ViewModel() {

    private val cicloId: UUID? = uuid(salvo.get<String>(ARG_CICLO_ID))
    private val gastoId: UUID? = uuid(salvo.get<String>(ARG_GASTO_ID))

    /** O rascunho já recebeu o dia padrão (novo) ou o gasto do banco (editar). */
    private var iniciado = false

    private val _estado = MutableStateFlow(
        EstadoLancarGasto(
            hoje = relogio.hoje.value,
            rascunho = restaurar() ?: RascunhoGasto(gastoId = gastoId),
            carregando = gastoId != null,
        ),
    )
    val estado: StateFlow<EstadoLancarGasto> = _estado.asStateFlow()

    init {
        val id = cicloId
        if (id == null) {
            _estado.update { it.copy(carregando = false) }
        } else {
            viewModelScope.launch {
                combine(repositorio.observarViagem(id), relogio.hoje) { viagem, hoje -> viagem to hoje }
                    .collect { (viagem, hoje) -> aoMudarViagem(viagem, hoje) }
            }
        }
    }

    // MARK: Campos

    fun mudarTitulo(texto: String) = editar { it.comTitulo(texto) }
    fun mudarValor(texto: String) = editar { it.comValor(texto) }
    fun escolherCategoria(categoria: Categoria) = editar { it.comCategoria(categoria) }
    fun escolherDia(diaId: UUID) = editar { it.copy(diaId = diaId) }

    // MARK: Salvar

    /**
     * "Salvar gasto" / "Salvar alterações". `iniciarSalvamento()` é síncrono,
     * antes da corrotina: o segundo toque já encontra `salvando` e não cria
     * dois gastos.
     */
    fun salvar() {
        val pronto = _estado.value.rascunho.iniciarSalvamento() ?: return
        mudarRascunho(pronto)
        val diaId = pronto.diaId ?: return
        val titulo = pronto.titulo.trim()
        val valor = pronto.valor
        viewModelScope.launch {
            try {
                val id = pronto.gastoId
                if (id != null) {
                    repositorio.editarGasto(id, diaId, titulo, valor, pronto.categoria)
                } else {
                    repositorio.criarGasto(diaId, titulo, valor, pronto.categoria)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // O formulário fica aberto com o que foi digitado; o aviso aparece nele.
                val frase = if (e is ErroSemEspaco) e.message.orEmpty() else FALHA_AO_SALVAR
                mudarRascunho(_estado.value.rascunho.copy(salvando = false, aviso = frase))
                return@launch
            }
            limparSalvo()
            avisarSeForDeHoje(diaId)
            _estado.update { it.copy(rascunho = it.rascunho.copy(salvando = false), concluido = true) }
        }
    }

    // MARK: Privado

    /**
     * O aviso de diária (docs/open-finance-e-atalhos-android.md §3.2): só
     * quando o dia do gasto é hoje, com a viagem relida do repositório
     * **depois** da gravação. Falha aqui não desfaz nem esconde o salvamento.
     */
    private suspend fun avisarSeForDeHoje(diaId: UUID) {
        val avisos = avisos ?: return
        val id = cicloId ?: return
        try {
            val hoje = relogio.hoje.value
            val viagem = repositorio.observarViagem(id).first() ?: return
            if (viagem.dias.firstOrNull { it.id == diaId }?.data != hoje) return
            avisos.verificar(viagem, hoje)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sem texto do gasto no log.
            Log.w(TAG, "aviso de diária: falhou (${e::class.simpleName})")
        }
    }

    private fun aoMudarViagem(viagem: Viagem?, hoje: LocalDate) {
        var rascunho = _estado.value.rascunho
        var naoEncontrado = false
        val idGasto = gastoId
        if (idGasto != null) {
            val achado = viagem?.dias.orEmpty()
                .firstNotNullOfOrNull { dia -> dia.gastos.firstOrNull { it.id == idGasto }?.let { it to dia } }
            if (achado == null) {
                // Apagado aqui, no sync ou em outro aparelho: o formulário não tem o que editar.
                naoEncontrado = viagem != null || iniciado
            } else if (!iniciado) {
                val (gasto, dia) = achado
                val doBanco = RascunhoGasto.editando(gasto, dia.data)
                // Processo morto: volta o que foi digitado, com os originais do banco.
                rascunho = if (salvo.contains(K_TITULO)) {
                    rascunho.copy(gastoId = gasto.id, valorOriginal = doBanco.valorOriginal, dataOriginal = doBanco.dataOriginal)
                } else {
                    doBanco
                }
                iniciado = true
            }
        } else if (!iniciado && viagem != null) {
            if (rascunho.diaId == null) rascunho = rascunho.copy(diaId = diaDeHoje(viagem, hoje)?.id)
            iniciado = true
        }
        if (rascunho != _estado.value.rascunho) guardar(rascunho)
        _estado.update {
            recalcular(
                it.copy(
                    hoje = hoje,
                    viagem = viagem,
                    rascunho = rascunho,
                    dias = diasValidos(viagem),
                    carregando = idGasto != null && !iniciado && !naoEncontrado,
                    gastoNaoEncontrado = naoEncontrado,
                ),
            )
        }
    }

    private fun editar(mudar: (RascunhoGasto) -> RascunhoGasto) {
        val atual = _estado.value.rascunho
        if (atual.salvando) return
        mudarRascunho(mudar(atual))
    }

    private fun mudarRascunho(novo: RascunhoGasto) {
        guardar(novo)
        _estado.update { recalcular(it.copy(rascunho = novo)) }
    }

    /** Dia escolhido e faixa da diária a partir do rascunho e da viagem. */
    private fun recalcular(e: EstadoLancarGasto): EstadoLancarGasto {
        val dia = e.viagem?.dias?.firstOrNull { it.id == e.rascunho.diaId }
        return e.copy(diaEscolhido = dia, faixa = faixaDaDiaria(e.viagem, e.hoje, e.rascunho, dia?.data))
    }

    private fun guardar(r: RascunhoGasto) {
        salvo[K_TITULO] = r.titulo
        salvo[K_VALOR] = r.valorTexto
        salvo[K_CATEGORIA] = r.categoria.name
        salvo[K_DIA] = r.diaId?.toString()
        salvo[K_EDITADOS] = r.camposEditados.joinToString(",") { it.name }
    }

    private fun limparSalvo() {
        for (k in listOf(K_TITULO, K_VALOR, K_CATEGORIA, K_DIA, K_EDITADOS)) salvo.remove<Any>(k)
    }

    /** O rascunho que o processo morto deixou; `null` se não há. */
    private fun restaurar(): RascunhoGasto? {
        val titulo = salvo.get<String>(K_TITULO) ?: return null
        return RascunhoGasto(
            titulo = titulo,
            valorTexto = salvo.get<String>(K_VALOR).orEmpty(),
            categoria = salvo.get<String>(K_CATEGORIA)
                ?.let { n -> Categoria.entries.firstOrNull { it.name == n } } ?: Categoria.ALIMENTACAO,
            diaId = uuid(salvo.get<String>(K_DIA)),
            gastoId = gastoId,
            camposEditados = salvo.get<String>(K_EDITADOS).orEmpty().split(",")
                .mapNotNull { n -> RascunhoGasto.Campo.entries.firstOrNull { it.name == n } }
                .toSet(),
        )
    }

    companion object {
        /** Argumentos das rotas `lancar/{cicloId}` e `lancar/{cicloId}/{gastoId}`. */
        const val ARG_CICLO_ID = "cicloId"
        const val ARG_GASTO_ID = "gastoId"

        const val FALHA_AO_SALVAR = "Não foi possível salvar o gasto. Tente novamente."

        private const val TAG = "LancarGasto"

        private const val K_TITULO = "rascunho_titulo"
        private const val K_VALOR = "rascunho_valor"
        private const val K_CATEGORIA = "rascunho_categoria"
        private const val K_DIA = "rascunho_dia"
        private const val K_EDITADOS = "rascunho_editados"

        private fun uuid(texto: String?): UUID? = texto?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }
}
