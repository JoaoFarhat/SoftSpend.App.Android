package br.com.softspend.app.services

import android.util.Log
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.Viagem
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mantém o resumo do widget em dia (D4 de docs/paridade-android.md): um ponto
 * só, em vez das chamadas espalhadas do iOS (`salvarLocal`, `loadCiclos`,
 * `registrar`, `scenePhase`).
 *
 * - Com usuário logado, coleta as viagens dele ([viagensDoUsuario], em
 *   produção o `observarViagens()` — que já emite depois de editar, lançar,
 *   sincronizar e ler do servidor), com espera de [espera] ms, junto com o
 *   [hoje] do app (o `RelogioDoDia`, que muda na volta ao primeiro plano e na
 *   virada do dia), e chama o [PainelHojeApp.atualizar].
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
    private val viagensDoUsuario: (String) -> Flow<List<Viagem>>,
    private val hoje: Flow<LocalDate>,
    private val arquivo: File,
    private val avisador: AvisadorDoWidget,
    /** O usuário logado agora (o `AuthService.usuarioAtual?.id`). */
    private val usuarioAtual: () -> String?,
    /** O fuso do celular, lido a cada gravação (só para o ano do `periodo`; o dia usa o `FusoDoDia`). */
    private val fuso: () -> ZoneId = { ZoneId.systemDefault() },
    private val espera: Long = ESPERA_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
) {
    private sealed interface Pedido {
        data object Apagar : Pedido
        class Gravar(val userId: String, val viagens: List<Viagem>, val hoje: LocalDate) : Pedido
    }

    /** Começa a coleta no [escopo] (o do app); cancelar o `Job` para. */
    fun iniciar(escopo: CoroutineScope): Job = escopo.launch {
        usuario.map { it?.takeIf(String::isNotEmpty) }
            .distinctUntilChanged()
            .flatMapLatest<String?, Pedido> { id ->
                if (id == null) {
                    flowOf<Pedido>(Pedido.Apagar)
                } else {
                    combine(
                        viagensDoUsuario(id).debounce(espera),
                        hoje.distinctUntilChanged(),
                    ) { viagens, dia -> Pedido.Gravar(id, viagens, dia) }
                }
            }
            .collect { pedido -> processar(pedido) }
    }

    private suspend fun processar(pedido: Pedido) {
        val mudou = try {
            withContext(io) {
                when (pedido) {
                    Pedido.Apagar -> PainelHoje.apagar(arquivo)
                    is Pedido.Gravar -> PainelHojeApp.atualizar(
                        viagens = pedido.viagens,
                        userId = pedido.userId,
                        hoje = pedido.hoje,
                        arquivo = arquivo,
                        fuso = fuso(),
                        aindaVale = { usuarioAtual() == pedido.userId },
                    )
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

    companion object {
        private const val TAG = "PainelHojeAtualizador"

        /** A espera da §3.2: rajadas de escrita (lançar, sincronizar) viram uma gravação. */
        const val ESPERA_MS = 300L
    }
}
