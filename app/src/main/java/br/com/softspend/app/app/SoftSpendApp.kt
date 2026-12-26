package br.com.softspend.app.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.network.MonitorDeRede
import br.com.softspend.app.services.ApagarDadosLocais
import br.com.softspend.app.services.ArmazemDeChaveKeystore
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.AvisosSalvos
import br.com.softspend.app.services.AvisadorDoWidget
import br.com.softspend.app.services.AgendadorDoAparelho
import br.com.softspend.app.services.LembreteFimDoDiaApp
import br.com.softspend.app.services.Biometria
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioSalvo
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.ComprovanteCrypto
import br.com.softspend.app.services.EnvioDeComprovanteDoAparelho
import br.com.softspend.app.services.GuardaDeCotacoes
import br.com.softspend.app.services.GuardaValoresDeTexto
import br.com.softspend.app.services.NotaRecebida
import br.com.softspend.app.services.NotasCifradas
import br.com.softspend.app.services.NotificacoesDoAparelho
import br.com.softspend.app.services.PrimeiroPlano
import br.com.softspend.app.services.PastaDeRelatorios
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.SyncManager
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.widget.AvisadorDoGlance
import br.com.softspend.app.widget.redesenharWidgets
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun podeVarrerNotas(userId: String?, soEmMemoria: Boolean, emQuarentena: Boolean): Boolean =
    !userId.isNullOrEmpty() && !soEmMemoria && !emQuarentena

/**
 * O `SoftexVamoApp` do iOS: o grafo de serviços do app. O `AuthService` (que
 * monta `NetworkManager` + cofre Keystore + usuário salvo) é criado preguiçoso
 * — quem não precisa de sessão não toca no Keystore.
 */
class SoftSpendApp : Application() {
    /** Redesenha o widget "hoje" (fase 9c); `services` só conhece a interface. */
    private val avisadorDoWidget: AvisadorDoWidget by lazy { AvisadorDoGlance(this) }

    /**
     * A nota do "Compartilhar": a sessão, o container e a `ReceberNotaActivity`
     * precisam da mesma instância (só na memória). Pública para a porta de
     * entrada guardar a nota sem acordar a sessão nem o cofre.
     */
    val notaRecebida = NotaRecebida()

    /** As voltas do app ao primeiro plano (o `onStart` do processo); o container as entrega ao Detalhe da viagem. */
    private val primeiroPlano = PrimeiroPlano()

    /** A última cotação usada em cada moeda: o Lançar grava e a saída de sessão apaga. */
    private val guardaCotacoes: GuardaValoresDeTexto by lazy { GuardaDeCotacoes(this) }

    /** Sair e apagar a conta desligam o bloqueio e descartam a nota compartilhada que esperava. */
    val authService: AuthService by lazy {
        AuthService.doAparelho(
            this,
            avisadorDoWidget,
            desligarBloqueio = { bloqueio.desligar() },
            esvaziarNotaRecebida = notaRecebida::esvaziar,
            cancelarLembrete = { lembreteFimDoDia.sair() },
            apagarCotacoes = guardaCotacoes::apagarTudo,
        )
    }

    /**
     * O lembrete de fim do dia: UM alarme inexato, sem permissão nova
     * (`LembreteFimDoDiaApp`). Replaneja pelo `PainelHojeAtualizador`, ao abrir
     * o app e ao mudar a chave do Perfil; o receiver relê o banco ao disparar.
     */
    val lembreteFimDoDia: LembreteFimDoDiaApp by lazy {
        LembreteFimDoDiaApp(
            agendador = AgendadorDoAparelho(this, notificacoes),
            guarda = avisosSalvos,
            pedido = notificacoes,
            usuarioAtual = { authService.usuarioAtual?.id },
            lerViagens = { _, hoje -> container.viagensDoLembrete(hoje) },
            semEspaco = { container.bancoSoEmMemoria },
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            // Lido no disparo (no receiver), não ao agendar.
            bloqueioAtivo = { bloqueio.ativo.value },
        )
    }

