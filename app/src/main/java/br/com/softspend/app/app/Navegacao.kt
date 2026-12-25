package br.com.softspend.app.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navigation
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.componentes.FaixaBancoSoEmMemoria
import br.com.softspend.app.componentes.larguraLegivel
import br.com.softspend.app.componentes.textoDaFaixaDoBanco
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.textoAlteracoesAguardando
import br.com.softspend.app.scenes.ComoUsarAtalhoView
import br.com.softspend.app.scenes.CompararViagensView
import br.com.softspend.app.scenes.ConvidarView
import br.com.softspend.app.scenes.DetalheGastoView
import br.com.softspend.app.scenes.DetalheViagemView
import br.com.softspend.app.scenes.EntrarComCodigoView
import br.com.softspend.app.scenes.FecharViagemView
import br.com.softspend.app.scenes.ImportarFaturaView
import br.com.softspend.app.scenes.InicioView
import br.com.softspend.app.scenes.LancarGastoView
import br.com.softspend.app.scenes.LocalBloqueado
import br.com.softspend.app.scenes.LoginView
import br.com.softspend.app.scenes.NewCicloView
import br.com.softspend.app.scenes.PerfilView
import br.com.softspend.app.scenes.QuandoDestrancado
import br.com.softspend.app.scenes.RedefinirSenhaView
import br.com.softspend.app.scenes.RegisterView
import br.com.softspend.app.scenes.TodosGastosView
import br.com.softspend.app.scenes.ViagensView
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.DestinoDaNota
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.NotaRecebida
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.destinoDaNota
import br.com.softspend.app.tema.coresTema
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.ViagensViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rotas do app (docs/telas-android.md §2.1 — `SubViews/Rota.swift` do iOS). */
object Rotas {
    const val ENTRAR = "entrar"
    const val CADASTRO = "cadastro"
    const val REDEFINIR = "redefinir"

    /** A área logada inteira (as 3 abas); dentro dela ficam as rotas de tela. */
    const val APLICATIVO = "aplicativo"

    // Raízes das abas (mesmo nome do iOS).
    const val INICIO = "inicio"
    const val VIAGENS = "viagens"
    const val GASTOS = "gastos"
    const val PERFIL = "perfil"

    // Telas empilhadas na pilha da aba atual.
    const val NOVA_VIAGEM = "nova_viagem"
    const val EDITAR_VIAGEM = "editar_viagem/{cicloId}"
    const val VIAGEM = "viagem/{cicloId}"
    const val TODOS_GASTOS = "todos_gastos?filtro={filtro}&cicloId={cicloId}"
    const val GASTO = "gasto/{gastoId}"
    /** "+"/"Lançar sem foto" abre `lancar/{id}`; "Fotografar comprovante" abre `lancar/{id}?comFoto=true`. */
    const val LANCAR = "lancar/{cicloId}?comFoto={comFoto}&copiarDe={copiarDe}"
    const val LANCAR_EDITAR = "lancar/{cicloId}/{gastoId}"
    const val FECHAR_VIAGEM = "fechar_viagem/{cicloId}"
    /** "Importar fatura do cartão" do menu da viagem: tela cheia, sem a barra de abas. */
    const val IMPORTAR_FATURA = "importar_fatura/{cicloId}"

    /** A ajuda do atalho "Registrar gasto" (fase 6b), aberta pelo Perfil. */
    const val COMO_USAR_ATALHO = "como_usar_atalho"

    /** "Comparar viagens" (fase 11b), aberta pelo botão "Comparar" de Viagens. */
    const val COMPARAR_VIAGENS = "comparar_viagens"

    // Viagem compartilhada: o dono convida; quem recebeu o código entra.
    const val CONVIDAR = "convidar/{cicloId}"
    const val ENTRAR_COM_CODIGO = "entrar_com_codigo"

    /** Grafos das abas (uma pilha por aba). */
    const val ABA_INICIO = "aba_inicio"
    const val ABA_VIAGENS = "aba_viagens"
    const val ABA_GASTOS = "aba_gastos"

    /** Chave do e-mail que o cadastro devolve para o login
     *  ("Entrar com este e-mail" / "Esqueci minha senha"). */
    const val ARG_EMAIL = "email"
}

