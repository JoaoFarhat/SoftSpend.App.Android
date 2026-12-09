package br.com.softspend.app.services

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.LoginRequest
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.RegisterRequest
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.UserModel
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokens
import br.com.softspend.app.network.CofreDeTokensNoCofre
import br.com.softspend.app.network.CofreKeystore
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.network.ExtracaoAPI
import br.com.softspend.app.network.NetworkManager
import br.com.softspend.app.network.RedefinicaoSenhaAPI
import br.com.softspend.app.network.SyncApi
import br.com.softspend.app.network.ListasAPI
import br.com.softspend.app.network.ResultadoGravacaoToken
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Espelho de `SoftexVamo/Services/AuthService.swift`. As regras são as da
// spec `docs/keychain-login.md` (§1.2 e §1.3) do repositório SoftSpend: na
// entrada o par de tokens grava ANTES de marcar a pessoa como autenticada —
// o cofre recusou, não entra (fail-closed), apaga o que gravou e revoga a
// sessão nova no servidor em segundo plano.

/**
 * O estado da sessão publicado para as telas: usuário atual, se está
 * autenticado, se há trabalho em voo, a mensagem de erro dos formulários de
 * entrada e a marca de "e-mail já cadastrado" (o `409 email_in_use` do
 * cadastro — a tela mostra "Entrar com este e-mail").
 */
data class EstadoAutenticacao(
    val usuarioAtual: UserModel? = null,
    val autenticado: Boolean = false,
    val carregando: Boolean = false,
    val mensagemDeErro: String? = null,
    val emailJaCadastrado: Boolean = false,
)

/**
 * Serviço de sessão. Em produção nasce por [doAparelho]; nos testes, com
 * servidor e cofre falsos pelas costuras do construtor (as `var` de teste do
 * iOS viraram parâmetros).
 *
 * - [usuario]: onde mora o `user_data` (id, nome, username, e-mail — sem tokens).
 * - [tokens]: o cofre dos tokens (leitura para a abertura direta e para a
 *   revogação do logout).
 * - [entrarNoServidor]/[registrarNoServidor]: `POST /auth/login` e
 *   `POST /auth/register`.
 * - [deletarContaNoServidor]: o `DELETE /auth/conta` (pelo cliente de upload,
 *   porque a cascata do servidor demora).
 * - [apagarDadosLocais]: a limpeza local depois do DELETE dar certo — o ponto
 *   único [ApagarDadosLocais] (exigência das lojas: banco, preferências e
 *   cofre).
 * - [gravarParDeTokens]: a gravação do par na entrada (§1.2): refresh primeiro,
 *   access depois — recusou o refresh, o access nem tenta.
 * - [apagarTokensDoCofre]: `deleteAllTokens` — fail-closed da §1.2 e logout.
 * - [descartarTokensEmMemoria]: o par pendente do `NetworkManager` (§1.1,
 *   regra 5): toda saída de sessão descarta.
 * - [revogarSessaoNoServidor]: `POST /auth/logout` em segundo plano, sem
 *   esperar resposta (§1.2 e §1.3).
 * - [lerRefreshTokenParaRevogar]: lê o refresh para a revogação do logout —
 *   olha o par pendente antes do cofre, porque o do cofre já foi trocado no
 *   servidor e revogá-lo contaria como reuso.
 */
