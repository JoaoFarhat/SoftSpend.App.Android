package br.com.softspend.app.services

import android.util.Log
import androidx.room.withTransaction
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.network.SyncApi
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Os gatilhos e a fila de pedidos do sync (a classe `SyncManager` de
 * `Services/SyncManager.swift` do iOS; docs/sync-android.md §5).
 *
 * - Publica [isSyncing] e [pendentesRestantes] (a faixa "N alterações
 *   aguardando envio" da fase 4 lê daqui).
 * - [sync]: sem engine configurado, sai; já rodando (T9), guarda o pedido e
 *   junta o `forcar` com OU — quem está rodando repete no fim. Sem conexão
 *   nenhuma etapa roda e nenhuma requisição sai, mas a contagem local é
 *   publicada (0 sem usuário). Cada volta usa o usuário logado **agora**; sem
 *   ninguém logado zera os pedidos e para — pedido de uma conta não roda com
 *   o login de outra.
 * - Gatilhos (os do iOS): [configure] ao abrir o app com banco pronto e
 *   conexão (`forcar = true`); a rede voltar ([aoMudarRede], só a borda
 *   desconectado → conectado, `forcar = true`); e depois de cada edição
 *   local — [pedirSync] sem forçar, para respeitar o backoff (a fase 3d chama
 *   a cada escrita; o puxar-para-atualizar da fase 4 força).
 * - [limparDadosMortos] ao abrir o app: apaga do banco o que foi marcado como
 *   apagado há mais de [PRAZO_MORTO] e já está `synced` (o `DELETE` já
 *   subiu). Apagado e **não enviado** nunca sai aqui, por mais velho que seja.
 *
 * Sem WorkManager de propósito: como o iOS, o app só sincroniza aberto
 * (docs/sync-android.md §9, pergunta 1).
 */
class SyncManager(
    private val escopo: CoroutineScope,
    /** Conectividade consultada antes de chamar a rede (produção: o `MonitorDeRede`; nos testes, um falso). */
    private val estaConectado: () -> Boolean,
    /** O usuário logado agora (`AuthService.usuarioAtual?.id`): lido no início de cada volta (§4.7). */
    private val usuarioAtual: suspend () -> String?,
    private val relogio: Clock = Clock.systemUTC(),
    /** Transições de conectividade (o `NetworkMonitor.$isConnected` do iOS); produção passa o `MonitorDeRede.conectado`. */
    private val mudancasDeRede: Flow<Boolean>? = null,
    private val registrar: (String) -> Unit = { Log.i(TAG, it) },
) {
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    /** `internal` para os testes gravarem uma contagem velha e provarem que o sync a sobrescreve. */
    internal val _pendentesRestantes = MutableStateFlow(0)
    val pendentesRestantes: StateFlow<Int> = _pendentesRestantes.asStateFlow()

    private var engine: MotorDeSync? = null

    /** Pedidos de sync que chegaram com um sync no ar (T9), guardados para o fim. */
    private val travaPedidos = Any()
    private var pedidoPendente = false
    private var forcarPendente = false

    /** O último estado de rede visto: a borda desconectado → conectado dispara. */
    private val travaRede = Any()
    private var estavaConectado = estaConectado()

    init {
        // O `observeNetwork` do iOS, ligado desde o init e antes de qualquer configure.
        mudancasDeRede?.let { fluxo -> escopo.launch { fluxo.collect { aoMudarRede(it) } } }
    }

    /**
     * Liga o [SyncEngine] com o banco pronto e dispara o sync da abertura
     * (`forcar = true` com conexão, como o `configure` do iOS).
     * [envioDeComprovante] é o passo da nota (no app, o
     * [EnvioDeComprovanteDoAparelho] da fase 5a).
     */
    fun configure(
        banco: SoftSpendDatabase,
        api: SyncApi,
        envioDeComprovante: EnvioDeComprovante = EnvioDeComprovante.NADA_A_ENVIAR,
        /** Os avisos da viagem compartilhada (o `ContainerDoApp.avisosDaViagem`). */
        avisos: AvisosDaViagem? = null,
        /** Relê a viagem depois de desfazer uma alteração de convidado (o `RepositorioViagens.relerViagem`). */
        relerViagem: suspend (UUID) -> Unit = {},
    ) {
        injetarEngine(
            SyncEngine(
                banco = banco,
                api = api,
                relogio = relogio,
                usuarioAtual = usuarioAtual,
                envioDeComprovante = envioDeComprovante,
                registrar = registrar,
                avisos = avisos,
                relerViagem = relerViagem,
            ),
        )
        if (estaConectado()) pedirSync(forcar = true)
    }

    /** Liga um engine pronto sem disparar sync (o `injetarSyncActor` do iOS: os testes injetam a `FakeSyncApi`). */
    fun injetarEngine(engine: SyncEngine) {
        this.engine = object : MotorDeSync {
            override suspend fun sync(userId: String, forcar: Boolean): Int = engine.sync(userId, forcar)
            override suspend fun contarPendentes(userId: String): Int = engine.contarPendentes(userId)
        }
    }

    /** Liga um motor falso (os testes de concorrência da fila, que pausam no fim da volta). */
    internal fun injetarMotor(motor: MotorDeSync) {
        this.engine = motor
    }

    /**
     * Dispara [sync] sem esperar: é o gatilho das edições locais (`pedirSync()`,
     * sem `forcar`, para respeitar o backoff). A [Job] devolvida serve aos testes.
     */
    fun pedirSync(forcar: Boolean = false): Job = escopo.launch { sync(forcar) }

    /**
     * A conectividade mudou (`observeNetwork` do iOS): só a borda
     * desconectado → conectado dispara `sync(forcar = true)` — conectado →
     * conectado e as quedas não fazem nada.
     */
    internal fun aoMudarRede(conectado: Boolean): Job? {
        val voltou = synchronized(travaRede) {
            (conectado && !estavaConectado).also { estavaConectado = conectado }
        }
        if (!voltou) return null
        registrar("SyncManager: conexão voltou, sync forçado")
        return pedirSync(forcar = true)
    }

    /**
     * Apaga do banco viagens, dias e gastos com `deletadoEm` mais velho que
     * [PRAZO_MORTO] e `syncStatus == synced` — o `DELETE` já subiu e o servidor
     * não devolve o item de novo. Apagado **não enviado** fica por mais velho
     * que seja: a limpeza não pode impedir o `DELETE` de subir (senão o
     * registro voltaria na próxima leitura). A viagem leva dias e gastos pela
     * cascata; o dia leva os gastos dele.
     */
    suspend fun limparDadosMortos(banco: SoftSpendDatabase, agora: Instant = Instant.now(relogio)) {
        val userId = usuarioAtual()
        if (userId.isNullOrEmpty()) {
            registrar("limparDadosMortos: sem usuário logado, ignorado")
            return
        }
        val limite = agora.minus(PRAZO_MORTO)
        try {
            banco.withTransaction {
                val viagens = banco.cicloDao().apagarMortos(userId, limite)
                val dias = banco.diaDao().apagarMortos(userId, limite)
                val gastos = banco.gastoDao().apagarMortos(userId, limite)
                registrar("limparDadosMortos: $viagens viagem(ns), $dias dia(s) e $gastos gasto(s) apagados")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            registrar("limparDadosMortos: falha (${e.javaClass.simpleName})")
        }
    }

    /**
     * O `sync(forcar:)` do iOS. Um pedido que chega durante um `sync` não é
     * descartado: roda mais uma volta no fim, e o `forcar` dela junta (OU)
     * tudo que foi pedido **durante a anterior** — senão um pedido forçado
     * chegado no meio se perderia.
     *
     * No iOS o manager é `@MainActor` e nada chega entre a última conferência
     * da fila e a liberação; aqui os pedidos vêm de outras threads do
     * [escopo]. Por isso os dois lados conferem de novo depois de agir:
     * - quem roda, depois de liberar [isSyncing], olha a fila outra vez e, se
     *   houver pedido, tenta mais uma rodada;
     * - quem guarda o pedido olha [isSyncing] outra vez e, se já foi liberado,
     *   tenta rodar ele mesmo.
     *
     * Pelo menos um dos dois vê o que o outro fez, e o `compareAndSet` segue
     * decidindo quem roda: nunca há duas voltas ao mesmo tempo e o último
     * pedido sempre é atendido. Sem recursão: o laço só repete com pedido
     * guardado, e cada rodada o consome ou o deixa para quem está rodando.
     */
    suspend fun sync(forcar: Boolean = false) {
        val eng = engine
        if (eng == null) {
            registrar("SyncManager: engine ainda não configurado")
            return
        }
        var forcarAtual = forcar
        while (rodada(eng, forcarAtual)) {
            if (!haPedidoPendente()) return
            registrar("SyncManager: pedido chegou no fim do sync, mais uma rodada")
            // O `forcar` do pedido está guardado na fila e entra na volta pelo OU.
            forcarAtual = false
        }
    }

    /**
     * Uma rodada do [sync]: pega a vez com o `compareAndSet` e roda as voltas
     * até a fila esvaziar. Devolve `true` quando a fila precisa ser conferida
     * de novo (rodou e liberou, ou guardou o pedido e viu o sync ser liberado
     * nesse meio); `false` quando não há mais nada a fazer aqui.
     */
    private suspend fun rodada(eng: MotorDeSync, forcar: Boolean): Boolean {
        if (_isSyncing.value) return guardarEConferir(forcar)
        val userIdInicial = usuarioAtual().orEmpty()
        if (!estaConectado()) {
            // Nenhuma etapa roda e nenhuma requisição sai, mas a faixa
            // "N alterações aguardando envio" reflete o que está na fila — sem
            // isso ela some justamente quando há gastos novos esperando para subir.
            val pendentes = if (userIdInicial.isEmpty()) {
                0
            } else {
                try {
                    eng.contarPendentes(userIdInicial)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    registrar("SyncManager: contagem de pendentes falhou (${e.javaClass.simpleName})")
                    null
                }
            }
            if (pendentes != null) _pendentesRestantes.value = pendentes
            registrar("SyncManager: sem conexão, sync ignorado (pendentes=${_pendentesRestantes.value})")
            return false
        }
        if (userIdInicial.isEmpty()) {
            registrar("SyncManager: sem usuário logado, sync ignorado")
            return false
        }
        if (!_isSyncing.compareAndSet(expect = false, update = true)) {
            // Perdeu a corrida para outra chamada entre a checagem e aqui: o
            // pedido fica guardado igual, e quem ganhou roda a volta lembrada.
            return guardarEConferir(forcar)
        }
        try {
            var forcarAtual = forcar
            do {
                // O usuário pode ter trocado durante a volta anterior (logout, ou
                // logout + login de outra conta): cada volta usa quem está logado
                // agora, e sem ninguém logado o laço para — os pedidos guardados
                // de uma conta não rodam com o login de outra.
                val userId = usuarioAtual().orEmpty()
                if (userId.isEmpty()) {
                    registrar("SyncManager: ninguém logado, voltas restantes canceladas")
                    limparPedidos()
                    break
                }
                // Consome a fila no início da volta: o que chegar daqui em
                // diante pede a próxima, e um `forcar` já guardado (inclusive de
                // antes desta rodada) entra nesta pelo OU.
                forcarAtual = recolherPedido() || forcarAtual
                registrar("SyncManager: iniciando sync para o usuário logado, forcar=$forcarAtual")
                val restantes = eng.sync(userId, forcar = forcarAtual)
                // A contagem é das alterações do dono da volta: com outra conta já
                // logada, a faixa não pode mostrar as pendências da anterior.
                val logadoAgora = usuarioAtual().orEmpty()
                _pendentesRestantes.value = when {
                    logadoAgora == userId -> restantes
                    logadoAgora.isEmpty() -> 0
                    else -> eng.contarPendentes(logadoAgora)
                }
                registrar("SyncManager: sync finalizado, pendentes restantes=$restantes")
                forcarAtual = false
            } while (haPedidoPendente())
            // Só os testes ligam: pausa entre a última conferência e a liberação.
            antesDeLiberar?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            registrar("SyncManager: rodada do sync falhou (${e.javaClass.simpleName})")
            limparPedidos()
        } finally {
            _isSyncing.value = false
        }
        return true
    }

    /**
     * Gancho dos testes, chamado depois da última conferência da fila e antes
     * de liberar [isSyncing] — a janela em que um pedido se perdia. `null` em produção.
     */
    internal var antesDeLiberar: (suspend () -> Unit)? = null

    // region Fila de pedidos (T9)

    /**
     * Guarda o pedido para quem está rodando e confere de novo se ainda há
     * alguém rodando: se o sync foi liberado entre a primeira olhada e a
     * guarda, quem rodava pode não ter visto o pedido, e `true` manda tentar
     * de novo daqui.
     */
    private fun guardarEConferir(forcar: Boolean): Boolean {
        guardarPedido(forcar)
        if (_isSyncing.value) {
            registrar("SyncManager: sync já em andamento, pedido guardado para o fim")
            return false
        }
        return true
    }

    private fun guardarPedido(forcar: Boolean) = synchronized(travaPedidos) {
        pedidoPendente = true
        forcarPendente = forcarPendente || forcar
    }

    private fun limparPedidos() = synchronized(travaPedidos) {
        pedidoPendente = false
        forcarPendente = false
    }

    /** Tira o pedido da fila e devolve o `forcar` que estava guardado com ele. */
    private fun recolherPedido(): Boolean = synchronized(travaPedidos) {
        pedidoPendente = false
        forcarPendente.also { forcarPendente = false }
    }

    private fun haPedidoPendente(): Boolean = synchronized(travaPedidos) { pedidoPendente }

    // endregion

    companion object {
        private const val TAG = "SyncManager"

        /** Apagado e sincronizado há mais tempo que isto sai do aparelho na limpeza. */
        val PRAZO_MORTO: Duration = Duration.ofDays(7)
    }
}

/**
 * O que o [SyncManager] usa do [SyncEngine]: uma volta e a contagem da fila.
 * Existe só para os testes trocarem o engine por um falso que pausa no fim
 * da volta; em produção é sempre o [SyncEngine].
 */
internal interface MotorDeSync {
    suspend fun sync(userId: String, forcar: Boolean): Int
    suspend fun contarPendentes(userId: String): Int
}
