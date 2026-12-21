package br.com.softspend.app.services

import android.util.Log
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// O lembrete de fim do dia agendado de verdade, sem permissão nova: UM alarme
// inexato (`AlarmManager.set` com `RTC`) para o primeiro lembrete do
// [LembreteFimDoDia.planejar]. Quando ele dispara, o receiver relê o banco,
// confere tudo de novo, notifica (ou não) e agenda o próximo. Sem receiver de
// boot: reiniciar o celular apaga o alarme e ele volta quando o app abre.

/**
 * O que o lembrete pede ao Android (no app: `AgendadorDoAparelho`, sobre
 * `AlarmManager` e `NotificationManagerCompat`; nos testes: um falso).
 */
interface AgendadorDeLembretes {
    /** Agenda (ou move) o alarme único para [instante]; o disparo devolve o [id]. */
    fun agendar(instante: Instant, id: String)

    /** Tira o alarme (se houver). */
    fun cancelar()

    /** Mostra o lembrete; o mesmo [id] não duplica na bandeja. */
    fun notificar(id: String, titulo: String, corpo: String)

    /** Tira da bandeja só as notificações do lembrete (nunca as dos avisos de diária). */
    fun cancelarNotificacoes()

    /** As notificações do app e o canal do lembrete estão ligados. */
    fun permitida(): Boolean
}

/** A chave "Lembrete de fim do dia" do Perfil (as SharedPreferences `avisos`, como os avisos de diária). */
interface GuardaLembrete {
    val lembreteAtivo: StateFlow<Boolean>
    fun gravarLembreteAtivo(ativo: Boolean)

    /** A mesma marca dos avisos de diária: o app pergunta uma vez só. */
    var permissaoPedida: Boolean
}

/**
 * O lembrete de fim do dia no app. Um ponto só decide o alarme ([replanejar]);
 * quem chama é o `PainelHojeAtualizador` (gravar, sincronizar, trocar de conta,
 * virar o dia), a abertura do app, a chave do Perfil e as transmissões de
 * fuso/hora do sistema ([replanejarAgora]).
 *
 * [lerViagens] lê do repositório do usuário logado as viagens vivas para o
 * "hoje" pedido (no app, a viagem do início — a mesma consulta do
 * `observarViagemDoInicio`). Lançar = banco ilegível: nada muda.
 * [semEspaco] é o banco aberto só em memória por falta de espaço: a lista que
 * ele devolve não é a verdadeira, então nada muda também.
 */
