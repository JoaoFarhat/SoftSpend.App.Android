package br.com.softspend.app.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.network.ListasAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.AvisadorDoWidget
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.GuardaTema
import br.com.softspend.app.services.NotasCifradas
import br.com.softspend.app.services.PainelHojeAtualizador
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.SyncManager
import br.com.softspend.app.services.TemaSalvo
import br.com.softspend.app.viewmodels.AbasViewModel
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.FecharViagemViewModel
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import br.com.softspend.app.viewmodels.PerfilViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.ViagensViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * O grafo de serviços das telas (docs/telas-android.md §4): sem Hilt/Koin,
 * uma fábrica manual que entrega `repositorio`, `syncManager`, `relogio` e
 * `authService` aos ViewModels. Criado pelo [SoftSpendApp]; o banco abre
 * preguiçoso e fora da thread principal ([banco]).
 */
class ContainerDoApp(
    val authService: AuthService,
    val syncManager: SyncManager,
    val relogio: RelogioDoDia,
    /** Conectividade consultada antes de chamar a rede (produção: o `MonitorDeRede`). */
    private val estaConectado: () -> Boolean,
    private val contexto: Context,
    /** O tema de Perfil e ajustes; a raiz (`MainActivity`) observa o mesmo. */
    val guardaTema: GuardaTema = TemaSalvo(contexto),
    /** As notas cifradas (fase 5a); `null` nos testes de navegação. */
    val notas: NotasCifradas? = null,
    /** A fila "sem viagem" (fase 5e); `null` nos testes que não a usam. */
    val filaCompras: ComprasAguardandoViagem? = null,
    /** Quem avisa o widget que o resumo mudou (fase 9b: nenhum; a 9c liga o Glance). */
    private val avisadorDoWidget: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
) {
    private var painelHoje: Job? = null

    /**
     * Liga (uma vez só) o [PainelHojeAtualizador] no [escopo] do app (§3.2 de
     * docs/paridade-android.md): o resumo do widget acompanha as viagens do
     * usuário logado e o "hoje" do [relogio]; sem usuário, o arquivo sai.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun iniciarPainelHoje(escopo: CoroutineScope) {
        if (painelHoje != null) return
        painelHoje = PainelHojeAtualizador(
            usuario = authService.estado.map { it.usuarioAtual?.id },
            // O repositório lê o mesmo `usuarioAtual`; até ele ficar pronto, nada é gravado.
            viagensDoUsuario = { _ -> repositorio.filterNotNull().flatMapLatest { it.observarViagens() } },
            hoje = relogio.hoje,
            arquivo = PainelHoje.arquivo(contexto),
            avisador = avisadorDoWidget,
            usuarioAtual = { authService.usuarioAtual?.id },
        ).iniciar(escopo)
    }

    private var bancoCache: SoftSpendDatabase? = null
    var semEspacoNoDisco: Boolean = false
        private set

    /**
     * Há banco antigo em quarentena (agora ou numa abertura anterior): as
     * linhas antigas, com os ponteiros das notas, estão no backup — a
     * varredura de órfãos não roda, porque apagaria notas que o backup aponta.
     */
    var bancoEmQuarentena: Boolean = false
        private set

    private val _repositorio = MutableStateFlow<RepositorioViagens?>(null)

    /** O `RepositorioViagens` pronto (banco aberto + `apiDeListas`); `null` até [prepararRepositorio]. */
    val repositorio: StateFlow<RepositorioViagens?> = _repositorio.asStateFlow()

    /** Abre (uma vez só) o banco do aparelho; chamado do `prepararSync`. */
    suspend fun banco(): SoftSpendDatabase = bancoCache ?: withContext(Dispatchers.IO) {
        val abertura = BancoLocal.abertura(contexto)
        semEspacoNoDisco = abertura.semEspacoNoDisco
        bancoEmQuarentena = abertura.pastaDeBackup != null ||
            contexto.filesDir.listFiles()?.any { it.isDirectory && it.name.startsWith(BancoLocal.PREFIXO_BACKUP) } == true
        abertura.banco.also { bancoCache = it }
    }

    /** Monta o `RepositorioViagens` com o banco aberto e a `apiDeListas` do `AuthService`. */
    fun prepararRepositorio(banco: SoftSpendDatabase) {
        val api = authService.apiDeListas ?: return
        _repositorio.value = repositorio(api, banco)
    }

    /** Liga um banco já aberto (os testes injetam o banco em memória). */
    fun usarBanco(banco: SoftSpendDatabase) {
        bancoCache = banco
    }

    /**
     * O `CiclosViewModel` do iOS, repartido por tela. `api` é o
     * `ListasAPI` — em produção o `NetworkManager` do `AuthService`.
     */
    fun repositorio(api: ListasAPI, banco: SoftSpendDatabase): RepositorioViagens = RepositorioViagens(
        banco = banco,
        api = api,
        usuarioAtual = { authService.usuarioAtual?.id },
        estaConectado = estaConectado,
        semEspaco = { semEspacoNoDisco },
        pedirEnvio = { syncManager.pedirSync() },
        notas = notas,
    )

    /** Fábrica dos ViewModels de tela, com o [repositorio] já montado. */
    fun fabrica(repositorio: RepositorioViagens): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = when {
                modelClass.isAssignableFrom(AbasViewModel::class.java) ->
                    AbasViewModel(relogio, syncManager, authService) as T
                modelClass.isAssignableFrom(InicioViewModel::class.java) ->
                    InicioViewModel(
                        repositorio,
                        relogio,
                        sincronizar = { syncManager.sync(forcar = true) },
                        fila = filaCompras,
                        usuarioId = { authService.usuarioAtual?.id },
                        semEspaco = { semEspacoNoDisco },
                    ) as T
                modelClass.isAssignableFrom(ViagensViewModel::class.java) ->
                    ViagensViewModel(repositorio, relogio) as T
                // O `SavedStateHandle` da entrada da pilha: traz o `cicloId` da
                // rota e guarda o que foi digitado (§2.1).
                modelClass.isAssignableFrom(NovaViagemViewModel::class.java) ->
                    NovaViagemViewModel(repositorio, relogio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(LancarGastoViewModel::class.java) ->
                    LancarGastoViewModel(repositorio, relogio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(DetalheGastoViewModel::class.java) ->
                    DetalheGastoViewModel(repositorio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(TodosGastosViewModel::class.java) ->
                    TodosGastosViewModel(repositorio, relogio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(DetalheViagemViewModel::class.java) ->
                    DetalheViagemViewModel(repositorio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(FecharViagemViewModel::class.java) ->
                    FecharViagemViewModel(
                        repositorio = repositorio,
                        hoje = relogio.hoje,
                        api = authService.apiDeExportacao
                            ?: throw IllegalStateException("O AuthService não expõe a rota do relatório"),
                        // O sync roda no escopo do `SyncManager`: a tela só espera (§7.4).
                        sincronizar = { syncManager.pedirSync(forcar = true) },
                        pastaCache = contexto.cacheDir,
                        salvo = extras.createSavedStateHandle(),
                    ) as T
                modelClass.isAssignableFrom(PerfilViewModel::class.java) ->
                    PerfilViewModel(authService, guardaTema) as T
                else -> throw IllegalArgumentException("ViewModel desconhecido: $modelClass")
            }
        }
}
