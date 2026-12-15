package br.com.softspend.app.services

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Bloqueio do app por digital, rosto ou senha do celular (decisão do usuário
// de 08/12, só no Android por enquanto), no molde do `BiometricGuard` do
// Safeel Android. Nenhuma chave do Keystore muda: o bloqueio é só da tela
// (`setUserAuthenticationRequired(false)` continua nas chaves de tokens e notas).

/** O resultado de um pedido de desbloqueio ao sistema ([Biometria]). */
enum class ResultadoBiometria {
    /** Digital, rosto ou senha do celular conferidos. */
    Desbloqueou,

    /** A pessoa fechou o pedido (ou o sistema o cancelou): fica como estava. */
    Cancelou,

    /** O celular não tem bloqueio de tela: não há o que pedir. */
    SemTrava,
}

/** Onde mora a escolha "Bloquear o app" (padrão desligado). */
interface GuardaBloqueio {
    fun ler(): Boolean
    fun gravar(ativo: Boolean)
}

/** A escolha nas SharedPreferences `softspend` (as do tema), chave `bloqueioAtivo`. */
class BloqueioSalvo(private val preferencias: SharedPreferences) : GuardaBloqueio {
    constructor(contexto: Context) : this(contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE))

    override fun ler(): Boolean = preferencias.getBoolean(BloqueioDoApp.CHAVE, false)

    // Commit síncrono: desligar no `logout` não pode ficar esperando a batida do `apply`.
    override fun gravar(ativo: Boolean) = preferencias.edit(commit = true) { putBoolean(BloqueioDoApp.CHAVE, ativo) }
}

/** A escolha em memória (testes e prévias). */
class BloqueioEmMemoria(var ativo: Boolean = false) : GuardaBloqueio {
    val gravados = mutableListOf<Boolean>()
    override fun ler(): Boolean = ativo
    override fun gravar(ativo: Boolean) {
        this.ativo = ativo
        gravados.add(ativo)
    }
}

/**
 * A ponte com o pedido biométrico: ele avisa quando o prompt abriu de verdade
 * e recebe o descarte enquanto ainda espera a tela ficar em `RESUMED`.
 */
class SondaDeAberturaDoPedido(val automatico: Boolean) {
    @Volatile var aberto = false
        private set

    private val _descartado = MutableStateFlow(false)
    val descartado: StateFlow<Boolean> = _descartado.asStateFlow()

    fun marcarAberto() {
        aberto = true
    }

    fun descartar() {
        _descartado.value = true
    }
}

/** Um pedido biométrico, chamado com a sonda da tentativa que o disparou. */
typealias PedidorDeDesbloqueio = suspend (SondaDeAberturaDoPedido) -> ResultadoBiometria?

/**
 * O bloqueio do app: guarda o [EstadoDoBloqueio] e traduz os avisos do sistema
 * em eventos da [transicao] pura (`services/EstadoDoBloqueio.kt`; a tabela
 * está em `docs/bloqueio-do-app.md`). O `ProcessLifecycleOwner` avisa o
 * `onStart` ([aoComecar]) e o `onStop` ([aoParar]) do processo; a
 * `MainActivity` liga quem sabe pedir a digital no Perfil ([ligarPedido]); a
 * cortina ([trancado]) e o Perfil ([ativo]) leem daqui. Tudo na thread principal.
 *
 * Regras:
 * - desligado ([ativo] `false`) nunca tranca;
 * - partida a frio (o primeiro `onStart` do processo) com sessão tranca;
 * - volta ao app (`onStart`) **mais de** [ESPERA_MS] depois do `onStop` tranca;
 *   até 30 s, não;
 * - o `onStop` causado pelo próprio pedido (no Android 8 a 10 a senha do
 *   celular abre outra tela) não conta: a volta dele não tranca de novo;
 * - cancelar o pedido mantém trancado (sem pedir de novo sozinho: a pessoa toca
 *   em "Desbloquear");
 * - sair da conta desliga ([desligar]); o celular sem bloqueio de tela não apaga
 *   a escolha: [ResultadoBiometria.SemTrava] destranca só desta vez e, enquanto
 *   [celularTemTrava] der `false`, a máquina não tranca.
 *
 * [agora] é o relógio que não volta para trás (`SystemClock.elapsedRealtime`):
 * mudar a hora do celular não abre nem fecha o app. [registrar] recebe o erro
 * de um pedido (só o nome da exceção), que não se confunde com o cancelamento.
 * [celularTemTrava] é relido a cada decisão de trancar: o PIN de volta faz a
 * próxima partida a frio ou volta depois de 30 s trancar como antes.
 */
