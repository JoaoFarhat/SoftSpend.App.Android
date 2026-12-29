package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.EstadoEnvio
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.ehCompartilhada
import br.com.softspend.app.models.membrosEmOrdem
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.ParticipantesDaViagem
import br.com.softspend.app.services.ReembolsoDaViagem
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.tema.formatarBRL
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que o Detalhe da viagem desenha além da lista (§7.7): o menu "Ações da viagem" e o excluir. */
data class EstadoDetalheViagem(
    /** `null` = apagada (o menu some, como o `if let ciclo` do iOS). */
    val viagem: Viagem? = null,
    /** Antes da primeira leitura do banco. */
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    /** O diálogo "Excluir {Cidade}?" está aberto. */
    val confirmandoExcluir: Boolean = false,
    val excluindo: Boolean = false,
    val erro: MensagemDeErro? = null,
    /** Excluiu ou saiu da viagem: a tela volta. */
    val concluido: Boolean = false,
    /** O id da conta logada (para achar "você" entre os membros). */
    val meuId: String? = null,
    /** A rede está de pé: "Remover" e "Sair" só funcionam com ela. */
    val conectado: Boolean = true,
    /** O diálogo "Remover NOME da viagem?" está aberto para este membro. */
    val confirmandoRemover: MembroDaViagem? = null,
    /** O diálogo "Sair da viagem?" está aberto. */
    val confirmandoSair: Boolean = false,
    /** "Remover" ou "Sair" esperando o servidor. */
    val mexendoNosMembros: Boolean = false,
    /** O último convidado foi removido nesta sessão da tela. */
    val ficouSozinho: Boolean = false,
    /** "Sair" recusado porque há gasto não enviado: o aviso (e, se houver, o gasto a abrir). */
    val saidaBloqueada: SaidaBloqueada? = null,
) {
    /** Quem criou a viagem (a viagem só do dono também conta). */
    val ehDono: Boolean get() = viagem != null && !viagem.ehConvidado

    /**
     * O botão "Convidar": só o dono, e só depois que a viagem subiu (o
     * convite é gerado no servidor pelo id dela de lá).
     */
    val podeConvidar: Boolean
        get() = viagem != null && viagem.papel == PapelNaViagem.DONO && viagem.backendId != null

    /** "Editar viagem" e "Excluir viagem" (e, por elas, criar e apagar dias): só o dono. */
    val podeEditar: Boolean get() = ehDono

    /**
     * "Quem está na viagem": com convidados, todos em ordem. Quando o último
     * convidado é removido nesta sessão, o dono fica na lista com o
     * [avisoSozinho], em vez de a seção sumir ou ficar sem explicação.
     */
    val participantes: List<MembroDaViagem>
        get() = when {
            viagem?.ehCompartilhada == true -> membrosEmOrdem(viagem.membros)
            mostrarSozinho -> viagem?.membros.orEmpty()
            else -> emptyList()
        }

    /**
     * A releitura tem só o dono depois da remoção feita nesta sessão. Sem
     * [ficouSozinho], `[dono]` é só uma viagem própria nunca compartilhada.
     */
    private val mostrarSozinho: Boolean
        get() = ficouSozinho && ehDono && viagem?.membros?.singleOrNull()?.papel == PapelNaViagem.DONO

    /** A explicação da lista que acabou de ficar só com o dono. */
    val avisoSozinho: String?
        get() = if (mostrarSozinho) SO_VOCE_NA_VIAGEM else null

    /**
     * "A reembolsar: R$ 123,45": só quando algum gasto vivo **meu** tem marca
     * de "Quem pagou" (com marca mas sem `PROPRIO`, "R$ 0,00"). Soma o valor
     * em reais dos gastos do próprio bolso lançados pela conta logada; na
     * viagem compartilhada, o gasto lançado por outra pessoa não entra nem
     * faz a linha aparecer. Não entra no saldo, na diária nem no teto.
     */
    val textoAReembolsar: String?
        get() {
            val v = viagem ?: return null
            val meusGastos = v.dias.flatMap { it.gastos }
                .filter { ReembolsoDaViagem.ehMeu(it, v, meuId) }
            if (!ReembolsoDaViagem.temMarca(meusGastos)) return null
            return "A reembolsar: ${formatarBRL(ReembolsoDaViagem.aReembolsar(meusGastos))}"
        }

    /** O dono tira convidados; nunca a si mesmo. */
    fun podeRemover(membro: MembroDaViagem): Boolean =
        ehDono && membro.papel == PapelNaViagem.CONVIDADO && membro.id != meuId

    /** "Sair da viagem": só o convidado (o dono nunca vê). */
    val podeSair: Boolean get() = viagem?.ehConvidado == true

    /**
     * "Remover" e "Sair" ligados: com conexão, com a viagem no servidor e
     * sem outro pedido no ar. Sem conexão aparecem desligados com [AVISO_SEM_CONEXAO].
     */
    val acoesDeMembrosLigadas: Boolean
        get() = conectado && !mexendoNosMembros && viagem?.backendId != null

    /** "Remover Ana da viagem?" */
    val tituloRemover: String
        get() = "Remover ${confirmandoRemover?.username.orEmpty()} da viagem?"

    /** "Excluir Cuiabá?" (ou "Excluir viagem?"). */
    val tituloExcluir: String
        get() = "Excluir ${viagem?.let { nomeCidade(it.titulo) }?.ifEmpty { null } ?: "viagem"}?"

    companion object {
        const val TITULO_PARTICIPANTES = "Quem está na viagem"
        const val TEXTO_REMOVER = "Os gastos que a pessoa lançou ficam nela."
        const val SO_VOCE_NA_VIAGEM = "Só você está nesta viagem."
        const val TITULO_SAIR = "Sair da viagem?"
        const val TEXTO_SAIR = "Você deixa de ver esta viagem. Os gastos que você lançou ficam nela."
        const val AVISO_SEM_CONEXAO = "Precisa de conexão."
        const val AVISO_GASTOS_PENDENTES =
            "Alguns gastos desta viagem ainda não foram enviados. Saia quando o envio terminar."
        const val TITULO_SAIDA_BLOQUEADA = "Ainda não dá para sair"
        const val AVISO_GASTO_COM_FALHA =
            "Um gasto desta viagem não conseguiu ser enviado. Abra o gasto para corrigir ou apagar e saia depois."
        const val BOTAO_ABRIR_GASTO = "Abrir gasto"
    }
}