    /**
     * O bloqueio do app por digital, rosto ou senha (`services/BloqueioDoApp.kt`):
     * vive o processo inteiro — o primeiro `onStart` dele é a partida a frio.
     */
    val bloqueio: BloqueioDoApp by lazy {
        BloqueioDoApp(
            guarda = BloqueioSalvo(this),
            agora = SystemClock::elapsedRealtime,
            temSessao = { authService.autenticado },
            celularTemTrava = { Biometria.celularTemTrava(this) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        // O canal "Avisos de diária" (fase 6a): sem ele a notificação não aparece.
        notificacoes.criarCanal()
        // Relatório que sobrou de uma exportação anterior (o app foi fechado
        // com a folha aberta): dado financeiro não fica no cache (§7.4). A
        // pasta da câmera do sistema (comprovante em texto puro) também sai.
        Thread {
            PastaDeRelatorios.apagarTodos(cacheDir)
            File(cacheDir, ApagarDadosLocais.PASTA_CAMERA).deleteRecursively()
        }.start()
        // O tempo "fora do app" é do processo, não de uma Activity: abrir ou
        // fechar o formulário do atalho dentro do SoftSpend não reinicia os 30 s.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                bloqueio.aoComecar()
                // Exclusão de conta que não terminou de apagar os dados locais
                // (docs/exclusao-de-conta.md): retoma a cada abertura até concluir.
                authService.retomarExclusoesPendentes()
                observarMudancasDoBloqueio()
                // Abrir o app traz o alarme do lembrete de volta (reiniciar o
                // celular o apaga; não há receiver de boot) e relê a permissão.
                escopoDoApp.launch { lembreteFimDoDia.replanejarAgora() }
                // Viagem compartilhada: o Detalhe aberto relê a viagem (sem push nesta versão).
                primeiroPlano.voltou()
            }
            override fun onStop(owner: LifecycleOwner) = bloqueio.aoParar()
        })
    }

    private var observandoBloqueio = false

    /** O widget acompanha a chave do Perfil; o coletor só nasce quando há tela (não numa acordada só do widget). */
    private fun observarMudancasDoBloqueio() {
        if (observandoBloqueio) return
        observandoBloqueio = true
        escopoDoApp.launch {
            bloqueio.ativo.drop(1).collect {
                withContext(Dispatchers.IO) {
                    try {
                        redesenharWidgets(this@SoftSpendApp)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "widget não redesenhou na troca do bloqueio (${e::class.simpleName})")
                    }
                }
            }
        }
    }

    /**
     * As notas cifradas no aparelho (fase 5a, docs/comprovante-android.md
     * §4.1): `noBackupFilesDir/comprovantes/`, chave `softspend.comprovante` no Keystore.
     */
    val notas: NotasCifradas by lazy {
        NotasCifradas(noBackupFilesDir, ComprovanteCrypto(ArmazemDeChaveKeystore()))
    }

    /**
     * A fila "sem viagem" (fase 5e, docs/comprovante-android.md §10): JSON em
     * `noBackupFilesDir/compras-aguardando-viagem.json`. A fase 5 não a
     * alimenta — nenhum caminho chama `adicionar` até a fase 6.
     */
    val filaCompras: ComprasAguardandoViagem by lazy {
        ComprasAguardandoViagem(File(noBackupFilesDir, ComprasAguardandoViagem.NOME_ARQUIVO))
    }

    /** O `NetworkMonitor.shared` do iOS (`NWPathMonitor` aqui vira um `ConnectivityManager.NetworkCallback`). */
    val monitorDeRede: MonitorDeRede by lazy { MonitorDeRede(this) }

    /** O `SyncManager.shared` do iOS: gatilhos e fila de pedidos do sync (fase 3c, docs/sync-android.md §5). */
    val syncManager: SyncManager by lazy {
        SyncManager(
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            estaConectado = { monitorDeRede.isConnected },
            usuarioAtual = { authService.usuarioAtual?.id },
            mudancasDeRede = monitorDeRede.conectado,
        )
    }

    /** Canal, envio e permissão das notificações (fase 6a); a `MainActivity` liga o pedido. */
    val notificacoes: NotificacoesDoAparelho by lazy { NotificacoesDoAparelho(this) }

    /**
     * O aviso de diária (fase 6a, docs/open-finance-e-atalhos-android.md §3):
     * a espera pela permissão roda no escopo do app, não no da tela que salvou.
     */
    /** As preferências `avisos`: a dos avisos de diária, a do lembrete e a marca do pedido (uma instância só). */
    private val avisosSalvos: AvisosSalvos by lazy { AvisosSalvos(this) }

    val avisosDeDiaria: AvisosDeDiaria by lazy {
        AvisosDeDiaria(
            guarda = avisosSalvos,
            notificador = notificacoes,
            permissao = notificacoes,
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            bloqueioAtivo = { bloqueio.ativo.value },
        )
    }

    /** O "hoje" do app (docs/telas-android.md §2.2): único, lido por todos os ViewModels. */
    val relogio: RelogioDoDia by lazy {
        RelogioDoDia(
            fuso = ::fusoDoCelular,
            // Trocar de fuso sem virar a data não emite no `hoje`; a hora local
            // do lembrete mudou mesmo assim, então ele replaneja relendo o banco.
            aoTrocarFuso = {
                escopoDoApp.launch { lembreteFimDoDia.replanejarAgora() }
            },
        )
    }

    /** A fábrica manual das dependências das telas (docs/telas-android.md §4). */
    val container: ContainerDoApp by lazy {
        ContainerDoApp(
            authService = authService,
            syncManager = syncManager,
            relogio = relogio,
            estaConectado = { monitorDeRede.isConnected },
            contexto = this,
            guardaCotacoes = guardaCotacoes,
            notas = notas,
            notaRecebida = notaRecebida,
            filaCompras = filaCompras,
            avisos = avisosDeDiaria,
            avisadorDoWidget = avisadorDoWidget,
            bloqueio = bloqueio,
            lembrete = lembreteFimDoDia,
            primeiroPlano = primeiroPlano,
            redeConectada = monitorDeRede.conectado,
        )
    }

    /** Escopo do que vive o app inteiro (o atualizador do resumo do widget). */
    private val escopoDoApp = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * O `MainView.onAppear` do iOS (docs/sync-android.md §5): abre o banco
     * (fora da thread principal), liga o `SyncEngine` — o `configure` dispara
     * o `sync(forcar = true)` da abertura quando há conexão — e limpa os
     * registros mortos.
     */
    suspend fun prepararSync() {
        val banco = container.banco()
        val api = authService.apiDeSync
        if (api == null) {
            Log.w(TAG, "prepararSync: o NetworkManager não expõe SyncApi; sync não configurado")
        } else {
            syncManager.configure(
                banco,
                api,
                EnvioDeComprovanteDoAparelho(api, notas),
                avisos = container.avisosDaViagem,
                // O repositório fica pronto logo abaixo; a releitura só roda no fim de um sync.
                relerViagem = { cicloId -> container.repositorio.value?.relerViagem(cicloId) },
            )
        }
        container.prepararRepositorio(banco)
        // O resumo do widget passa a seguir as viagens (§3.2 de docs/paridade-android.md).
        container.iniciarPainelHoje(escopoDoApp)
        syncManager.limparDadosMortos(banco, Instant.now())
        varrerNotasOrfas(banco)
    }

    /**
     * A varredura de notas órfãs, junto com o `limparDadosMortos` (§4.1). Não
     * roda com o banco só em memória (as linhas de verdade estão no disco) nem
     * com banco em quarentena (as linhas antigas estão no backup).
     */
    private suspend fun varrerNotasOrfas(banco: SoftSpendDatabase) {
        val userId = authService.usuarioAtual?.id.orEmpty()
        if (!podeVarrerNotas(userId, container.bancoSoEmMemoria, container.bancoEmQuarentena)) return
        try {
            val vivos = banco.gastoDao().listarPonteirosDeComprovante(userId)
            withContext(Dispatchers.IO) { notas.varrerOrfaos(userId, vivos, Instant.now()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "varredura de notas: falhou (${e::class.simpleName})")
        }
    }

    private companion object {
        const val TAG = "SoftSpendApp"
    }
}
