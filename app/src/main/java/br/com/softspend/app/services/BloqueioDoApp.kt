package br.com.softspend.app.services

import android.content.Context
import android.content.SharedPreferences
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
 * A máquina de estados do bloqueio, sem Android: o `ProcessLifecycleOwner`
 * avisa o `onStart` ([aoComecar]) e o `onStop` ([aoParar]) do processo; a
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
 * - sair da conta desliga ([desligar]); o celular sem bloqueio de tela também
 *   (o pedido responde [ResultadoBiometria.SemTrava]).
 *
 * [agora] é o relógio que não volta para trás (`SystemClock.elapsedRealtime`):
 * mudar a hora do celular não abre nem fecha o app.
 */
class BloqueioDoApp(
    private val guarda: GuardaBloqueio,
    private val agora: () -> Long,
    private val temSessao: () -> Boolean,
) {
    private val _ativo = MutableStateFlow(guarda.ler())

    /** "Bloquear o app" ligado no Perfil. */
    val ativo: StateFlow<Boolean> = _ativo.asStateFlow()

    private val _trancado = MutableStateFlow(false)

    /** A cortina está fechada: nada do app aparece até o desbloqueio. */
    val trancado: StateFlow<Boolean> = _trancado.asStateFlow()

    private var jaComecou = false
    private var paradoEm: Long? = null

    private class PedidoEmAndamento(
        val pedidor: PedidorDeDesbloqueio,
        val sonda: SondaDeAberturaDoPedido,
    )

    private var pedidoEmAndamento: PedidoEmAndamento? = null

    /** Um pedido ao sistema está em andamento (o `onStop` dele não conta). */
    val pedindo: Boolean
        get() = pedidoEmAndamento != null

    /** Trancou e ainda não pediu: o próximo `onResume` pede sozinho, uma vez. */
    private var pedirSozinho = false

    private var pedidor: (PedidorDeDesbloqueio)? = null

    /**
     * O `onStop` que chegou durante um pedido: só vale se o pedido não terminar
     * em desbloqueio (Home com o pedido do Perfil aberto não pode zerar o prazo).
     */
    private var paradoDuranteOPedido: Long? = null

    /** A tela já voltou (`onStart`) depois desse `onStop`, ainda com o pedido aberto. */
    private var voltouDuranteOPedido = false

    /** O `onStart` do processo. */
    fun aoComecar() {
        if (pedindo) {
            // A volta da tela de senha do Android 8 a 10 (ou do Home com o pedido
            // aberto): quem decide é o fim do pedido ([pedir]).
            jaComecou = true
            if (paradoDuranteOPedido != null) voltouDuranteOPedido = true
            return
        }
        val primeira = !jaComecou
        jaComecou = true
        val parado = paradoEm
        paradoEm = null
        if (!_ativo.value || _trancado.value || !temSessao()) return
        when {
            primeira -> trancar()
            parado != null && agora() - parado > ESPERA_MS -> trancar()
        }
    }

    /**
     * O `onStop` do processo. Durante um pedido fica guardado à parte: o
     * causado pelo próprio pedido (a senha do celular no Android 8 a 10) some
     * se o pedido desbloquear; se cancelar, conta como um `onStop` comum.
     */
    fun aoParar() {
        if (pedindo) {
            paradoDuranteOPedido = agora()
            voltouDuranteOPedido = false
            return
        }
        paradoEm = agora()
    }

    /** A cortina pede sozinho só uma vez por trancada (cancelou = espera o toque em "Desbloquear"). */
    fun devePedirSozinho(): Boolean = _trancado.value && pedirSozinho && !pedindo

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
     * Só desliga com [ResultadoBiometria.Desbloqueou]; "sem bloqueio de tela"
     * desliga direto (o [pedir] já chama [desligar]); cancelou, fica ligado.
     */
    suspend fun desligarComConfirmacao(): ResultadoBiometria? {
        val resultado = pedir()
        if (resultado == ResultadoBiometria.Desbloqueou) desligar()
        return resultado
    }

    /** Desliga e destranca (sair da conta, apagar a conta, celular sem bloqueio de tela). */
    fun desligar() {
        guarda.gravar(false)
        _ativo.value = false
        _trancado.value = false
        pedirSozinho = false
        paradoEm = null
    }

    private suspend fun pedir(
        pedidorNaHora: (PedidorDeDesbloqueio)? = null,
        peloToque: Boolean = false,
        automatico: Boolean = false,
    ): ResultadoBiometria? {
        val quem = pedidorNaHora ?: pedidor ?: return null
        pedidoEmAndamento?.let { atual ->
            val podeTrocar = peloToque && quem !== atual.pedidor && !atual.sonda.aberto
            if (!podeTrocar) return null
            if (pedidoEmAndamento === atual) pedidoEmAndamento = null
            atual.sonda.descartar()
        }

        val sonda = SondaDeAberturaDoPedido(automatico)
        val corrente = PedidoEmAndamento(quem, sonda)
        pedidoEmAndamento = corrente
        pedirSozinho = false
        paradoDuranteOPedido = null
        voltouDuranteOPedido = false
        var resultado: ResultadoBiometria? = null
        var vigente = false
        try {
            resultado = quem(sonda)
            vigente = pedidoEmAndamento === corrente
        } catch (cancelamento: CancellationException) {
            throw cancelamento
        } catch (_: Exception) {
            resultado = null
            vigente = pedidoEmAndamento === corrente
        } finally {
            if (pedidoEmAndamento === corrente) {
                pedidoEmAndamento = null
                // Cancelou, não abriu ou a tela morreu: o `onStop` do meio do pedido vale.
                if (resultado != ResultadoBiometria.Desbloqueou) contarParadaDoPedido()
                paradoDuranteOPedido = null
                voltouDuranteOPedido = false
            }
        }
        if (!vigente) return null
        when (resultado) {
            ResultadoBiometria.Desbloqueou -> _trancado.value = false
            ResultadoBiometria.SemTrava -> desligar()
            ResultadoBiometria.Cancelou, null -> Unit
        }
        return resultado
    }

    /**
     * O pedido não desbloqueou: o `onStop` que chegou no meio dele conta. Se a
     * tela ainda não voltou, o próximo `onStart` decide (vira [paradoEm]); se
     * já voltou, decide agora, com a mesma regra dos 30 s.
     */
    private fun contarParadaDoPedido() {
        val parado = paradoDuranteOPedido ?: return
        if (!voltouDuranteOPedido) {
            paradoEm = parado
            return
        }
        if (_ativo.value && !_trancado.value && temSessao() && agora() - parado > ESPERA_MS) trancar()
    }

    private fun trancar() {
        _trancado.value = true
        pedirSozinho = true
    }

    companion object {
        const val CHAVE = "bloqueioAtivo"

        /** Fora do app por mais que isto, tranca na volta. */
        const val ESPERA_MS = 30_000L
    }
}