class AuthService(
    private val usuario: GuardaUsuarioSalvo,
    private val tokens: CofreDeTokens,
    /** Rotas `/auth/senha/…` da sessão (a redefinição de senha usa). Em
     *  produção é o mesmo `NetworkManager`; nos testes, uma API falsa. */
    val apiDeSessao: RedefinicaoSenhaAPI,
    /** As rotas `/ciclos`, `/dias` e `/gastos` do sync (o `SyncManager` da
     *  fase 3c as usa). Em produção é o mesmo `NetworkManager`; `null` nos
     *  testes que não chegam até o sync. */
    val apiDeSync: SyncApi? = null,
    /** Rotas de leitura das listas (o `RepositorioViagens` das fases 4a/4b).
     *  Em produção é o mesmo `NetworkManager`; `null` nos testes. */
    val apiDeListas: ListasAPI? = null,
    private val entrarNoServidor: suspend (LoginRequest) -> AuthResponse,
    private val registrarNoServidor: suspend (RegisterRequest) -> AuthResponse,
    private val deletarContaNoServidor: suspend () -> Unit,
    private val apagarDadosLocais: suspend (String) -> Unit,
    private val lerRefreshTokenParaRevogar: () -> String?,
    private val descartarTokensEmMemoria: () -> Unit,
    private val revogarSessaoNoServidor: (String) -> Unit,
    private val gravarParDeTokens: (String, String) -> ResultadoGravacaoToken = { refreshToken, accessToken ->
        val refresh = tokens.gravarRefreshToken(refreshToken)
        if (refresh != ResultadoGravacaoToken.Gravou) refresh else tokens.gravarAccessToken(accessToken)
    },
    private val apagarTokensDoCofre: () -> Unit = tokens::apagarTokens,
    private val registrar: (String) -> Unit = { Log.i(TAG, it) },
    /** A rota do relatório do Fechar viagem (fase 4e). Em produção é o
     *  mesmo `NetworkManager`; `null` nos testes que não exportam. */
    val apiDeExportacao: ExportarAPI? = null,
    /**
     * Escopo do serviço, que vive o app inteiro: o [excluirConta] roda aqui,
     * e não no escopo da tela — girar a tela ou voltar durante o
     * `DELETE /auth/conta` não cancela a chamada (correção da revisão da 2c).
     */
    private val escopo: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Apaga os relatórios exportados (`cacheDir/relatorios/`) — toda saída de sessão chama. */
    private val apagarRelatorios: () -> Unit = {},
    /** A leitura por IA do comprovante (`POST /gastos/extrair`, fase 5). Em
     *  produção é o mesmo `NetworkManager`; `null` nos testes. */
    val apiDeExtracao: ExtracaoAPI? = null,
    /** A importação de fatura por arquivo (`/api/faturas`, fase 5d). Em
     *  produção é o mesmo `NetworkManager`; `null` nos testes. */
    val apiDeFatura: br.com.softspend.app.network.FaturaApi? = null,
    /** Tira da bandeja os avisos de diária (fase 6a) — toda saída de sessão chama. */
    private val cancelarNotificacoes: () -> Unit = {},
    /**
     * Apaga o resumo do widget (`painel-hoje.json`) e avisa o widget (D5 de
     * docs/paridade-android.md): sair não pode deixar o valor das viagens na
     * tela inicial. Lança quando o arquivo não sai.
     */
    private val apagarResumoDoWidget: () -> Unit = {},
    /**
     * Desliga o "Bloquear o app" (`BloqueioDoApp.desligar`): toda saída de
     * sessão chama — a escolha é de quem saiu, não da próxima conta.
     */
    private val desligarBloqueio: () -> Unit = {},
) {
    private val _estado = MutableStateFlow(EstadoAutenticacao())
    val estado: StateFlow<EstadoAutenticacao> = _estado.asStateFlow()

    /** Atalhos com os nomes do iOS para quem só quer ler o estado. */
    val usuarioAtual: UserModel? get() = estado.value.usuarioAtual
    val autenticado: Boolean get() = estado.value.autenticado
    val carregando: Boolean get() = estado.value.carregando
    val mensagemDeErro: String? get() = estado.value.mensagemDeErro
    val emailJaCadastrado: Boolean get() = estado.value.emailJaCadastrado

    init {
        verificarAutenticacao()
    }

    /// Só lê, nunca apaga: seguro repetir quando a cena volta a ativa — antes
    /// o app podia ter acordado num momento em que o cofre não respondeu.
    /// (`checkAuthentication` do iOS.)
    fun verificarAutenticacao() {
        if (tokens.buscarAccessToken().token != null) {
            usuario.ler()?.let { dto ->
                _estado.update { it.copy(usuarioAtual = UserModel(dto), autenticado = true) }
            }
        }
    }

    suspend fun login(email: String, senha: String) {
        _estado.update { it.copy(carregando = true) }
        limparErro()

        try {
            val dados = LoginRequest.de(email, senha)
            val resposta = entrarNoServidor(dados)
            guardarUsuario(resposta, MENSAGEM_SE_NAO_GRAVAR_LOGIN)
        } catch (e: CancellationException) {
            // O escopo da tela morreu (girou o aparelho, por exemplo): não é
            // erro de formulário — repassa para a corrotina morrer direito.
            throw e
        } catch (erro: Throwable) {
            // Só no formulário (a tela de login mostra `mensagemDeErro`): sem alerta em dobro.
            definirErro(mensagemDeErroDeEntrada(erro))
        } finally {
            _estado.update { it.copy(carregando = false) }
        }
    }

    suspend fun register(nome: String, username: String, email: String, senha: String) {
        _estado.update { it.copy(carregando = true) }
        limparErro()

        try {
            val dados = RegisterRequest.de(nome, username, email, senha)
            val resposta = registrarNoServidor(dados)
            guardarUsuario(resposta, MENSAGEM_SE_NAO_GRAVAR_CADASTRO)
        } catch (e: CancellationException) {
            // Idem ao `login`: cancelamento não é erro de formulário.
            throw e
        } catch (erro: Throwable) {
            val jaCadastrado = (erro as? APIError)?.emailJaCadastrado == true
            _estado.update {
                it.copy(
                    // Só no formulário (a tela de cadastro mostra `mensagemDeErro`).
                    mensagemDeErro = if (jaCadastrado) MENSAGEM_EMAIL_JA_CADASTRADO else mensagemDeErroDeEntrada(erro),
                    emailJaCadastrado = jaCadastrado,
                )
            }
        } finally {
            _estado.update { it.copy(carregando = false) }
        }
    }

    /**
     * Encerra a sessão local imediatamente e, opcionalmente, revoga o refresh
     * token no backend em segundo plano (`logout(revogandoNoServidor:)` do
     * iOS). A limpeza local é síncrona de propósito: se dependesse da rede, o
     * usuário continuaria "logado" na UI por até 8 s (ou para sempre offline).
     *
     * Toda saída de sessão descarta o par pendente em memória antes de apagar
     * o cofre (§1.1, regra 5), e a revogação só sai quando o refresh token
     * pôde ser lido — a leitura vem ANTES do descarte porque o pendente vale
     * como o cofre e guarda o refresh atual.
     */
    fun logout(revogandoNoServidor: Boolean = true) {
        val refreshToken = lerRefreshTokenParaRevogar()
        descartarTokensEmMemoria()

        apagarTokensDoCofre()
        usuario.apagar()
        // O relatório baixado tem dado financeiro da conta que saiu (§7.4).
        runCatching { apagarRelatorios() }
        // Os avisos de diária têm valor de gasto: não ficam na bandeja de quem saiu.
        runCatching { cancelarNotificacoes() }
        // O bloqueio desliga junto (e a cortina abre para a tela de entrada).
        runCatching { desligarBloqueio() }
        _estado.update { it.copy(usuarioAtual = null, autenticado = false) }
        // O resumo do widget sai depois de a sessão já estar sem usuário: um
        // resumo que o atualizador montou antes não é regravado por cima (ele
        // confere o usuário dentro da trava do arquivo). Sempre antes da revogação.
        try {
            apagarResumoDoWidget()
        } catch (erro: Exception) {
            registrar("Falha ao apagar o resumo do widget: ${erro::class.simpleName}")
        }

        if (revogandoNoServidor && refreshToken != null) {
            revogarSessaoNoServidor(refreshToken)
        }
    }

    /**
     * Exclui a conta (`deleteAccount` do iOS): `DELETE /auth/conta` e, só
     * depois de dar certo, apaga os dados locais pelo ponto único
     * [ApagarDadosLocais] e sai SEM revogar — a conta (e os refresh tokens,
     * via cascade) já saiu do backend. Falhou: a frase fica no
     * `mensagemDeErro` para a tela mostrar e a sessão continua.
     */
    suspend fun deleteAccount() {
        _estado.update { it.copy(carregando = true) }
        limparErro()

        try {
            deletarContaNoServidor()

            // Só depois do DELETE dar certo: apaga os dados locais da conta —
            // exigência das lojas (a §2 de docs/publicacao.md do iOS). Falha
            // na limpeza só sai no log: a conta já não existe no servidor,
            // não há o que desfazer, e a saída acontece do mesmo jeito. O
            // `user_data` é o fallback para quando o `usuarioAtual` ainda não
            // foi repovoado (o app acordado por uma ação externa).
            val userId = _estado.value.usuarioAtual?.id
                ?: usuario.ler()?.id?.takeIf { it.isNotEmpty() }
            if (userId != null) {
                try {
                    apagarDadosLocais(userId)
                } catch (erro: Throwable) {
                    registrar("Falha ao apagar dados locais da conta: ${erro::class.simpleName}")
                }
            }

            logout(revogandoNoServidor = false)
        } catch (e: CancellationException) {
            // Idem ao `login`: cancelamento não é erro de formulário.
            throw e
        } catch (erro: Throwable) {
            // O `errorManager?.show` do iOS: a tela lê o `mensagemDeErro` e
            // mostra o alerta "Erro ao excluir conta". Sem rede ou outra
            // falha fora da API, a frase genérica.
            definirErro(mensagemDeErroDeExclusao(erro))
        } finally {
            _estado.update { it.copy(carregando = false) }
        }
    }

    /**
     * "Excluir minha conta" do Perfil: o [deleteAccount] no [escopo] do
     * serviço, que sobrevive à tela (a tela pode girar, voltar ou morrer no
     * meio do `DELETE` sem cancelar a exclusão). Com uma exclusão (ou outra
     * operação de conta) em andamento, não começa outra.
     */
    fun excluirConta(): Job? {
        if (_estado.value.carregando) return null
        // Marca já aqui, antes da corrotina começar: o segundo toque não passa.
        _estado.update { it.copy(carregando = true) }
        return escopo.launch { deleteAccount() }
    }

    /// Logout local por login ilegível (§2.2 de docs/keychain-login.md): a
    /// mesma limpeza do `logout(revogandoNoServidor = false)` — quem falhou
    /// foi a leitura local, não o servidor — mais a mensagem que a tela de
    /// entrada mostra para explicar a saída.
    fun logoutPorLoginIlegivel() {
        logout(revogandoNoServidor = false)
        definirErro(APIError.LoginIlegivel().message)
    }

    /// O `errorMessage = nil` do iOS: limpar o erro também desliga a marca de
    /// e-mail já cadastrado (`didSet` de lá). As telas chamam ao trocar de
    /// formulário para o erro de uma não vazar na outra.
    fun limparErro() = definirErro(null)

    /**
     * Grava o par de tokens ANTES de marcar a pessoa como autenticada (§1.2):
     * ela acabou de digitar a senha — uma recusa do cofre aqui é anormal e
     * fecha o acesso (fail-closed). Recusou: apaga o que gravou, revoga a
     * sessão nova no servidor em segundo plano e mostra
     * [mensagemSeNaoGravar] — a tela de entrada continua, sem `autenticado`.
     */
    private fun guardarUsuario(resposta: AuthResponse, mensagemSeNaoGravar: String) {
        val gravacao = gravarParDeTokens(resposta.refreshToken, resposta.accessToken)
        if (gravacao != ResultadoGravacaoToken.Gravou) {
            (gravacao as? ResultadoGravacaoToken.Recusou)?.let {
                registrar("Cofre recusou gravar o login: ${it.motivo}")
            }
            apagarTokensDoCofre()
            revogarSessaoNoServidor(resposta.refreshToken)
            definirErro(mensagemSeNaoGravar)
            return
        }

        val novoUsuario = UserModel(
            id = resposta.id,
            nome = resposta.nome,
            username = resposta.username,
            email = resposta.email,
        )
        _estado.update { it.copy(usuarioAtual = novoUsuario, autenticado = true) }
        usuario.gravar(UserDTO(resposta.id, resposta.nome, resposta.username, resposta.email))
    }

    private fun definirErro(mensagem: String?) {
        _estado.update {
            it.copy(
                mensagemDeErro = mensagem,
                // Apagou o erro, apaga junto a marca de "já tem conta".
                emailJaCadastrado = if (mensagem == null) false else it.emailJaCadastrado,
            )
        }
    }

    companion object {
        private const val TAG = "AuthService"

        const val MENSAGEM_EMAIL_JA_CADASTRADO = "Já existe uma conta com este e-mail."
        const val SEM_CONEXAO = "Sem conexão com o servidor. Confira a internet e tente de novo."
        const val ERRO_INESPERADO = "Não foi possível entrar agora. Tente de novo."

        /// Frases da §1.2 com "celular" no lugar de "iPhone" (regra do Android).
        const val MENSAGEM_SE_NAO_GRAVAR_LOGIN =
            "Não foi possível guardar seu login neste celular. Reinicie o celular e tente de novo."
        const val MENSAGEM_SE_NAO_GRAVAR_CADASTRO =
            "Sua conta foi criada, mas não foi possível guardar o login neste celular. " +
                "Reinicie o celular e entre com seu e-mail e senha."

        /// A frase genérica da exclusão (a do `catch` do `deleteAccount` do iOS).
        const val MENSAGEM_SE_NAO_APAGAR_CONTA = "Não foi possível excluir a conta. Tente novamente."

        /**
         * Mensagem de erro dos formulários de entrada (login e cadastro):
         * `APIError` devolve a frase que o servidor mandou; falta de rede
         * (`IOException` de conexão, timeout ou host) vira "sem conexão";
         * qualquer outro erro recebe a frase genérica. Como no iOS, o login
         * não diz "e-mail ou senha" quando o aparelho está sem internet.
         */
        fun mensagemDeErroDeEntrada(erro: Throwable): String = when (erro) {
            is APIError -> erro.message
            is UnknownHostException, is SocketException, is SocketTimeoutException -> SEM_CONEXAO
            else -> ERRO_INESPERADO
        }

        /**
         * Erro da exclusão de conta (o `catch` do `deleteAccount` do iOS):
         * `APIError` devolve a frase do servidor; qualquer outro erro —
         * inclusive sem rede — recebe a frase genérica.
         */
        fun mensagemDeErroDeExclusao(erro: Throwable): String =
            (erro as? APIError)?.message ?: MENSAGEM_SE_NAO_APAGAR_CONTA

        /**
         * O serviço do app: `NetworkManager` sobre o cofre do aparelho
         * (`CofreDeTokensNoCofre` + `CofreKeystore`), com os deslogares
         * apontando para cá — como manda `docs/rede-e-sessao.md`. Os
         * callbacks chegam da thread de rede: vão para a fila principal.
         * [avisadorDoWidget] redesenha o widget "hoje" ao sair e ao apagar a
         * conta (o app passa o do Glance).
         */
        fun doAparelho(
            contexto: Context,
            avisadorDoWidget: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
            desligarBloqueio: () -> Unit = {},
        ): AuthService {
            val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val cofre = CofreKeystore(contexto)
            val tokens = CofreDeTokensNoCofre(cofre)
            lateinit var auth: AuthService
            val rede = NetworkManager(
                tokens = tokens,
                aoDeslogar = { escopo.launch { auth.logout(revogandoNoServidor = false) } },
                aoDeslogarPorLoginIlegivel = { escopo.launch { auth.logoutPorLoginIlegivel() } },
            )
            auth = AuthService(
                usuario = UsuarioSalvo(contexto),
                tokens = tokens,
                apiDeSessao = rede,
                apiDeSync = rede,
                apiDeListas = rede,
                entrarNoServidor = { dados -> rede.login(dados) },
                registrarNoServidor = { dados -> rede.register(dados) },
                deletarContaNoServidor = { rede.deleteAccount() },
                apagarDadosLocais = { userId ->
                    ApagarDadosLocais.apagar(userId, contexto, cofre, avisadorDoWidget = avisadorDoWidget) {
                        // Abrir o banco lê e grava disco: fora da thread principal.
                        withContext(Dispatchers.IO) { BancoLocal.abertura(contexto) }
                    }
                },
                lerRefreshTokenParaRevogar = { rede.buscarRefreshToken().token },
                descartarTokensEmMemoria = { rede.descartarParDeTokensPendente() },
                revogarSessaoNoServidor = { refreshToken ->
                    escopo.launch(Dispatchers.IO) { runCatching { rede.logout(refreshToken) } }
                },
                apiDeExportacao = rede,
                escopo = escopo,
                apagarRelatorios = { PastaDeRelatorios.apagarTodos(contexto.cacheDir) },
                apiDeExtracao = rede,
                apiDeFatura = rede,
                cancelarNotificacoes = { NotificationManagerCompat.from(contexto).cancelAll() },
                apagarResumoDoWidget = {
                    // Um arquivo pequeno: apagar na hora, como o cofre e o usuário.
                    PainelHoje.apagar(PainelHoje.arquivo(contexto))
                    escopo.launch { runCatching { avisadorDoWidget.avisar() } }
                },
                desligarBloqueio = desligarBloqueio,
            )
            return auth
        }
    }
}