/**
 * O "Sair" esperou: há alteração da viagem ainda não enviada. Com gasto em
 * falha (o envio não anda sozinho: recusado pelo servidor, sem assinatura,
 * apagado em outro aparelho), [gastoParaAbrir] leva a ele — o convidado
 * corrige ou apaga e não fica preso. Só aguardando envio: [gastoParaAbrir] `null`.
 */
data class SaidaBloqueada(val mensagem: String, val gastoParaAbrir: UUID? = null)

/**
 * O ViewModel do Detalhe da viagem (`DetalheViagemView` do `ViagensView.swift`):
 * a lista é a de [TodosGastosViewModel] com o mesmo `cicloId`; aqui ficam o
 * `abrirViagem` ao abrir (sem trocar a viagem do Início), o "Excluir viagem"
 * e, na viagem compartilhada, "Quem está na viagem" com "Remover" e "Sair".
 */
class DetalheViagemViewModel(
    private val repositorio: Repositorio,
    salvo: SavedStateHandle,
    /** Cada volta do app ao primeiro plano ([PrimeiroPlano.voltas]): relê a viagem aberta. */
    voltasAoPrimeiroPlano: Flow<Unit> = emptyFlow(),
    /** O id da conta logada (`AuthService.usuarioAtual?.id`). */
    private val usuarioId: suspend () -> String? = { null },
    /** A conectividade (`MonitorDeRede.conectado`). */
    conectado: StateFlow<Boolean> = MutableStateFlow(true),
    /** "Remover" e "Sair" no servidor; `null` = o app não tem as rotas (os botões não fazem nada). */
    private val participantes: ParticipantesDaViagem? = null,
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoDetalheViagem(carregando = cicloId != null))
    val estado: StateFlow<EstadoDetalheViagem> = _estado.asStateFlow()

    /** A coleta da viagem em andamento: recomeçada pelo "Tentar de novo". */
    private var leitura: Job? = null

    init {
        viewModelScope.launch {
            val meu = usuarioId()
            _estado.update { it.copy(meuId = meu) }
        }
        viewModelScope.launch {
            conectado.collect { ligado -> _estado.update { it.copy(conectado = ligado) } }
        }
        val id = cicloId
        if (id != null) {
            viewModelScope.launch { reler(id) }
            iniciarColetaViagem(id)
            // A mesma regra do iPhone: relê ao abrir e a cada volta ao primeiro plano.
            viewModelScope.launch { voltasAoPrimeiroPlano.collect { reler(id) } }
        }
    }

    /** A viagem inteira do servidor (viagem, membros, dias e gastos). */
    private suspend fun reler(id: UUID) {
        try {
            repositorio.relerViagem(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Com dias no aparelho o repositório não propaga (§6.3); o
            // que chega aqui é o "sem nada para mostrar": vira diálogo.
            _estado.update { it.copy(erro = e.paraErro()) }
        }
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        val id = cicloId ?: return
        iniciarColetaViagem(id)
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun iniciarColetaViagem(id: UUID) {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            repositorio.observarViagem(id)
                .capturarErroDeLeitura {
                    _estado.update {
                        it.copy(carregando = false, leituraFalhou = true, erro = ERRO_LER_DADOS)
                    }
                }
                .collect { viagem -> _estado.update { it.copy(viagem = viagem, carregando = false) } }
        }
    }

    /** "Excluir viagem" do menu: pede confirmação antes. Só o dono (o convidado nem vê o item). */
    fun pedirExcluir() {
        if (_estado.value.viagem == null || _estado.value.excluindo || !_estado.value.podeEditar) return
        _estado.update { it.copy(confirmandoExcluir = true) }
    }

    fun cancelarExcluir() {
        _estado.update { it.copy(confirmandoExcluir = false) }
    }

    /** "Excluir viagem" do diálogo. Falha → diálogo de erro (§6.3.1). */
    fun confirmarExcluir() {
        val id = cicloId ?: return
        if (_estado.value.excluindo) return
        _estado.update { it.copy(confirmandoExcluir = false, excluindo = true) }
        viewModelScope.launch {
            try {
                repositorio.apagarViagem(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(excluindo = false, erro = e.paraErro()) }
                return@launch
            }
            _estado.update { it.copy(excluindo = false, concluido = true) }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    // MARK: Quem está na viagem

    /** "Remover" ao lado de um convidado (só o dono, com conexão): pede confirmação. */
    fun pedirRemover(membro: MembroDaViagem) {
        val estado = _estado.value
        if (!estado.podeRemover(membro) || !estado.acoesDeMembrosLigadas) return
        _estado.update { it.copy(confirmandoRemover = membro) }
    }

    fun cancelarRemover() {
        _estado.update { it.copy(confirmandoRemover = null) }
    }

    /** "Remover" do diálogo: o servidor tira a pessoa e a viagem é relida (a lista muda sozinha). */
    fun confirmarRemover() {
        val estado = _estado.value
        val membro = estado.confirmandoRemover ?: return
        val id = cicloId ?: return
        val backendId = estado.viagem?.backendId
        val servico = participantes
        _estado.update { it.copy(confirmandoRemover = null) }
        if (backendId == null || servico == null || !estado.acoesDeMembrosLigadas) return
        val eraUltimoConvidado = estado.viagem?.membros.orEmpty().count { it.papel == PapelNaViagem.CONVIDADO } == 1
        _estado.update { it.copy(mexendoNosMembros = true) }
        viewModelScope.launch {
            try {
                servico.removerParticipante(id, backendId, membro.id)
                if (eraUltimoConvidado) {
                    // O servidor manda `[dono]` até em viagem nunca compartilhada; a frase é só desta remoção.
                    _estado.update { it.copy(ficouSozinho = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            } finally {
                _estado.update { it.copy(mexendoNosMembros = false) }
            }
        }
    }

    /** "Sair da viagem" (só o convidado, com conexão): pede confirmação. */
    fun pedirSair() {
        val estado = _estado.value
        if (!estado.podeSair || !estado.acoesDeMembrosLigadas) return
        _estado.update { it.copy(confirmandoSair = true) }
    }

    fun cancelarSair() {
        _estado.update { it.copy(confirmandoSair = false) }
    }

    /** O aviso "Ainda não dá para sair" foi fechado (ou o gasto foi aberto por ele). */
    fun saidaBloqueadaLida() {
        _estado.update { it.copy(saidaBloqueada = null) }
    }

    /**
     * Qual aviso mostrar: o primeiro gasto da viagem cujo envio não anda
     * sozinho (falhou, sem assinatura, apagado em outro aparelho) vira o
     * "Abrir gasto"; sem nenhum, é só esperar o envio terminar.
     */
    private fun bloqueioDaSaida(viagem: Viagem?): SaidaBloqueada {
        val travado = viagem?.dias.orEmpty()
            .flatMap { it.gastos }
            .firstOrNull { it.estadoEnvio !is EstadoEnvio.Enviado && it.estadoEnvio !is EstadoEnvio.Aguardando }
        return if (travado != null) {
            SaidaBloqueada(EstadoDetalheViagem.AVISO_GASTO_COM_FALHA, travado.id)
        } else {
            SaidaBloqueada(EstadoDetalheViagem.AVISO_GASTOS_PENDENTES)
        }
    }

    /**
     * "Sair" do diálogo. Com gasto da viagem ainda não enviado, não sai: ele se
     * perderia (o servidor não aceita mais nada de quem saiu) e a frase promete
     * que os gastos ficam. Saiu: a viagem some do aparelho e a tela volta.
     */
    fun confirmarSair() {
        val estado = _estado.value
        val id = cicloId ?: return
        val backendId = estado.viagem?.backendId
        val servico = participantes
        _estado.update { it.copy(confirmandoSair = false) }
        if (!estado.confirmandoSair || backendId == null || servico == null || !estado.acoesDeMembrosLigadas) return
        _estado.update { it.copy(mexendoNosMembros = true) }
        viewModelScope.launch {
            try {
                val meuId = _estado.value.meuId ?: usuarioId()
                if (meuId == null) {
                    // Sem o id não dá para montar o DELETE: falha visível, sem rede e sem tirar a viagem.
                    _estado.update { it.copy(erro = APIError.Unknown().paraErro()) }
                    return@launch
                }
                if (repositorio.contarAlteracoesDaViagem(id) > 0) {
                    _estado.update { it.copy(saidaBloqueada = bloqueioDaSaida(it.viagem)) }
                    return@launch
                }
                servico.sairDaViagem(id, backendId, meuId)
                _estado.update { it.copy(concluido = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            } finally {
                _estado.update { it.copy(mexendoNosMembros = false) }
            }
        }
    }

    companion object {
        /** Argumento da rota `viagem/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"
    }
}