class BloqueioDoApp(
    private val guarda: GuardaBloqueio,
    private val agora: () -> Long,
    private val temSessao: () -> Boolean,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
    private val celularTemTrava: () -> Boolean = { true },
) {
    private val _ativo = MutableStateFlow(guarda.ler())

    /** "Bloquear o app" ligado no Perfil. */
    val ativo: StateFlow<Boolean> = _ativo.asStateFlow()

    /** O estado da máquina agora (testes e diagnóstico). */
    var estado: EstadoDoBloqueio = EstadoDoBloqueio.INICIAL
        private set

    private val _trancado = MutableStateFlow(estado.trancado)

    /** A cortina está fechada: nada do app aparece até o desbloqueio. */
    val trancado: StateFlow<Boolean> = _trancado.asStateFlow()

    /** O pedido vigente: quem pediu e a sonda dele (o id é o do [EstadoDoBloqueio.Pedindo]). */
    private class PedidoEmAndamento(
        val id: Long,
        val pedidor: PedidorDeDesbloqueio,
        val sonda: SondaDeAberturaDoPedido,
    )

    private var pedidoEmAndamento: PedidoEmAndamento? = null
    private var ultimoId = 0L

    /** Um pedido ao sistema está em andamento (o `onStop` dele não conta). */
    val pedindo: Boolean
        get() = estado is EstadoDoBloqueio.Pedindo

    private var pedidor: (PedidorDeDesbloqueio)? = null

    private fun aplicar(evento: EventoDoBloqueio) {
        estado = transicao(estado, evento) { _ativo.value && temSessao() && celularTemTrava() }
        _trancado.value = estado.trancado
    }

    /** O `onStart` do processo. */
    fun aoComecar() = aplicar(EventoDoBloqueio.Comecou(agora()))

    /**
     * O `onStop` do processo. Durante um pedido fica guardado à parte: o
     * causado pelo próprio pedido (a senha do celular no Android 8 a 10) some
     * se o pedido desbloquear; se não, conta como um `onStop` comum.
     */
    fun aoParar() = aplicar(EventoDoBloqueio.Parou(agora()))

    /** A cortina pede sozinho só uma vez por trancada (cancelou = espera o toque em "Desbloquear"). */
    fun devePedirSozinho(): Boolean = (estado as? EstadoDoBloqueio.Trancado)?.pedirSozinho == true

    /** A `MainActivity` liga quem pede ao sistema no Perfil; as outras entradas passam o seu na hora. */
    fun ligarPedido(pedidor: PedidorDeDesbloqueio) {
        this.pedidor = pedidor
    }

    fun desligarPedido(pedidor: PedidorDeDesbloqueio) {
        if (this.pedidor === pedidor) this.pedidor = null
    }

    /**
     * O toque em "Desbloquear". Um pedido de outra entrada que ainda não abriu
     * (esperando o `RESUMED`) é descartado para o pedido desta tela rodar.
     * Destrancado, não faz nada.
     */
    suspend fun desbloquear(pedidorNaHora: (PedidorDeDesbloqueio)? = null): ResultadoBiometria? {
        if (!_trancado.value) return null
        return pedir(pedidorNaHora, peloToque = true)
    }

    /** O pedido automático da cortina: nunca passa por cima de um pedido em andamento. */
    suspend fun desbloquearSozinho(pedidorNaHora: (PedidorDeDesbloqueio)? = null): ResultadoBiometria? {
        if (!_trancado.value) return null
        return pedir(pedidorNaHora, automatico = true)
    }

    /**
     * Ligar no Perfil: confere antes a digital, o rosto ou a senha (quem liga
     * prova que consegue abrir). Só grava com [ResultadoBiometria.Desbloqueou].
     */
    suspend fun ligarComConfirmacao(): ResultadoBiometria? {
        val resultado = pedir()
        if (resultado == ResultadoBiometria.Desbloqueou) {
            guarda.gravar(true)
            _ativo.value = true
        }
        return resultado
    }

    /**
     * Desligar no Perfil: também confere a digital, o rosto ou a senha (regra 1).
     * Só desliga com [ResultadoBiometria.Desbloqueou]; cancelou, fica ligado.
     * "Sem bloqueio de tela" não grava nada — com o celular já sem trava, o
     * Perfil desliga direto por [desligar], sem abrir pedido.
     */
    suspend fun desligarComConfirmacao(): ResultadoBiometria? {
        val resultado = pedir()
        if (resultado == ResultadoBiometria.Desbloqueou) desligar()
        return resultado
    }

    /** Desliga e destranca (sair da conta, apagar a conta, desligar no Perfil). */
    fun desligar() {
        guarda.gravar(false)
        _ativo.value = false
        aplicar(EventoDoBloqueio.Desligou)
    }

    /**
     * Abre um pedido ao sistema se a máquina aceitar ([EventoDoBloqueio.PedidoComecou]);
     * recusado, devolve `null` sem chamar ninguém. A resposta de um pedido que
     * deixou de ser o vigente (descartado pelo toque de outra entrada) também vira `null`.
     */
    private suspend fun pedir(
        pedidorNaHora: (PedidorDeDesbloqueio)? = null,
        peloToque: Boolean = false,
        automatico: Boolean = false,
    ): ResultadoBiometria? {
        val quem = pedidorNaHora ?: pedidor ?: return null
        val atual = pedidoEmAndamento
        val id = ++ultimoId
        aplicar(
            EventoDoBloqueio.PedidoComecou(
                id = id,
                peloToque = peloToque,
                podeDescartarOAtual = atual != null && quem !== atual.pedidor && !atual.sonda.aberto,
            ),
        )
        if ((estado as? EstadoDoBloqueio.Pedindo)?.id != id) return null
        atual?.sonda?.descartar()

        val sonda = SondaDeAberturaDoPedido(automatico)
        pedidoEmAndamento = PedidoEmAndamento(id, quem, sonda)
        var resultado: ResultadoBiometria? = null
        // Se a corrotina morrer antes de o pedido responder, fica este.
        var fim = FimDoPedido.Interrompido
        var vigente = false
        try {
            resultado = quem(sonda)
            fim = when (resultado) {
                ResultadoBiometria.Desbloqueou -> FimDoPedido.Desbloqueou
                ResultadoBiometria.Cancelou -> FimDoPedido.Cancelou
                ResultadoBiometria.SemTrava -> FimDoPedido.SemTrava
                null -> FimDoPedido.NaoAbriu
            }
        } catch (cancelamento: CancellationException) {
            throw cancelamento
        } catch (erro: Exception) {
            // Erro não é cancelamento: fica no log (só o tipo, nada do pedido) e a cortina continua.
            registrar("pedido de desbloqueio falhou (${erro::class.simpleName})")
            fim = FimDoPedido.Falhou
        } finally {
            vigente = pedidoEmAndamento?.id == id
            if (vigente) pedidoEmAndamento = null
            aplicar(EventoDoBloqueio.PedidoTerminou(id, fim, agora()))
        }
        if (!vigente) return null
        return resultado
    }

    companion object {
        const val CHAVE = "bloqueioAtivo"

        /** Fora do app por mais que isto, tranca na volta. */
        const val ESPERA_MS = ESPERA_DO_BLOQUEIO_MS

        private const val TAG = "BloqueioDoApp"
    }
}
