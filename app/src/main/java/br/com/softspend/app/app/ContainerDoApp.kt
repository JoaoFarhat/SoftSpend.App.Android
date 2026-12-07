package br.com.softspend.app.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.network.ListasAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.GuardaTema
import br.com.softspend.app.services.GuardaUsuarioSalvo
import br.com.softspend.app.services.NotasCifradas
import br.com.softspend.app.services.RegistroRapido
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.ResultadoRegistro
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
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** O aviso de diária (fase 6a); `null` nos testes que não o usam. */
    val avisos: AvisosDeDiaria? = null,
) {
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

    /** Uma abertura por vez: o atalho "Registrar gasto" (fase 6b) e o `prepararSync` podem pedir juntos. */
    private val travaDoBanco = Mutex()

    /** Abre (uma vez só) o banco do aparelho; chamado do `prepararSync` e do registro rápido. */
    suspend fun banco(): SoftSpendDatabase = bancoCache ?: travaDoBanco.withLock {
        bancoCache ?: withContext(Dispatchers.IO) {
            val abertura = BancoLocal.abertura(contexto)
            semEspacoNoDisco = abertura.semEspacoNoDisco
            bancoEmQuarentena = abertura.pastaDeBackup != null ||
                contexto.filesDir.listFiles()?.any { it.isDirectory && it.name.startsWith(BancoLocal.PREFIXO_BACKUP) } == true
            abertura.banco.also { bancoCache = it }
        }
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
    fun repositorio(
        api: ListasAPI,
        banco: SoftSpendDatabase,
        /** Quem é o dono das leituras e gravações; o registro rápido usa o `user_data` salvo. */
        usuarioAtual: suspend () -> String? = { authService.usuarioAtual?.id },
    ): RepositorioViagens = RepositorioViagens(
        banco = banco,
        api = api,
        usuarioAtual = usuarioAtual,
        estaConectado = estaConectado,
        semEspaco = { semEspacoNoDisco },
        pedirEnvio = { syncManager.pedirSync() },
        notas = notas,
    )

    /**
     * O registro do atalho "Registrar gasto" (fase 6b,
     * docs/open-finance-e-atalhos-android.md §4.3). Abre o banco (o atalho pode
     * ser a primeira coisa a acordar o app) e monta um repositório do
     * **`user_data` salvo**, não da sessão: sem token legível a compra ainda
     * grava no aparelho e o sync sobe depois. Nada aqui chama a rede.
     */
    suspend fun registrarRapido(
        valor: String,
        estabelecimento: String,
        usuario: GuardaUsuarioSalvo,
        agora: Instant = Instant.now(),
    ): ResultadoRegistro = withContext(Dispatchers.IO) {
        val fila = filaCompras ?: throw IllegalStateException("A fila \"sem viagem\" não foi ligada")
        val banco = banco()
        val api = authService.apiDeListas ?: throw IllegalStateException("O AuthService não expõe ListasAPI")
        val dono: suspend () -> String? = { usuario.ler()?.id?.takeIf { it.isNotEmpty() } }
        RegistroRapido.registrar(
            valor = valor,
            estabelecimento = estabelecimento,
            usuario = usuario,
            fila = fila,
            repositorio = repositorio(api, banco, usuarioAtual = dono),
            semEspaco = { semEspacoNoDisco },
            agora = agora,
            avisos = avisos,
        )
    }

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
                    LancarGastoViewModel(repositorio, relogio, extras.createSavedStateHandle(), avisos) as T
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
                    PerfilViewModel(authService, guardaTema, avisos) as T
                else -> throw IllegalArgumentException("ViewModel desconhecido: $modelClass")
            }
        }
}