/** As abas na ordem (rótulo, rota do grafo, destino raiz, ícone). */
private enum class Aba(val titulo: String, val grafo: String, val raiz: String, val icone: ImageVector) {
    Inicio("Início", Rotas.ABA_INICIO, Rotas.INICIO, Icons.Filled.Home),
    Viagens("Viagens", Rotas.ABA_VIAGENS, Rotas.VIAGENS, Icons.Filled.Flight),
    Gastos("Gastos", Rotas.ABA_GASTOS, Rotas.GASTOS, Icons.Filled.ReceiptLong),
}

/** Rotas "fullScreenCover" do iOS: escondem a barra de abas. */
private fun escondeAbas(rota: String?): Boolean =
    rota != null && (
        rota.startsWith("nova_viagem") || rota.startsWith("editar_viagem") || rota.startsWith("lancar") ||
            rota.startsWith("importar_fatura")
        )

/**
 * A raiz do app: sem sessão abre "entrar"; com sessão, a área com abas. Se a
 * rede derrubar a sessão (refresh recusado → `logout` sem revogar), o estado
 * cai e a tela volta para "entrar" — com a mensagem que o `AuthService`
 * deixou (o `loginIlegivel`, por exemplo).
 */
@Composable
fun NavegacaoApp(
    authService: AuthService,
    container: ContainerDoApp,
    navController: NavHostController = rememberNavController(),
    /**
     * Os gatilhos do sync quando a área logada aparece com sessão
     * (docs/sync-android.md §5 — o `onAppear` do `MainView` do iOS): abre o
     * banco, configura o `SyncEngine` e monta o `RepositorioViagens`.
     */
    aoAbrirComSessao: suspend () -> Unit = {},
) {
    val estado by authService.estado.collectAsState()
    // O destino inicial já nasce certo: sessão salva entra direto nas abas.
    val destinoInicial = remember { if (authService.autenticado) Rotas.APLICATIVO else Rotas.ENTRAR }

    // A sessão manda na rota: entrou → aplicativo; caiu → entrar (limpa a
    // pilha inteira e os ViewModels das telas morrem junto, §2.1).
    LaunchedEffect(estado.autenticado) {
        val destino = if (estado.autenticado) Rotas.APLICATIVO else Rotas.ENTRAR
        if (navController.currentDestination?.route != destino) {
            navController.navigate(destino) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // A nota do "Compartilhar" sem ninguém logado (regra 6): avisa no "Entrar"
    // e não guarda nada. Logado, quem consome é o `AbasApp`.
    if (!estado.autenticado) NotaRecebidaSemConta(container.notaRecebida)

    NavHost(navController = navController, startDestination = destinoInicial) {
        composable(Rotas.ENTRAR) { entrada ->
            val emailVindoDoCadastro by entrada.savedStateHandle
                .getStateFlow(Rotas.ARG_EMAIL, "")
                .collectAsState()
            LoginView(
                authService = authService,
                aoCriarConta = { navController.navigate(Rotas.CADASTRO) },
                aoEsqueciSenha = { email ->
                    navController.navigate("${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}=${Uri.encode(email)}")
                },
                emailExterno = emailVindoDoCadastro.ifEmpty { null },
                onEmailExternoConsumido = { entrada.savedStateHandle.remove<String>(Rotas.ARG_EMAIL) },
            )
        }
        composable(Rotas.CADASTRO) {
            RegisterView(
                authService = authService,
                aoVoltar = { navController.popBackStack() },
                aoEntrarComEmail = { email ->
                    // Volta ao login com o e-mail preenchido e a senha limpa.
                    navController.previousBackStackEntry
                        ?.savedStateHandle
                        ?.set(Rotas.ARG_EMAIL, email)
                    navController.popBackStack()
                },
                aoEsqueciSenha = { email ->
                    // O e-mail do cadastro também espera no login da volta.
                    navController.getBackStackEntry(Rotas.ENTRAR).savedStateHandle[Rotas.ARG_EMAIL] = email
                    navController.navigate("${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}=${Uri.encode(email)}") {
                        popUpTo(Rotas.ENTRAR)
                    }
                },
            )
        }
        composable(
            route = "${Rotas.REDEFINIR}?${Rotas.ARG_EMAIL}={${Rotas.ARG_EMAIL}}",
            arguments = listOf(navArgument(Rotas.ARG_EMAIL) { type = NavType.StringType; defaultValue = "" }),
        ) { entrada ->
            val email = entrada.arguments?.getString(Rotas.ARG_EMAIL).orEmpty()
            val vm = remember(email) {
                RedefinirSenhaViewModel(
                    email = email,
                    api = authService.apiDeSessao,
                    entrar = { e, senha ->
                        authService.login(e, senha)
                        authService.autenticado
                    },
                )
            }
            RedefinirSenhaView(vm = vm, aoVoltar = { navController.popBackStack() })
        }
        composable(Rotas.APLICATIVO) {
            val repositorio by container.repositorio.collectAsState()
            LaunchedEffect(Unit) { aoAbrirComSessao() }
            val repo = repositorio
            if (repo == null) {
                Box(Modifier.fillMaxSize().background(coresTema.fundo), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = coresTema.marca)
                }
            } else {
                AbasApp(container = container, repositorio = repo)
            }
        }
    }
}

/**
 * A área logada (`MainView` do iOS): `Scaffold` com a faixa de pendentes
 * sobre a `NavigationBar` e um `NavHost` próprio com **uma pilha por aba**
 * (`navigation` + `saveState`/`restoreState`).
 */
@Composable
fun AbasApp(
    container: ContainerDoApp,
    repositorio: br.com.softspend.app.services.RepositorioViagens,
    navAbas: NavHostController = rememberNavController(),
    repositorioDaNota: Repositorio = repositorio,
) {
    val fabrica = remember(repositorio) { container.fabrica(repositorio) }
    val abas: AbasViewModel = viewModel(factory = fabrica)
    val pendentes by abas.pendentesRestantes.collectAsState()

    val entradaAtual by navAbas.currentBackStackEntryAsState()
    val rotaAtual = entradaAtual?.destination?.route
    val abaAtual = Aba.entries.firstOrNull { entradaAtual?.destination?.parent?.route == it.grafo || rotaAtual == it.grafo }

    val entrega = remember { EntregaDaNota() }
    ReceberNotaNasAbas(container = container, repositorio = repositorioDaNota, navAbas = navAbas, entrega = entrega)

    Scaffold(
        containerColor = coresTema.fundo,
        topBar = {
            FaixaBancoSoEmMemoria(textoDaFaixaDoBanco(container.semEspacoNoDisco, container.aberturaPassageira))
        },
        bottomBar = {
            Column {
                if (pendentes > 0) {
                    br.com.softspend.app.componentes.FaixaPendentes(pendentes)
                }
                if (!escondeAbas(rotaAtual)) {
                    NavigationBar(containerColor = coresTema.superficie) {
                        for (aba in Aba.entries) {
                            val selecionada = abaAtual == aba
                            NavigationBarItem(
                                selected = selecionada,
                                onClick = {
                                    if (selecionada) {
                                        // Tocar de novo na aba aberta volta à raiz dela.
                                        navAbas.popBackStack(aba.raiz, inclusive = false)
                                    } else {
                                        navAbas.navigate(aba.grafo) {
                                            popUpTo(navAbas.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                                icon = { Icon(aba.icone, contentDescription = null) },
                                label = { Text(aba.titulo) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navAbas,
            startDestination = Rotas.ABA_INICIO,
            modifier = Modifier.padding(padding),
        ) {
            navigation(route = Rotas.ABA_INICIO, startDestination = Rotas.INICIO) {
                composable(Rotas.INICIO) {
                    val vm: InicioViewModel = viewModel(factory = fabrica)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.larguraLegivel()) {
                            InicioView(
                                vm = vm,
                                usuario = abas.usuario,
                                sincronizando = abas.isSyncing.collectAsState().value,
                                aoSair = { abas.sair() },
                                irPara = { navAbas.navigate(it) },
                            )
                        }
                    }
                }
                telasCompartilhadas(navAbas, fabrica, entrega)
            }
            navigation(route = Rotas.ABA_VIAGENS, startDestination = Rotas.VIAGENS) {
                composable(Rotas.VIAGENS) {
                    val vm: ViagensViewModel = viewModel(factory = fabrica)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.larguraLegivel()) {
                            ViagensView(vm = vm, irPara = { navAbas.navigate(it) })
                        }
                    }
                }
                telasCompartilhadas(navAbas, fabrica, entrega)
            }
            navigation(route = Rotas.ABA_GASTOS, startDestination = Rotas.GASTOS) {
                composable(Rotas.GASTOS) {
                    // A raiz da aba: os gastos da viagem do Início, título grande.
                    val vm: TodosGastosViewModel = viewModel(factory = fabrica)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.larguraLegivel()) {
                            TodosGastosView(vm = vm, raiz = true, irPara = { navAbas.navigate(it) })
                        }
                    }
                }
                telasCompartilhadas(navAbas, fabrica, entrega)
            }
        }
    }
}

/**
 * As telas que podem ser empilhadas **na pilha da aba atual** (§2.1 — "a da
 * aba atual"): registradas nos três grafos para a rota resolver dentro da
 * pilha aberta.
 */
private fun NavGraphBuilder.telasCompartilhadas(
    navAbas: NavHostController,
    fabrica: androidx.lifecycle.ViewModelProvider.Factory,
    entrega: EntregaDaNota,
) {
    // Nova/Editar viagem: o ViewModel vive na entrada da pilha (o `cicloId` da
    // rota chega pelo `SavedStateHandle`); fechar = voltar, sem perguntar.
    composable(Rotas.NOVA_VIAGEM) {
        val vm: NovaViagemViewModel = viewModel(factory = fabrica)
        NewCicloView(vm = vm, aoVoltar = { navAbas.popBackStack() })
    }
    composable(
        route = Rotas.EDITAR_VIAGEM,
        arguments = listOf(navArgument(NovaViagemViewModel.ARG_CICLO_ID) { type = NavType.StringType }),
    ) {
        val vm: NovaViagemViewModel = viewModel(factory = fabrica)
        NewCicloView(vm = vm, aoVoltar = { navAbas.popBackStack() })
    }
    val irPara: (String) -> Unit = { navAbas.navigate(it) }
    val voltar: () -> Unit = { navAbas.popBackStack() }

    // Detalhe da viagem: a lista de Todos os gastos daquela viagem + o menu de ações.
    composable(
        route = Rotas.VIAGEM,
        arguments = listOf(navArgument(DetalheViagemViewModel.ARG_CICLO_ID) { type = NavType.StringType }),
    ) {
        val vm: DetalheViagemViewModel = viewModel(factory = fabrica)
        val lista: TodosGastosViewModel = viewModel(factory = fabrica)
        LarguraDaTela { DetalheViagemView(vm = vm, lista = lista, aoVoltar = voltar, irPara = irPara) }
    }
    composable(
        route = Rotas.TODOS_GASTOS,
        arguments = listOf(
            navArgument(TodosGastosViewModel.ARG_FILTRO) { type = NavType.StringType; defaultValue = "todos" },
            navArgument(TodosGastosViewModel.ARG_CICLO_ID) { type = NavType.StringType; nullable = true; defaultValue = null },
        ),
    ) {
        val vm: TodosGastosViewModel = viewModel(factory = fabrica)
        LarguraDaTela { TodosGastosView(vm = vm, raiz = false, irPara = irPara, aoVoltar = voltar) }
    }
    composable(
        route = Rotas.GASTO,
        arguments = listOf(navArgument(DetalheGastoViewModel.ARG_GASTO_ID) { type = NavType.StringType }),
    ) {
        val vm: DetalheGastoViewModel = viewModel(factory = fabrica)
        LarguraDaTela { DetalheGastoView(vm = vm, aoVoltar = voltar, irPara = irPara) }
    }
    // Lançar / editar gasto: tela cheia sem a barra (`escondeAbas`); fechar = voltar, sem perguntar.
    // Com foto: consentimento → câmera → confirmar (docs/comprovante-android.md §8.2).
    composable(
        route = Rotas.LANCAR,
        arguments = listOf(
            navArgument(LancarGastoViewModel.ARG_CICLO_ID) { type = NavType.StringType },
            navArgument(LancarGastoViewModel.ARG_COM_FOTO) { type = NavType.BoolType; defaultValue = false },
            navArgument(LancarGastoViewModel.ARG_COPIAR_DE) { type = NavType.StringType; nullable = true; defaultValue = null },
        ),
    ) { entrada ->
        val vm: LancarGastoViewModel = viewModel(factory = fabrica)
        // A nota do "Compartilhar" vai só para a entrada aberta para ela (uma vez).
        LaunchedEffect(entrada.id) { entrega.tomarPara(entrada.id)?.let(vm::receberNotaPronta) }
        LancarGastoView(vm = vm, aoVoltar = voltar)
    }
    composable(
        route = Rotas.LANCAR_EDITAR,
        arguments = listOf(
            navArgument(LancarGastoViewModel.ARG_CICLO_ID) { type = NavType.StringType },
            navArgument(LancarGastoViewModel.ARG_GASTO_ID) { type = NavType.StringType },
        ),
    ) {
        val vm: LancarGastoViewModel = viewModel(factory = fabrica)
        LancarGastoView(vm = vm, aoVoltar = voltar)
    }
    composable(
        route = Rotas.FECHAR_VIAGEM,
        arguments = listOf(navArgument(FecharViagemViewModel.ARG_CICLO_ID) { type = NavType.StringType }),
    ) {
        val vm: FecharViagemViewModel = viewModel(factory = fabrica)
        LarguraDaTela { FecharViagemView(vm = vm, aoVoltar = voltar, irPara = irPara) }
    }
    composable(
        route = Rotas.IMPORTAR_FATURA,
        arguments = listOf(navArgument(ImportarFaturaViewModel.ARG_CICLO_ID) { type = NavType.StringType }),
    ) {
        val vm: ImportarFaturaViewModel = viewModel(factory = fabrica)
        ImportarFaturaView(vm = vm, aoFechar = voltar)
    }
    composable(Rotas.PERFIL) {
        val vm: PerfilViewModel = viewModel(factory = fabrica)
        PerfilView(vm = vm, aoVoltar = voltar, aoAbrirAtalho = { irPara(Rotas.COMO_USAR_ATALHO) })
    }
    // A ajuda do atalho "Registrar gasto" (fase 6b), aberta pelo Perfil.
    composable(Rotas.COMO_USAR_ATALHO) {
        ComoUsarAtalhoView(aoVoltar = voltar)
    }
    // "Comparar viagens" (fase 11b): empilhada sobre as abas, como `viagem/{cicloId}`.
    composable(Rotas.COMPARAR_VIAGENS) {
        val vm: ComparacaoViagensViewModel = viewModel(factory = fabrica)
        LarguraDaTela { CompararViagensView(vm = vm, aoVoltar = voltar) }
    }
    // Viagem compartilhada: o código do convite só vive no ViewModel destas telas.
    composable(
        route = Rotas.CONVIDAR,
        arguments = listOf(navArgument(ConvidarViewModel.ARG_CICLO_ID) { type = NavType.StringType }),
    ) {
        val vm: ConvidarViewModel = viewModel(factory = fabrica)
        LarguraDaTela { ConvidarView(vm = vm, aoVoltar = voltar) }
    }
    composable(Rotas.ENTRAR_COM_CODIGO) {
        val vm: EntrarComCodigoViewModel = viewModel(factory = fabrica)
        LarguraDaTela {
            EntrarComCodigoView(
                vm = vm,
                aoVoltar = voltar,
                // Entrou: a viagem abre no lugar desta tela (voltar leva a Viagens).
                aoEntrar = { id ->
                    navAbas.navigate("viagem/$id") {
                        popUpTo(Rotas.ENTRAR_COM_CODIGO) { inclusive = true }
                    }
                },
            )
        }
    }
}

// region Nota recebida pelo "Compartilhar" (docs/comprovante-android.md, "Receber pelo Compartilhar")

/** Os textos das regras 6 e 7 do plano, literais. */
internal object TextosNotaRecebida {
    const val SEM_CONTA = "Entre na sua conta e compartilhe o comprovante de novo."
    const val SEM_VIAGEM = "Crie uma viagem para lançar este comprovante."
    const val DESCARTAR = "Descartar o que você estava preenchendo e lançar o comprovante recebido?"
}

/**
 * Leva a nota do "Compartilhar" do [AbasApp] para o `LancarGastoViewModel` da
 * entrada `lancar/{cicloId}` aberta para ela. Fica só na memória (nunca no
 * `SavedStateHandle`) e só a entrada certa a recebe, uma vez.
 */
internal class EntregaDaNota {
    private var entradaId: String? = null
    private var arquivo: NotaFiscal.Arquivo? = null

    fun preparar(entradaId: String, arquivo: NotaFiscal.Arquivo) {
        this.entradaId = entradaId
        this.arquivo = arquivo
    }

    fun tomarPara(entradaId: String): NotaFiscal.Arquivo? {
        if (this.entradaId != entradaId) return null
        val entregue = arquivo
        this.entradaId = null
        arquivo = null
        return entregue
    }

    override fun toString(): String = "EntregaDaNota(***)"
}

/** A nota esperando a resposta de "Descartar o que você estava preenchendo…" (só memória). */
private class NotaParaLancar(val cicloId: UUID, val arquivo: NotaFiscal.Arquivo) {
    override fun toString(): String = "NotaParaLancar(***)"
}

/**
 * A nota pode sair da `NotaRecebida` agora: o app está na frente (`RESUMED`) e
 * destrancado. O bloqueio tranca no `onStart` do processo — antes do
 * `RESUMED` —, então a nota que chega com o app trancado espera o desbloqueio
 * sem ser tomada (regra 5).
 */
@Composable
private fun podeReceberNota(): Boolean {
    val trancado = LocalBloqueado.current
    val ciclo by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    return !trancado && ciclo.isAtLeast(Lifecycle.State.RESUMED)
}

/**
 * A viagem do botão "+" do Início: a mesma que o Início mostra
 * (`observarViagemDoInicio`), e só quando ela está em andamento hoje — nas
 * futuras e nas encerradas o Início não oferece "Lançar".
 */
internal suspend fun viagemDoBotaoMais(repositorio: Repositorio, hoje: LocalDate): UUID? {
    val viagem = repositorio.observarViagemDoInicio(flowOf(hoje)).first() ?: return null
    return viagem.id.takeIf { ResumoViagem(viagem, hoje).estado is EstadoViagem.Durante }
}

internal sealed interface BuscaDaNota {
    data class Achou(val cicloId: UUID?) : BuscaDaNota
    data object FalhouLeitura : BuscaDaNota
}

internal suspend fun viagemParaANota(repositorio: Repositorio, hoje: LocalDate, fuso: ZoneId): BuscaDaNota =
    try {
        BuscaDaNota.Achou(
            repositorio.destinoNoDia(hoje, fuso)?.viagem?.id
                ?: viagemDoBotaoMais(repositorio, hoje),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        BuscaDaNota.FalhouLeitura
    }

/** Sem ninguém logado (regra 6): a nota sai sem ser guardada e o "Entrar" avisa. */
@Composable
private fun NotaRecebidaSemConta(nota: NotaRecebida) {
    val pode = podeReceberNota()
    val chegadas by nota.chegadas.collectAsState()
    var avisar by remember { mutableStateOf(false) }
    LaunchedEffect(chegadas, pode) {
        if (pode && nota.tomar() != null) avisar = true
    }
    if (avisar) AvisoDaNotaRecebida(TextosNotaRecebida.SEM_CONTA) { avisar = false }
}

/**
 * Logado (regras 4 a 8): toma a nota só com o app destrancado e na frente e
 * decide pelo `destinoDaNota` — "Confirmar gasto" da viagem do "+", aviso de
 * viagem que falta ou a pergunta de descarte com um formulário aberto.
 */
@Composable
private fun ReceberNotaNasAbas(
    container: ContainerDoApp,
    repositorio: Repositorio,
    navAbas: NavHostController,
    entrega: EntregaDaNota,
) {
    val nota = container.notaRecebida
    val pode = podeReceberNota()
    val chegadas by nota.chegadas.collectAsState()
    var pergunta by remember { mutableStateOf<NotaParaLancar?>(null) }
    var semViagem by remember { mutableStateOf(false) }
    var erroLeitura by remember { mutableStateOf(false) }
    // O NavHost das abas é composto depois (dentro do Scaffold): antes da primeira tela, o
    // controlador ainda não tem o mapa e navegar derruba o app (app aberto pelo "Compartilhar").
    val navPronto = navAbas.currentBackStackEntryAsState().value != null

    LaunchedEffect(chegadas, pode, navPronto) {
        if (!pode || !navPronto || !nota.aguardando) return@LaunchedEffect
        // A viagem é procurada antes de tomar: se o efeito cair no meio (o app
        // trancou, foi para o fundo), a nota continua esperando.
        erroLeitura = false
        val hoje = container.relogio.hoje.value
        val viagem = when (val busca = viagemParaANota(repositorio, hoje, container.relogio.fusoAgora())) {
            BuscaDaNota.FalhouLeitura -> {
                erroLeitura = true
                return@LaunchedEffect
            }
            is BuscaDaNota.Achou -> busca.cicloId
        }
        // A consulta pode voltar em outra thread; o NavController só aceita a principal.
        withContext(Dispatchers.Main.immediate) {
            val formularioAberto = escondeAbas(navAbas.currentDestination?.route)
            val arquivo = nota.tomar() ?: return@withContext
            when (val destino = destinoDaNota(logado = true, viagemDoInicio = viagem, formularioAberto = formularioAberto)) {
                // Logado não cai aqui; se cair, a nota não fica guardada.
                DestinoDaNota.Entrar -> Unit
                DestinoDaNota.InicioSemViagem -> {
                    // O formulário aberto não é tocado: a nota não tem onde entrar.
                    if (!formularioAberto) irParaOInicio(navAbas)
                    semViagem = true
                }
                DestinoDaNota.PerguntarDescarte -> pergunta = viagem?.let { NotaParaLancar(it, arquivo) }
                is DestinoDaNota.Lancar ->
                    abrirLancarComNota(navAbas, entrega, destino.cicloId, arquivo, descartarAtual = false)
            }
        }
    }

    if (semViagem) AvisoDaNotaRecebida(TextosNotaRecebida.SEM_VIAGEM) { semViagem = false }
    if (erroLeitura) AvisoDaNotaRecebida(ERRO_LER_DADOS.mensagem) { erroLeitura = false }

    pergunta?.let { aguardando ->
        QuandoDestrancado {
            AlertDialog(
                // Fechar sem escolher é "Cancelar": o formulário fica e a nota sai (vale uma vez).
                onDismissRequest = { pergunta = null },
                text = { Text(TextosNotaRecebida.DESCARTAR) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pergunta = null
                            abrirLancarComNota(
                                navAbas, entrega, aguardando.cicloId, aguardando.arquivo,
                                descartarAtual = escondeAbas(navAbas.currentDestination?.route),
                            )
                        },
                    ) {
                        Text("Descartar", color = coresTema.estouro)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pergunta = null }) { Text("Cancelar") }
                },
            )
        }
    }
}

/** O aviso de uma linha das regras 6 (sem conta) e 6 (sem viagem), com "OK". */
@Composable
private fun AvisoDaNotaRecebida(texto: String, aoFechar: () -> Unit) {
    QuandoDestrancado {
        AlertDialog(
            onDismissRequest = aoFechar,
            text = { Text(texto) },
            confirmButton = {
                TextButton(onClick = aoFechar) { Text("OK", color = coresTema.marcaTexto) }
            },
        )
    }
}

/** A raiz da aba Início, como o toque na aba (guarda a pilha da aba que estava aberta). */
private fun irParaOInicio(navAbas: NavHostController) {
    if (navAbas.currentDestination?.parent?.route != Rotas.ABA_INICIO) {
        navAbas.navigate(Rotas.ABA_INICIO) {
            popUpTo(navAbas.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    navAbas.popBackStack(Rotas.INICIO, inclusive = false)
}

/**
 * Abre `lancar/{cicloId}` (o "Lançar sem foto" do "+": "Confirmar gasto" no
 * dia de hoje) na pilha da aba atual e deixa a nota para essa entrada. Com
 * [descartarAtual], o formulário aberto sai da pilha — e o ViewModel dele
 * junto, com o que estava digitado.
 */
private fun abrirLancarComNota(
    navAbas: NavHostController,
    entrega: EntregaDaNota,
    cicloId: UUID,
    arquivo: NotaFiscal.Arquivo,
    descartarAtual: Boolean,
) {
    val atual = navAbas.currentBackStackEntry
    navAbas.navigate("lancar/$cicloId") {
        if (descartarAtual && atual != null) popUpTo(atual.destination.id) { inclusive = true }
    }
    navAbas.currentBackStackEntry?.let { entrega.preparar(it.id, arquivo) }
}

// endregion

/** O conteúdo das telas empilhadas no tablet e com o celular deitado (`larguraLegivel`, §2.1). */
@Composable
private fun LarguraDaTela(conteudo: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(coresTema.fundo), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.larguraLegivel()) { conteudo() }
    }
}
