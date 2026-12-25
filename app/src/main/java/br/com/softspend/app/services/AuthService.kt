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
import java.io.File
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Espelho de `SoftexVamo/Services/AuthService.swift`. As regras são as da
// spec `docs/keychain-login.md` (§1.2 e §1.3) do repositório SoftSpend: na
// entrada o par de tokens grava ANTES de marcar a pessoa como autenticada —
// o cofre recusou, não entra (fail-closed), apaga o que gravou e revoga a
// sessão nova no servidor em segundo plano.

/**
 * O estado da sessão publicado para as telas: usuário atual, se está
 * autenticado, se há trabalho em voo, a mensagem de erro dos formulários de
 * entrada, o contador dessas postagens de erro (o TalkBack repete até a mesma
 * frase) e a marca de "e-mail já cadastrado" (o `409 email_in_use` do
 * cadastro — a tela mostra "Entrar com este e-mail").
 */
data class EstadoAutenticacao(
    val usuarioAtual: UserModel? = null,
    val autenticado: Boolean = false,
    val carregando: Boolean = false,
    val mensagemDeErro: String? = null,
    val tentativasComErro: Int = 0,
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
 * - [apagarDadosLocais]: a limpeza local da conta excluída — o ponto único
 *   [ApagarDadosLocais] (exigência das lojas: banco, arquivos, preferências e
 *   cofre). Lança quando alguma parte não saiu: a exclusão fica pendente.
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
    /** A cotação sugerida do gasto em outra moeda (`GET /cotacao/{moeda}`). Em
     *  produção é o mesmo `NetworkManager`; `null` nos testes. */
    val apiDeCotacao: br.com.softspend.app.network.CotacaoApi? = null,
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
    /**
     * Esvazia a nota recebida pelo "Compartilhar" (`NotaRecebida`, regra 8 do
     * plano): toda saída de sessão chama — ela é da conta que saiu e não pode
     * aparecer para a próxima.
     */
    private val esvaziarNotaRecebida: () -> Unit = {},
    /**
     * Cancela o alarme do lembrete de fim do dia e tira da bandeja só as
     * notificações dele (`LembreteFimDoDiaApp.sair`): toda saída de sessão chama.
     */
    private val cancelarLembrete: () -> Unit = {},
    /**
     * O aceite da leitura automática por IA (`Consentimento`): toda saída de
     * sessão zera — a resposta é da conta que saiu, não do aparelho.
     */
    private val consentimento: Consentimento = ConsentimentoEmMemoria(),
    /**
     * Apaga a "última cotação usada" de cada moeda (`GuardaDeCotacoes.apagarTudo`):
     * toda saída de sessão chama — ela é da conta que saiu, não do aparelho.
     */
    private val apagarCotacoes: () -> Unit = {},
    /**
     * O marcador "apagar dados de <userId> pendente" (docs/exclusao-de-conta.md):
     * gravado antes do `DELETE /auth/conta`, só sai quando a limpeza local
     * terminou sem falha. No aparelho é um arquivo em `noBackupFilesDir`
     * ([ExclusoesPendentesNoArquivo]); só os testes passam a versão em memória.
     */
    private val exclusoes: ExclusoesPendentes,
    /**
     * A limpeza retomada com OUTRA conta já logada no aparelho: só as partes
     * da conta excluída (`ApagarDadosLocais.apagar(somenteDaConta = true)`) —
     * as preferências e o cofre agora são da conta nova.
     */
    private val apagarDadosDaConta: suspend (String) -> Unit = {
        throw IllegalStateException("Limpeza só da conta não configurada.")
    },
    /** Relógio monotônico (nanossegundos), o mesmo do `NetworkManager`: compara
     *  o começo de uma renovação com o fim do último `DELETE /auth/conta`. */
    private val relogio: () -> Long = System::nanoTime,
    /**
     * A trava dos tokens do `NetworkManager` ([NetworkManager.comTravaDosTokens]):
     * a saída de sessão lê o refresh, descarta o pendente e apaga o cofre aqui
     * dentro, na mesma região exclusiva da conferência + gravação do par
     * renovado — um refresh em voo não grava o par novo depois do "Sair".
     */
    private val comTravaDosTokens: (() -> Unit) -> Unit = { bloco -> bloco() },
    /** Convite e participantes da viagem compartilhada. Em produção é o mesmo `NetworkManager`; `null` nos testes. */
    val apiDeViagemCompartilhada: br.com.softspend.app.network.ViagemCompartilhadaAPI? = null,
) {
    /** Uma limpeza de conta por vez, e nunca no meio da gravação de um login
     *  novo (a limpeza completa apaga o cofre e as preferências). */
    private val travaDaLimpeza = Mutex()

    /**
     * Protege o marcador contra a renovação ([renovacaoConfirmouConta]): o
     * "DELETE em andamento" e as gravações do marcador feitas pelo
     * [deleteAccount] acontecem dentro dela, então a renovação nunca tira um
     * marcador que acabou de ser gravado para um DELETE que ainda está fora.
     */
    private val travaDoMarcador = Any()

    /** Quantos `DELETE /auth/conta` estão fora agora (protegido por [travaDoMarcador]). */
    private var deletesEmAndamento = 0

    /** Quando ([relogio]) terminou o último `DELETE /auth/conta` deste processo
     *  (protegido por [travaDoMarcador]); `null` se nenhum saiu. */
    private var fimDoUltimoDelete: Long? = null

    private val _estado = MutableStateFlow(EstadoAutenticacao())
    val estado: StateFlow<EstadoAutenticacao> = _estado.asStateFlow()

    /** Atalhos com os nomes do iOS para quem só quer ler o estado. */
    val usuarioAtual: UserModel? get() = estado.value.usuarioAtual
    val autenticado: Boolean get() = estado.value.autenticado
    val carregando: Boolean get() = estado.value.carregando
    val mensagemDeErro: String? get() = estado.value.mensagemDeErro
    val tentativasComErro: Int get() = estado.value.tentativasComErro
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
            travaDaLimpeza.withLock { guardarUsuario(resposta, MENSAGEM_SE_NAO_GRAVAR_LOGIN) }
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
            travaDaLimpeza.withLock { guardarUsuario(resposta, MENSAGEM_SE_NAO_GRAVAR_CADASTRO) }
        } catch (e: CancellationException) {
            // Idem ao `login`: cancelamento não é erro de formulário.
            throw e
        } catch (erro: Throwable) {
            val jaCadastrado = (erro as? APIError)?.emailJaCadastrado == true
            // Só no formulário (a tela de cadastro mostra `mensagemDeErro`).
            definirErro(
                mensagem = if (jaCadastrado) MENSAGEM_EMAIL_JA_CADASTRADO else mensagemDeErroDeEntrada(erro),
                emailJaCadastrado = jaCadastrado,
            )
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
     *
     * Com exclusão de conta pendente, a saída dispara a limpeza (em segundo
     * plano, no [escopo]): é por aqui que chega o "a conta não existe mais"
     * quando a resposta do DELETE se perdeu — o pedido seguinte dá 401, o
     * refresh é recusado e o `NetworkManager` chama este logout.
     */
    fun logout(revogandoNoServidor: Boolean = true) {
        encerrarSessao(revogandoNoServidor)
        val haPendente = try {
            exclusoes.ler().isNotEmpty()
        } catch (erro: Exception) {
            true // a retomada tenta ler de novo e deixa o motivo no log
        }
        if (haPendente) escopo.launch { concluirExclusoesPendentes() }
    }

    /** A saída de sessão em si (o corpo do [logout]), sem retomar exclusões. */
    private fun encerrarSessao(revogandoNoServidor: Boolean) {
        // Uma região só com a gravação do par renovado: uma renovação que já
        // conferiu a sessão termina de gravar antes (e o refresh lido aqui é o
        // dela, o que vale revogar); uma que confere depois vê a sessão
        // encerrada, descarta o par e revoga o refresh dele.
        var refreshToken: String? = null
        comTravaDosTokens {
            refreshToken = lerRefreshTokenParaRevogar()
            descartarTokensEmMemoria()
            apagarTokensDoCofre()
        }
        usuario.apagar()
        // A nota compartilhada que ainda esperava era da sessão que terminou.
        runCatching { esvaziarNotaRecebida() }
        // O relatório baixado tem dado financeiro da conta que saiu (§7.4).
        runCatching { apagarRelatorios() }
        // Os avisos de diária têm valor de gasto: não ficam na bandeja de quem saiu.
        runCatching { cancelarNotificacoes() }
        // O alarme do lembrete era da conta que saiu (a próxima conta replaneja o dela).
        runCatching { cancelarLembrete() }
        // O bloqueio desliga junto (e a cortina abre para a tela de entrada).
        runCatching { desligarBloqueio() }
        // O aceite da leitura por IA era da conta que saiu: a próxima responde por si.
        runCatching { consentimento.zerar() }
        // A última cotação usada também era da conta que saiu: não pode aparecer para a próxima.
        runCatching { apagarCotacoes() }
        _estado.update { it.copy(usuarioAtual = null, autenticado = false) }
        // O resumo do widget sai depois de a sessão já estar sem usuário: um
        // resumo que o atualizador montou antes não é regravado por cima (ele
        // confere o usuário dentro da trava do arquivo). Sempre antes da revogação.
        try {
            apagarResumoDoWidget()
        } catch (erro: Exception) {
            registrar("Falha ao apagar o resumo do widget: ${erro::class.simpleName}")
        }

        val refreshParaRevogar = refreshToken
        if (revogandoNoServidor && refreshParaRevogar != null) {
            revogarSessaoNoServidor(refreshParaRevogar)
        }
    }

    /**
     * Exclui a conta (`deleteAccount` do iOS), pelo desenho de
     * docs/exclusao-de-conta.md:
     *
     * 1. grava "apagar dados de <userId> pendente" ANTES do
     *    `DELETE /auth/conta` — não gravou, o DELETE nem sai;
     * 2. o DELETE deu certo: marca a exclusão como confirmada, sai SEM
     *    revogar (a conta e os refresh tokens já saíram do backend) e apaga
     *    os dados locais pelo ponto único [ApagarDadosLocais]. A limpeza que
     *    falha deixa o marcador, e a próxima abertura (ou saída) retoma;
     * 3. o servidor recusou com resposta clara (4xx): nada foi apagado lá,
     *    o marcador sai e a sessão continua com a frase na tela;
     * 4. a resposta se perdeu (rede, timeout, 5xx do proxy): o marcador fica,
     *    não confirmado — se a conta saiu mesmo, o próximo pedido dá 401, o
     *    refresh é recusado e o [logout] desse caminho apaga tudo; se a conta
     *    continua existindo, o próximo refresh 2xx que começou depois do fim
     *    do DELETE tira o marcador ([renovacaoConfirmouConta]).
     */
    suspend fun deleteAccount() {
        _estado.update { it.copy(carregando = true) }
        limparErro()

        try {
            // O `user_data` é o fallback para quando o `usuarioAtual` ainda
            // não foi repovoado (o app acordado por uma ação externa).
            val userId = idDaContaLogada()
                ?: throw IllegalStateException("Sem conta para excluir.")
            synchronized(travaDoMarcador) {
                exclusoes.marcar(userId, confirmada = false)
                deletesEmAndamento++
            }

            var servidorApagou = false
            try {
                deletarContaNoServidor()
                servidorApagou = true
            } catch (erro: Throwable) {
                if (servidorRecusouAExclusao(erro)) {
                    try {
                        exclusoes.remover(userId)
                    } catch (e: Exception) {
                        registrar("Falha ao tirar o marcador da exclusão: ${e::class.simpleName}")
                    }
                }
                throw erro
            } finally {
                // Fim do DELETE: uma renovação só prova que a conta existe se
                // começou depois daqui. A confirmação vai na mesma trava — a
                // renovação nunca vê o "acabou" antes do "confirmado".
                synchronized(travaDoMarcador) {
                    deletesEmAndamento--
                    fimDoUltimoDelete = relogio()
                    if (servidorApagou) {
                        try {
                            exclusoes.marcar(userId, confirmada = true)
                        } catch (erro: Exception) {
                            // Fica o não confirmado: com a sessão encerrada logo
                            // abaixo, a limpeza roda do mesmo jeito.
                            registrar("Falha ao confirmar o marcador da exclusão: ${erro::class.simpleName}")
                        }
                    }
                }
            }

            // A sessão sai antes da limpeza: o sync e as telas param de
            // escrever dados desta conta enquanto ela é apagada.
            encerrarSessao(revogandoNoServidor = false)
            concluirExclusoesPendentes()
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

    /** A retomada da abertura do app (`SoftSpendApp`): roda no [escopo] do serviço. */
    fun retomarExclusoesPendentes(): Job = escopo.launch { concluirExclusoesPendentes() }

    /**
     * O `aoRenovar` do `NetworkManager`: um `/auth/refresh` da sessão logada
     * respondeu 2xx — a conta existe no servidor. Se ela tem um marcador NÃO
     * confirmado (a resposta do DELETE se perdeu e o DELETE, na verdade, não
     * chegou), o marcador sai: sem isso, a próxima saída de sessão apagaria
     * tudo do aparelho, inclusive gastos ainda não enviados.
     *
     * Só vale se nenhum [deleteAccount] está em andamento e a renovação
     * começou ([iniciadoEm], do mesmo [relogio]) depois do fim do último
     * DELETE: uma renovação que cruzou com o DELETE pode ter sido atendida
     * antes de a conta sair. Marcador confirmado nunca sai por aqui.
     */
    fun renovacaoConfirmouConta(iniciadoEm: Long) {
        val userId = idDaContaLogada() ?: return
        synchronized(travaDoMarcador) {
            if (deletesEmAndamento > 0) return
            // Diferença, não `>`: é como se comparam leituras do `nanoTime`.
            val fim = fimDoUltimoDelete
            if (fim != null && iniciadoEm - fim <= 0) return
            try {
                val pendente = exclusoes.ler().firstOrNull { it.userId == userId } ?: return
                if (pendente.confirmada) return
                exclusoes.remover(userId)
                registrar("Renovação confirmou a conta: exclusão não confirmada cancelada")
            } catch (erro: Exception) {
                registrar("Falha ao tirar o marcador após a renovação: ${erro::class.simpleName}")
            }
        }
    }

    /**
     * Conclui as exclusões de conta pendentes ([ExclusoesPendentes]). Para
     * cada uma:
     *
     * - a conta ainda é a logada e a exclusão não foi confirmada: espera — a
     *   conta pode existir (o DELETE não chegou); se não existe, o próximo
     *   pedido derruba a sessão e a saída volta aqui; se existe, o próximo
     *   refresh 2xx tira o marcador ([renovacaoConfirmouConta]);
     * - a conta ainda é a logada e a exclusão foi confirmada (o processo
     *   morreu entre o DELETE e a saída): encerra a sessão e apaga tudo;
     * - ninguém logado: apaga tudo ([apagarDadosLocais]);
     * - outra conta logada: apaga só as partes da conta excluída
     *   ([apagarDadosDaConta]).
     *
     * O marcador só sai depois da limpeza terminar sem falha; a que falha fica
     * para a próxima abertura. Idempotente. Devolve `true` quando não sobrou
     * nenhuma pendência.
     */
    suspend fun concluirExclusoesPendentes(): Boolean = travaDaLimpeza.withLock {
        val pendentes = try {
            exclusoes.ler()
        } catch (erro: Exception) {
            registrar("Falha ao ler o marcador da exclusão: ${erro::class.simpleName}")
            return@withLock false
        }
        var tudoLimpo = true
        for (pendente in pendentes) {
            if (idDaContaLogada() == pendente.userId) {
                if (!pendente.confirmada) {
                    tudoLimpo = false
                    continue
                }
                encerrarSessao(revogandoNoServidor = false)
            }
            val outraContaLogada = idDaContaLogada() != null
            try {
                if (outraContaLogada) apagarDadosDaConta(pendente.userId) else apagarDadosLocais(pendente.userId)
                exclusoes.remover(pendente.userId)
            } catch (e: CancellationException) {
                throw e
            } catch (erro: Throwable) {
                registrar("Falha ao apagar dados locais da conta: ${erro::class.simpleName}")
                tudoLimpo = false
            }
        }
        tudoLimpo
    }

    /** A conta logada agora: o `usuarioAtual` ou, sem ele, o `user_data` salvo. */
    private fun idDaContaLogada(): String? =
        _estado.value.usuarioAtual?.id?.takeIf { it.isNotEmpty() }
            ?: usuario.ler()?.id?.takeIf { it.isNotEmpty() }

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

    private fun definirErro(mensagem: String?, emailJaCadastrado: Boolean? = null) {
        _estado.update {
            it.copy(
                mensagemDeErro = mensagem,
                // Erro novo mesmo com a mesma frase: a tela usa o contador para falar de novo.
                tentativasComErro = if (mensagem == null) it.tentativasComErro else it.tentativasComErro + 1,
                // Apagou o erro, apaga junto a marca de "já tem conta".
                emailJaCadastrado = if (mensagem == null) false else emailJaCadastrado ?: it.emailJaCadastrado,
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
            is UnknownHostException, is SocketException, is SocketTimeoutException, is SSLException -> SEM_CONEXAO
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
         * O servidor respondeu ao DELETE e disse que não apagou: um 4xx com
         * corpo (o 401 nunca chega aqui como `ServerError` — vira renovação).
         * Rede, timeout e 5xx (o proxy pode responder 502/504 com a cascata
         * ainda rodando lá dentro) ficam como "não se sabe".
         */
        fun servidorRecusouAExclusao(erro: Throwable): Boolean =
            erro is APIError.ServerError && erro.statusCode in 400..499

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
            esvaziarNotaRecebida: () -> Unit = {},
            cancelarLembrete: () -> Unit = {},
            apagarCotacoes: () -> Unit = {},
        ): AuthService {
            val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val cofre = CofreKeystore(contexto)
            val tokens = CofreDeTokensNoCofre(cofre)
            // Um relógio só para os dois: o começo da renovação e o fim do DELETE.
            val relogio: () -> Long = System::nanoTime
            lateinit var auth: AuthService
            val rede = NetworkManager(
                tokens = tokens,
                aoDeslogar = { escopo.launch { auth.logout(revogandoNoServidor = false) } },
                aoDeslogarPorLoginIlegivel = { escopo.launch { auth.logoutPorLoginIlegivel() } },
                // Na thread da renovação, na hora: a comparação com o fim do
                // DELETE usa o momento em que ela começou, não o de agora.
                aoRenovar = { iniciadoEm -> auth.renovacaoConfirmouConta(iniciadoEm) },
                relogio = relogio,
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
                // Banco, arquivos e preferências: fora da thread principal.
                apagarDadosLocais = { userId ->
                    withContext(Dispatchers.IO) {
                        ApagarDadosLocais.apagar(
                            userId, contexto, cofre,
                            avisadorDoWidget = avisadorDoWidget,
                            esvaziarNotaRecebida = esvaziarNotaRecebida,
                        ) {
                            BancoLocal.abertura(contexto)
                        }
                    }
                },
                apagarDadosDaConta = { userId ->
                    withContext(Dispatchers.IO) {
                        ApagarDadosLocais.apagar(
                            userId, contexto, cofre,
                            somenteDaConta = true,
                            esvaziarNotaRecebida = esvaziarNotaRecebida,
                        ) {
                            BancoLocal.abertura(contexto)
                        }
                    }
                },
                exclusoes = ExclusoesPendentesNoArquivo(
                    File(contexto.noBackupFilesDir, ExclusoesPendentesNoArquivo.NOME_ARQUIVO),
                ),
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
                apiDeCotacao = rede,
                cancelarNotificacoes = { NotificationManagerCompat.from(contexto).cancelAll() },
                apagarResumoDoWidget = {
                    // Um arquivo pequeno: apagar na hora, como o cofre e o usuário.
                    PainelHoje.apagar(PainelHoje.arquivo(contexto))
                    escopo.launch { runCatching { avisadorDoWidget.avisar() } }
                },
                desligarBloqueio = desligarBloqueio,
                esvaziarNotaRecebida = esvaziarNotaRecebida,
                cancelarLembrete = cancelarLembrete,
                consentimento = ConsentimentoSalvo(contexto),
                apagarCotacoes = apagarCotacoes,
                relogio = relogio,
                comTravaDosTokens = { bloco -> rede.comTravaDosTokens(bloco) },
                apiDeViagemCompartilhada = rede,
            )
            return auth
        }
    }
}
