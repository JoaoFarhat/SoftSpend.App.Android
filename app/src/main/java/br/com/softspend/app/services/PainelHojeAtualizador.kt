package br.com.softspend.app.services

import android.os.SystemClock
import android.util.Log
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.Viagem
import java.io.File
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mantém o resumo do widget em dia (D4 de docs/paridade-android.md): um ponto
 * só, em vez das chamadas espalhadas do iOS (`salvarLocal`, `loadCiclos`,
 * `registrar`, `scenePhase`).
 *
 * - Com usuário logado, coleta a viagem do início dele ([viagemDoInicio], em
 *   produção o `observarViagemDoInicio()` — que já emite depois de editar,
 *   lançar, sincronizar e ler do servidor), com espera de [espera] ms, junto
 *   com o [hoje] do app (o `RelogioDoDia`, que muda na volta ao primeiro
 *   plano e na virada do dia), e chama o [PainelHojeApp.atualizar]. Com o
 *   banco só em memória ([soEmMemoria]), a gravação é pulada: o arquivo fica
 *   como está e o widget não é avisado.
 * - Sem usuário, apaga o arquivo na hora. Trocar de conta passa por aqui
 *   também: a coleta da conta anterior é cancelada antes da nova começar.
 * - Só avisa o widget ([avisador]) quando o conteúdo mudou.
 *
 * As gravações rodam uma de cada vez, na ordem em que chegaram; cada uma
 * confere, dentro da trava do arquivo, que o [usuarioAtual] ainda é o dono do
 * resumo — assim um resumo montado antes de sair da conta não é gravado
 * depois da limpeza do `logout`.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class PainelHojeAtualizador(
    private val usuario: Flow<String?>,
    private val viagensDoPainel: (String) -> Flow<ViagensDoPainel>,
    private val hoje: Flow<LocalDate>,
    private val arquivo: File,
    private val avisador: AvisadorDoWidget,
    /** O usuário logado agora (o `AuthService.usuarioAtual?.id`). */
    private val usuarioAtual: () -> String?,
    private val espera: Long = ESPERA_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val agoraMs: () -> Long = SystemClock::elapsedRealtime,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
    /** Banco aberto só em memória: a leitura não é a verdadeira e o resumo gravado fica como está. */
    private val soEmMemoria: () -> Boolean = { false },
    /**
     * O mesmo ponto replaneja o lembrete de fim do dia (`LembreteFimDoDiaApp.replanejar`):
     * `(userId, viagem do início)` a cada leitura, `(null, null)` sem usuário.
     * Leitura que falhou não chega aqui (o `retryWhen`): o alarme fica como está.
     */
    private val aoLer: (userId: String?, viagem: Viagem?) -> Unit = { _, _ -> },
) {
    private sealed interface Pedido {
        data object Apagar : Pedido
        class Gravar(val userId: String, val viagens: ViagensDoPainel, val hoje: LocalDate) : Pedido
    }

    /** Começa a coleta no [escopo] (o do app); cancelar o `Job` para. */
    fun iniciar(escopo: CoroutineScope): Job = escopo.launch {
        usuario.map { it?.takeIf(String::isNotEmpty) }
            .distinctUntilChanged()
            .flatMapLatest<String?, Pedido> { id ->
                if (id == null) {
                    flowOf<Pedido>(Pedido.Apagar)
                } else {
                    var esperaDoErro = ESPERA_ERRO_INICIAL_MS
                    var ultimaFalhaMs: Long? = null
                    var assinaturaComecouMs: Long? = null
                    var viagemChegouNestaAssinatura = false

                    fun zerarEsperaSeEstabilizou(agora: Long) {
                        val comecoDaAssinatura = assinaturaComecouMs ?: return
                        val ultimaFalha = ultimaFalhaMs ?: return
                        if (viagemChegouNestaAssinatura &&
                            agora - ultimaFalha >= ESPERA_ERRO_TETO_MS &&
                            agora - comecoDaAssinatura >= ESPERA_ERRO_TETO_MS
                        ) {
                            esperaDoErro = ESPERA_ERRO_INICIAL_MS
                        }
                    }

                    combine(
                        flow<ViagensDoPainel> { emitAll(viagensDoPainel(id)) }.debounce(espera),
                        hoje.distinctUntilChanged(),
                    ) { viagens, dia -> Pedido.Gravar(id, viagens, dia) }
                        .onStart {
                            assinaturaComecouMs = agoraMs()
                            viagemChegouNestaAssinatura = false
                        }
                        .onEach {
                            viagemChegouNestaAssinatura = true
                            zerarEsperaSeEstabilizou(agoraMs())
                        }
                        .retryWhen { erro, _ ->
                            if (erro is CancellationException) throw erro
                            val agora = agoraMs()
                            zerarEsperaSeEstabilizou(agora)
                            ultimaFalhaMs = agora
                            assinaturaComecouMs = null
                            viagemChegouNestaAssinatura = false
                            registrar("Viagem do início do widget falhou: ${erro::class.simpleName}")
                            delay(esperaDoErro)
                            esperaDoErro = (esperaDoErro * 2).coerceAtMost(ESPERA_ERRO_TETO_MS)
                            true
                        }
                }
            }
            .collect { pedido -> processar(pedido) }
    }

    private suspend fun processar(pedido: Pedido) {
        replanejarLembrete(pedido)
        val mudou = try {
            withContext(io) {
                when (pedido) {
                    Pedido.Apagar -> PainelHoje.apagar(arquivo)
                    is Pedido.Gravar ->
                        if (soEmMemoria()) {
                            false
                        } else {
                            PainelHojeApp.atualizar(
                                viagem = pedido.viagens.atual,
                                userId = pedido.userId,
                                hoje = pedido.hoje,
                                arquivo = arquivo,
                                proxima = pedido.viagens.proxima,
                                aindaVale = { usuarioAtual() == pedido.userId },
                            )
                        }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sem valor nem texto de gasto no log: só o tipo do erro.
            registrar("Resumo do widget não gravou: ${e::class.simpleName}")
            false
        }
        if (mudou) {
            try {
                avisador.avisar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                registrar("Widget não foi avisado: ${e::class.simpleName}")
            }
        }
    }

    /** O lembrete acompanha a mesma leitura; a conta que já saiu conta como "sem usuário". */
    private suspend fun replanejarLembrete(pedido: Pedido) {
        try {
            withContext(io) {
                when (pedido) {
                    Pedido.Apagar -> aoLer(null, null)
                    is Pedido.Gravar ->
                        if (usuarioAtual() == pedido.userId) aoLer(pedido.userId, pedido.viagens.atual) else aoLer(null, null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            registrar("Lembrete não replanejou: ${e::class.simpleName}")
        }
    }

    companion object {
        private const val TAG = "PainelHojeAtualizador"

        /** A espera da §3.2: rajadas de escrita (lançar, sincronizar) viram uma gravação. */
        const val ESPERA_MS = 300L

        private const val ESPERA_ERRO_INICIAL_MS = 1_000L
        private const val ESPERA_ERRO_TETO_MS = 60_000L
    }
}
