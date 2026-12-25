package br.com.softspend.app.app

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.network.ListasAPI
import br.com.softspend.app.network.NetworkManager
import br.com.softspend.app.services.AplicarLeitura
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.AvisadorDoWidget
import br.com.softspend.app.services.AvisosDaViagem
import br.com.softspend.app.services.ConvitesDaViagem
import br.com.softspend.app.services.PrimeiroPlano
import br.com.softspend.app.services.Biometria
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.Consentimento
import br.com.softspend.app.services.ConsentimentoSalvo
import br.com.softspend.app.services.FotoDoServidor
import br.com.softspend.app.services.GuardaDeCotacoes
import br.com.softspend.app.services.GuardaTema
import br.com.softspend.app.services.GuardaValoresDeTexto
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.NotaRecebida
import br.com.softspend.app.services.GuardaUsuarioSalvo
import br.com.softspend.app.services.NotasCifradas
import br.com.softspend.app.services.RegistroRapido
import br.com.softspend.app.services.PainelHojeAtualizador
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.ResultadoLeitura
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.ResultadoRegistro
import br.com.softspend.app.services.SyncManager
import br.com.softspend.app.services.TemaSalvo
import br.com.softspend.app.viewmodels.AbasViewModel
import br.com.softspend.app.viewmodels.ComparacaoViagensViewModel
import br.com.softspend.app.viewmodels.ConvidarViewModel
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.EntrarComCodigoViewModel
import br.com.softspend.app.viewmodels.FecharViagemViewModel
import br.com.softspend.app.viewmodels.ImportarFaturaViewModel
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import br.com.softspend.app.viewmodels.PerfilViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.ViagensViewModel
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.LembreteFimDoDiaApp
import java.time.LocalDate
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
    /** A última cotação usada em cada moeda; a mesma que a saída de sessão apaga. */
    private val guardaCotacoes: GuardaValoresDeTexto = GuardaDeCotacoes(contexto),
    /** As notas cifradas (fase 5a); `null` nos testes de navegação. */
    val notas: NotasCifradas? = null,
    /** A fila "sem viagem" (fase 5e); `null` nos testes que não a usam. */
    val filaCompras: ComprasAguardandoViagem? = null,
    /** A resposta à leitura automática (fase 5b): o Lançar pergunta, o Perfil liga e desliga. */
    val consentimento: Consentimento = ConsentimentoSalvo(contexto),
    /** A nota que chegou pelo "Compartilhar" e ainda espera o "Confirmar gasto" — só na memória. */
    val notaRecebida: NotaRecebida = NotaRecebida(),
    /** Escopo que vive o app inteiro: o "Importar" da fatura roda aqui (D7), não no da tela. */
    private val escopoDoApp: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** O aviso de diária (fase 6a); `null` nos testes que não o usam. */
    val avisos: AvisosDeDiaria? = null,
    /** Quem avisa o widget que o resumo mudou (fase 9b: nenhum; a 9c liga o Glance). */
    private val avisadorDoWidget: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
    /** O bloqueio do app (a linha "Bloquear o app" do Perfil); `null` esconde a linha nos testes. */
    val bloqueio: BloqueioDoApp? = null,
    /** O celular tem bloqueio de tela (sem ele, "Bloquear o app" não liga). */
    private val celularTemTrava: () -> Boolean = { Biometria.celularTemTrava(contexto) },
    /** O lembrete de fim do dia (o alarme único); `null` nos testes que não o usam. */
    val lembrete: LembreteFimDoDiaApp? = null,
    /** Os avisos da viagem compartilhada (o motor e a leitura publicam; as telas mostram uma vez). */
    val avisosDaViagem: AvisosDaViagem = AvisosDaViagem(),
    /** As voltas do app ao primeiro plano: o Detalhe da viagem relê a viagem aberta. */
    val primeiroPlano: PrimeiroPlano = PrimeiroPlano(),
    /** A rede observada (`MonitorDeRede.conectado`): "Remover" e "Sair" desligam sem ela. */
    private val redeConectada: StateFlow<Boolean> = MutableStateFlow(true),
) {
    /**
     * Convite e participantes da viagem compartilhada;
     * `null` enquanto o repositório não está pronto ou sem as rotas no `AuthService`.
     */
    fun convites(): ConvitesDaViagem? {
        val api = authService.apiDeViagemCompartilhada ?: return null
        val repo = _repositorio.value ?: return null
        return ConvitesDaViagem(api, repo)
    }

    /** O mesmo [convites] para a fábrica, que já tem o [repositorio] montado. */
    private fun convitesDa(repositorio: RepositorioViagens): ConvitesDaViagem =
        ConvitesDaViagem(
            authService.apiDeViagemCompartilhada
                ?: throw IllegalStateException("O AuthService não expõe as rotas da viagem compartilhada"),
            repositorio,
        )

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
            viagensDoPainel = { _ ->
                repositorio.filterNotNull().flatMapLatest { it.observarViagensDoPainel(relogio.hoje) }
            },
            hoje = relogio.hoje,
            arquivo = PainelHoje.arquivo(contexto),
            avisador = avisadorDoWidget,
            usuarioAtual = { authService.usuarioAtual?.id },
            soEmMemoria = { bancoSoEmMemoria },
            // Um ponto só: a mesma leitura replaneja o alarme do lembrete de fim do dia.
            aoLer = { userId, viagem -> lembrete?.replanejar(listOfNotNull(viagem), userId, Instant.now()) },
        ).iniciar(escopo)
    }

    /**
     * As viagens do lembrete de fim do dia: a viagem do início do usuário
     * logado para [hoje], lida do banco (a mesma consulta do
     * `observarViagemDoInicio`), nunca de uma lista de tela. Funciona também
     * com o app frio, acordado só pelo alarme. Lança quando o banco não lê.
     */
    suspend fun viagensDoLembrete(hoje: LocalDate): List<Viagem> {
        val banco = banco()
        val repo = _repositorio.value ?: repositorio(
            authService.apiDeListas ?: throw IllegalStateException("O AuthService não expõe ListasAPI"),
            banco,
        )
        return listOfNotNull(repo.observarViagemDoInicio(flowOf(hoje)).first())
    }

    private var bancoCache: SoftSpendDatabase? = null
    var semEspacoNoDisco: Boolean = false
        private set

    /** O banco não abriu por um erro passageiro (ocupado, sem permissão) e está só em memória. */
    var aberturaPassageira: Boolean = false
        private set

    /** Só em memória, por falta de espaço ou erro passageiro: as mesmas recusas de gravação. */
    val bancoSoEmMemoria: Boolean get() = semEspacoNoDisco || aberturaPassageira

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
            aberturaPassageira = abertura.aberturaPassageira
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
        semEspaco = { bancoSoEmMemoria },
        bancoPassageiro = { aberturaPassageira },
        pedirEnvio = { syncManager.pedirSync() },
        pedirEnvioForcado = { syncManager.pedirSync(forcar = true) },
        notas = notas,
        avisos = avisosDaViagem,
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
            semEspaco = { bancoSoEmMemoria },
            bancoPassageiro = { aberturaPassageira },
            agora = agora,
            // O "hoje" da compra no fuso do celular no momento do registro.
            fuso = relogio.fusoAgora(),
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
                        semEspaco = { bancoSoEmMemoria },
                        bancoPassageiro = { aberturaPassageira },
                    ) as T
                modelClass.isAssignableFrom(ViagensViewModel::class.java) ->
                    ViagensViewModel(repositorio, relogio) as T
                // "Comparar viagens": só lê o que já está no aparelho, sem rede.
                modelClass.isAssignableFrom(ComparacaoViagensViewModel::class.java) ->
                    ComparacaoViagensViewModel(repositorio, relogio) as T
                // O `SavedStateHandle` da entrada da pilha: traz o `cicloId` da
                // rota e guarda o que foi digitado (§2.1).
                modelClass.isAssignableFrom(NovaViagemViewModel::class.java) ->
                    NovaViagemViewModel(repositorio, relogio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(LancarGastoViewModel::class.java) ->
                    lancarGasto(repositorio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(DetalheGastoViewModel::class.java) ->
                    detalheGasto(repositorio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(TodosGastosViewModel::class.java) ->
                    TodosGastosViewModel(repositorio, relogio, extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(DetalheViagemViewModel::class.java) ->
                    DetalheViagemViewModel(
                        repositorio,
                        extras.createSavedStateHandle(),
                        primeiroPlano.voltas,
                        usuarioId = { authService.usuarioAtual?.id },
                        conectado = redeConectada,
                        // "Remover" e "Sair" (viagem compartilhada); sem as rotas, os botões não fazem nada.
                        participantes = authService.apiDeViagemCompartilhada?.let { ConvitesDaViagem(it, repositorio) },
                    ) as T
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
                    PerfilViewModel(authService, guardaTema, consentimento, avisos, bloqueio, celularTemTrava, lembrete) as T
                modelClass.isAssignableFrom(ImportarFaturaViewModel::class.java) ->
                    importarFatura(repositorio, extras.createSavedStateHandle()) as T
                // Viagem compartilhada: o código do convite fica só no ViewModel (nada no `SavedStateHandle`).
                modelClass.isAssignableFrom(ConvidarViewModel::class.java) ->
                    ConvidarViewModel(repositorio, convitesDa(repositorio), extras.createSavedStateHandle()) as T
                modelClass.isAssignableFrom(EntrarComCodigoViewModel::class.java) ->
                    EntrarComCodigoViewModel(convitesDa(repositorio)) as T
                else -> throw IllegalArgumentException("ViewModel desconhecido: $modelClass")
            }
        }

    /**
     * O Lançar com a leitura do comprovante (fase 5b): ML Kit no aparelho e
     * `POST /gastos/extrair` (só com o "sim" do consentimento, que a própria
     * [LeituraComprovante] confere). Arquivo, nota e cifra rodam fora da
     * thread principal.
     */
    private fun lancarGasto(repositorio: RepositorioViagens, salvo: SavedStateHandle): LancarGastoViewModel {
        val leitura = authService.apiDeExtracao?.let { api ->
            LeituraComprovante(consentimento, extrair = { imagem -> api.extrairGastoDeImagem(imagem) })
        }
        val ler: (suspend (Bitmap, AplicarLeitura) -> String?)? = if (leitura == null) {
            null
        } else {
            { imagem: Bitmap, aplicar: AplicarLeitura -> leitura.ler(imagem, aplicar) }
        }
        val resolvedor = contexto.contentResolver
        return LancarGastoViewModel(
            repositorio = repositorio,
            relogio = relogio,
            salvo = salvo,
            avisos = avisos,
            lembrete = lembrete,
            consentimento = consentimento,
            lerComprovante = ler,
            abrirArquivo = { uri -> withContext(Dispatchers.IO) { NotaFiscal.abrir(resolvedor, uri) } },
            abrirNotaSalva = { gastoId ->
                withContext(Dispatchers.IO) {
                    (repositorio.lerComprovante(gastoId) as? ResultadoLeitura.Aberta)
                        ?.let { NotaFiscal.decodificar(it.bytes) }
                }
            },
            baixarMiniatura = { url -> FotoDoServidor.baixar(clienteFotos, url)?.let { NotaFiscal.decodificar(it) } },
            trabalho = Dispatchers.IO,
            cotacaoApi = authService.apiDeCotacao,
            guardaCotacoes = guardaCotacoes,
        )
    }

    /**
     * O Detalhe com o comprovante (fase 5c, §8.4): a nota local abre pela
     * `lerComprovante`; a foto do servidor baixa pelo cliente OkHttp comum,
     * **sem** cabeçalho de autorização (o `AsyncImage` do iOS também não manda
     * token). Arquivo, nota e download rodam fora da thread principal.
     */
    private fun detalheGasto(repositorio: RepositorioViagens, salvo: SavedStateHandle): DetalheGastoViewModel {
        val resolvedor = contexto.contentResolver
        return DetalheGastoViewModel(
            repositorio = repositorio,
            salvo = salvo,
            lerNotaSalva = { gastoId -> withContext(Dispatchers.IO) { repositorio.lerComprovante(gastoId) } },
            abrirArquivo = { uri -> withContext(Dispatchers.IO) { NotaFiscal.abrir(resolvedor, uri) } },
            baixarFoto = { url -> FotoDoServidor.baixar(clienteFotos, url) },
            trabalho = Dispatchers.IO,
            relogio = relogio,
            usuarioId = { authService.usuarioAtual?.id },
        )
    }

    /**
     * "Importar fatura do cartão" (fase 5d, §9): o sync roda no escopo do
     * `SyncManager` (a tela só espera) e o "Importar" no [escopoDoApp] (D7:
     * sair da tela não o cancela). O arquivo é lido fora da thread principal.
     */
    private fun importarFatura(repositorio: RepositorioViagens, salvo: SavedStateHandle): ImportarFaturaViewModel {
        val resolvedor = contexto.contentResolver
        return ImportarFaturaViewModel(
            repositorio = repositorio,
            api = authService.apiDeFatura ?: throw IllegalStateException("O AuthService não expõe as rotas da fatura"),
            sincronizar = { syncManager.pedirSync(forcar = true) },
            consentimento = consentimento,
            escopoDoApp = escopoDoApp,
            salvo = salvo,
            hoje = { relogio.hoje.value },
            abrirArquivo = { uri -> withContext(Dispatchers.IO) { ArquivoFatura.abrir(resolvedor, uri) } },
        )
    }

    /** O cliente das fotos do servidor: o mesmo pool do `NetworkManager`, sem autenticação. */
    private val clienteFotos = NetworkManager.clientePadrao(leitura = 8.seconds, total = 60.seconds)
}