class LembreteFimDoDiaApp(
    private val agendador: AgendadorDeLembretes,
    val guarda: GuardaLembrete,
    /** Só o pedido do Android 13+ e a versão do sistema; o estado vem do [agendador]. */
    private val pedido: PermissaoDeNotificacao,
    private val usuarioAtual: () -> String?,
    private val lerViagens: suspend (userId: String, hoje: LocalDate) -> List<Viagem>,
    private val semEspaco: () -> Boolean = { false },
    private val escopo: CoroutineScope,
    private val fuso: () -> ZoneId = ::fusoDoCelular,
    private val agora: () -> Instant = Instant::now,
    private val hora: Int = HORA,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
    /**
     * O "Bloquear o app" está ligado: o título sai sem a cidade (a mesma regra
     * dos avisos de diária, que escondem o valor). Lido na hora de notificar.
     */
    private val bloqueioAtivo: () -> Boolean = { false },
) {
    private val trava = Any()

    /**
     * Agenda o alarme do primeiro lembrete de [viagens] (ou cancela se não há).
     * Chave desligada, [usuario] vazio ou sem permissão: só cancela. Banco sem
     * espaço: não mexe em nada.
     */
    fun replanejar(viagens: List<Viagem>, usuario: String?, agora: Instant) {
        synchronized(trava) {
            if (!guarda.lembreteAtivo.value || usuario.isNullOrEmpty() || !agendador.permitida()) {
                agendador.cancelar()
                return
            }
            if (semEspaco()) return
            val zona = fuso()
            val primeiro = LembreteFimDoDia.planejar(viagens, agora, zona, hora).firstOrNull()
            if (primeiro == null) {
                agendador.cancelar()
            } else {
                agendador.agendar(primeiro.dia.atTime(primeiro.hora, 0).atZone(zona).toInstant(), primeiro.id)
            }
        }
    }

    /** Relê o banco e replaneja (abrir o app, mudar a chave, depois do pedido da permissão). */
    suspend fun replanejarAgora() {
        val instante = agora()
        val userId = usuarioAtual()?.takeIf { it.isNotEmpty() }
        if (userId == null || !guarda.lembreteAtivo.value || !agendador.permitida()) {
            replanejar(emptyList(), userId, instante)
            return
        }
        val viagens = ler(userId, instante) ?: return
        if (usuarioAtual() != userId) return
        replanejar(viagens, userId, instante)
    }

    /**
     * O alarme do lembrete [id] disparou (talvez atrasado, talvez com o app
     * fechado desde a manhã). Relê o banco e só notifica se ainda há usuário,
     * a viagem segue `Durante`, o dia continua sem gasto e [instante] ainda é
     * o mesmo dia local do lembrete. Depois replaneja para o próximo.
     * Devolve `true` quando notificou.
     */
    suspend fun aoDisparar(id: String, instante: Instant = agora()): Boolean {
        val userId = usuarioAtual()?.takeIf { it.isNotEmpty() }
        if (userId == null || !guarda.lembreteAtivo.value || !agendador.permitida()) {
            replanejar(emptyList(), userId, instante)
            return false
        }
        val viagens = ler(userId, instante) ?: return false
        if (semEspaco() || usuarioAtual() != userId) return false
        val zona = fuso()
        val hoje = instante.atZone(zona).toLocalDate()
        val asVinteDeHoje = hoje.atTime(hora, 0).atZone(zona).toInstant()
        // O alarme é um instante fechado, calculado no fuso de quando foi agendado.
        // Se as 20h de hoje no fuso de agora ainda não chegaram, o disparo está
        // adiantado (a viagem de avião andou para o oeste): volta a agendar e não notifica.
        if (instante.isBefore(asVinteDeHoje)) {
            replanejar(viagens, userId, instante)
            return false
        }
        val lembrete = aindaVale(id, viagens, hoje, zona)
        if (lembrete != null) {
            // O bloqueio é lido agora, no disparo: a chave pode ter mudado depois de agendar.
            val titulo = if (bloqueioAtivo()) TITULO_SEM_CIDADE else lembrete.titulo
            agendador.notificar(lembrete.id, titulo, lembrete.corpo)
        }
        replanejar(viagens, userId, instante)
        return lembrete != null
    }

    /** O lembrete [id] ainda vale em [hoje]: o mesmo dia local, viagem `Durante` e o dia sem gasto. */
    private fun aindaVale(
        id: String,
        viagens: List<Viagem>,
        hoje: LocalDate,
        zona: ZoneId,
    ): LembreteFimDoDia.LembretePlanejado? {
        // O plano feito no começo do dia local: o "hoje" entra mesmo depois das 20h.
        return LembreteFimDoDia.planejar(viagens, hoje.atStartOfDay(zona).toInstant(), zona, hora)
            .firstOrNull { it.id == id && it.dia == hoje }
    }

    /** Sair da conta e excluí-la: sem alarme e sem lembrete na bandeja (os avisos de diária ficam). */
    fun sair() {
        synchronized(trava) {
            runCatching { agendador.cancelar() }
            runCatching { agendador.cancelarNotificacoes() }
        }
    }

    /** A chave do Perfil: ligar pede a permissão se ainda não foi perguntada; as duas replanejam. */
    fun mudarChave(ligado: Boolean): Job {
        guarda.gravarLembreteAtivo(ligado)
        return escopo.launch {
            if (ligado) pedirPermissaoSePreciso()
            replanejarAgora()
        }
    }

    /**
     * Depois de salvar um gasto numa viagem `Durante` (o mesmo ponto do pedido
     * dos avisos de diária): pede a permissão se ainda não foi perguntada e
     * replaneja. [antes] é o trabalho dos avisos de diária, que podem estar
     * perguntando agora — o lembrete espera, e assim o app nunca pergunta duas vezes.
     */
    fun aoSalvarGasto(viagem: Viagem, hoje: LocalDate, antes: Job? = null): Job? {
        if (!guarda.lembreteAtivo.value) return null
        if (ResumoViagem(viagem, hoje).estado !is EstadoViagem.Durante) return null
        return escopo.launch {
            antes?.join()
            pedirPermissaoSePreciso()
            replanejarAgora()
        }
    }

    /** O pedido do Android 13+, uma vez só na vida do app (a marca é a mesma dos avisos de diária). */
    private suspend fun pedirPermissaoSePreciso() {
        if (!guarda.lembreteAtivo.value || agendador.permitida()) return
        if (pedido.versaoSdk < AvisosDeDiaria.API_PEDIDO || guarda.permissaoPedida) return
        val resposta: Boolean? = try {
            pedido.pedir()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        // Sem tela para perguntar: não conta como pedida.
        if (resposta != null) guarda.permissaoPedida = true
    }

    /** As viagens do usuário, ou `null` quando o banco não leu (nada muda). */
    private suspend fun ler(userId: String, instante: Instant): List<Viagem>? = try {
        lerViagens(userId, instante.atZone(fuso()).toLocalDate())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Sem título de viagem, cidade ou gasto no log: só o tipo do erro.
        registrar("Lembrete de fim do dia não leu o banco: ${e::class.simpleName}")
        null
    }

    companion object {
        private const val TAG = "LembreteFimDoDia"

        /** 20h no fuso do celular, como no iPhone. */
        const val HORA = 20

        /** Preferência "Lembrete de fim do dia" (ausente = ligada), junto de `avisosDiariaAtivos`. */
        const val CHAVE_ATIVO = "lembreteFimDoDiaAtivo"

        /** O título com o bloqueio do app ligado: o mesmo texto genérico da tela travada, sem a cidade. */
        const val TITULO_SEM_CIDADE = "Você não lançou nada hoje"
    }
}
