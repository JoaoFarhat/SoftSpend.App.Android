package br.com.softspend.app.network

import android.util.Log
import br.com.softspend.app.models.APIErrorResponse
import br.com.softspend.app.models.AceitarConviteRequest
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.ConviteResponse
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.MembrosDaAPI
import br.com.softspend.app.models.CampoRecusado
import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.ExpenseTransactionMatchResponse
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.EsqueciSenhaRequest
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoExtraidoResponse
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.EsqueciSenhaResponse
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.LoginRequest
import br.com.softspend.app.models.LogoutRequest
import br.com.softspend.app.models.RedefinirSenhaRequest
import br.com.softspend.app.models.RefreshTokenRequest
import br.com.softspend.app.models.RegisterRequest
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody

// Espelho de `SoftexVamo/Network/NetworkManager.swift`. As regras da sessão
// são as do iOS: `docs/refresh-token-janela-tolerancia.md` e
// `docs/keychain-login.md` §1 e §2 do repositório SoftSpend.

/**
 * Esperas entre as tentativas de `/auth/refresh` quando a falha é transitória:
 * 1 s antes da 2ª tentativa e 3 s antes da 3ª (3 tentativas no total). Cabe
 * com folga na janela de 60 s em que o servidor aceita a réplica do mesmo
 * refresh token.
 */
val esperasRefreshTransitorio: List<Duration> = listOf(1.seconds, 3.seconds)

/**
 * Falha que vale repetir o refresh: rede (timeout, sem conexão) ou 5xx.
 * 401/403 e qualquer outro erro significam que o token não vale mais.
 * Cancelamento não repete: quem cancelou não quer nova tentativa.
 */
fun ehFalhaTransitoriaDeRefresh(erro: Throwable): Boolean = when (erro) {
    is CancellationException -> false
    is IOException -> true
    is APIError.ServerError -> erro.statusCode >= 500
    else -> false
}

/**
 * Falha do refresh que derruba a sessão. Não desloga: o `429` (o limitador
 * recusa antes de a rota trocar o token, então o mesmo refresh continua
 * valendo), o cancelamento, a conta trocada no meio e o login ilegível (esse
 * desloga num ponto só, uma vez). Qualquer outro erro desloga.
 */
fun deveDeslogarAposFalhaDeRefresh(erro: Throwable): Boolean = when (erro) {
    is CancellationException -> false
    is APIError.SessaoTrocada -> false
    is APIError.LoginIlegivel -> false
    is APIError.ServerError -> erro.statusCode != 429
    else -> true
}

/**
 * Executa [operacao] e, se falhar de forma transitória, repete após cada
 * espera de [esperas]. Erro não transitório, ou o da última tentativa, sobe.
 *
 * A operação reenvia sempre o MESMO refresh token: guardá-lo para tentar mais
 * tarde não é seguro, porque depois de 60 s a réplica vira reuso e o servidor
 * derruba todas as sessões da pessoa.
 */
suspend fun <T> repetindoSeTransitorio(
    esperas: List<Duration>,
    ehTransitorio: (Throwable) -> Boolean = ::ehFalhaTransitoriaDeRefresh,
    dormir: suspend (Duration) -> Unit = { delay(it) },
    operacao: suspend () -> T,
): T {
    val restantes = ArrayDeque(esperas)
    while (true) {
        try {
            return operacao()
        } catch (erro: Throwable) {
            if (!ehTransitorio(erro) || restantes.isEmpty()) throw erro
            dormir(restantes.removeFirst())
        }
    }
}

/**
 * Renova o token e reenvia o pedido com o token novo. O reenvio fica FORA do
 * `catch` da renovação: falha dele sobe intacta sem deslogar, porque o login
 * renovado continua válido. Falha da renovação desloga (sem `/auth/logout`)
 * só quando [deveDeslogarAposFalhaDeRefresh] manda; senão o erro sobe intacto.
 */
suspend fun <T> renovandoEReenviando(
    renovar: suspend () -> String,
    reenviar: suspend (String) -> T,
    deslogar: () -> Unit,
): T {
    val token = try {
        renovar()
    } catch (erro: Throwable) {
        if (!deveDeslogarAposFalhaDeRefresh(erro)) throw erro
        deslogar()
        throw APIError.Authentication()
    }
    return reenviar(token)
}

/**
 * O `sub` (id do usuário) do payload de um JWT. Lê só o meio do token e **não
 * confere a assinatura**: serve apenas para saber se dois tokens são da mesma
 * conta, nunca para autorizar nada. Token ilegível ou sem `sub` devolve `null`.
 */
fun subDoJWT(token: String): String? {
    val partes = token.split(".")
    if (partes.size != 3) return null
    var base64 = partes[1].replace('-', '+').replace('_', '/')
    val resto = base64.length % 4
    if (resto == 1) return null
    if (resto > 0) base64 += "=".repeat(4 - resto)
    return try {
        val payload = Base64.getDecoder().decode(base64).decodeToString()
        val sub = jsonDaAPI.parseToJsonElement(payload).jsonObject["sub"] as? JsonPrimitive
        sub?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }
}

/** O que fazer com um `401` de um pedido que podia renovar o token. */
sealed class DecisaoApos401 {
    /** O cofre ainda tem o token enviado: renovar e reenviar. */
    data object Renovar : DecisaoApos401()

    /** Outra renovação da MESMA conta já trocou o token: reenviar uma vez com
     *  o token atual, sem renovar de novo. */
    class ReenviarCom(val token: String) : DecisaoApos401() {
        override fun equals(other: Any?) = other is ReenviarCom && other.token == token
        override fun hashCode() = token.hashCode()
        override fun toString() = "ReenviarCom(***)"
    }

    /** A conta mudou (outro `sub`, token ilegível ou ninguém logado): o pedido
     *  não sai de novo com o login de outra conta. */
    data object SessaoTrocada : DecisaoApos401()
}

/**
 * Compara o token que foi no pedido com o que está no cofre agora. Sem isso,
 * um pedido de A que volta 401 depois de A sair e B entrar renovaria o login
 * de B e seria reenviado com ele.
 */
fun decidirApos401(tokenEnviado: String?, tokenAtual: String?): DecisaoApos401 {
    if (tokenEnviado == tokenAtual) return DecisaoApos401.Renovar
    if (tokenEnviado == null || tokenAtual == null) return DecisaoApos401.SessaoTrocada
    val subEnviado = subDoJWT(tokenEnviado) ?: return DecisaoApos401.SessaoTrocada
    val subAtual = subDoJWT(tokenAtual) ?: return DecisaoApos401.SessaoTrocada
    return if (subEnviado == subAtual) DecisaoApos401.ReenviarCom(tokenAtual) else DecisaoApos401.SessaoTrocada
}

/** O token de um cabeçalho `Authorization: Bearer <token>`. */
fun tokenDoCabecalho(valor: String?): String? =
    if (valor != null && valor.startsWith("Bearer ")) valor.removePrefix("Bearer ") else null

/** Só o `401` (sessão vencida) renova o token. Qualquer outro status,
 *  inclusive o `403 subscription_required`, volta como erro sem mexer na sessão. */
fun deveRenovarToken(statusCode: Int, logout401: Boolean): Boolean = statusCode == 401 && logout401

/**
 * Par renovado que o cofre recusou gravar. O servidor já trocou o refresh: se
 * o par novo se perder, a sessão acaba junto. Enquanto está pendente ele é "o
 * cofre" para leitura e para a comparação de sessão. Só memória: nunca vai
 * para disco ou log (o `toString` não mostra os tokens).
 */
class ParDeTokensPendente(val refreshToken: String, val accessToken: String) {
    override fun equals(other: Any?) =
        other is ParDeTokensPendente && other.refreshToken == refreshToken && other.accessToken == accessToken

    override fun hashCode() = 31 * refreshToken.hashCode() + accessToken.hashCode()
    override fun toString() = "ParDeTokensPendente(***)"
}

/**
 * Cliente HTTP do app (OkHttp + kotlinx.serialization).
 *
 * - [cliente]: pedidos comuns, 8 s.
 * - [clienteUpload]: uploads e chamadas que demoram no servidor (como o
 *   `DELETE /auth/conta`): 90 s por leitura, 300 s no total.
 * - [tokens]: onde os tokens ficam (Keystore no app, memória nos testes).
 * - [aoDeslogar]: a sessão morreu (refresh recusado) — logout local, sem
 *   chamar o `/auth/logout`.
 * - [aoDeslogarPorLoginIlegivel]: o cofre não conseguiu ler o login — logout
 *   local com a frase de [APIError.LoginIlegivel], uma vez só.
 * - [registrar]: o log. Só método, caminho, status e tempo: token nunca.
 * - [aoRenovar]: um `/auth/refresh` respondeu 2xx e o par novo é da sessão
 *   que está no cofre — prova de que a conta existe (docs/exclusao-de-conta.md).
 *   Recebe o [relogio] de quando a renovação começou (antes da 1ª tentativa).
 * - [relogio]: relógio monotônico (nanossegundos), o mesmo do `AuthService`.
 */
class NetworkManager(
    private val tokens: CofreDeTokens,
    private val aoDeslogar: () -> Unit,
    private val aoDeslogarPorLoginIlegivel: () -> Unit,
    private val aoRenovar: (iniciadoEm: Long) -> Unit = {},
    private val relogio: () -> Long = System::nanoTime,
    baseUrl: String = APIConfig.baseUrl,
    internal val cliente: OkHttpClient = clientePadrao(leitura = 8.seconds, total = 8.seconds),
    internal val clienteUpload: OkHttpClient = clientePadrao(leitura = 90.seconds, total = 300.seconds),
    private val esperasRefresh: List<Duration> = esperasRefreshTransitorio,
    private val dormir: suspend (Duration) -> Unit = { delay(it) },
    private val registrar: (String) -> Unit = { Log.i(TAG, it) },
    private val despachante: CoroutineDispatcher = Dispatchers.IO,
    /** Revoga no servidor o refresh de um par renovado que foi descartado
     *  (a sessão acabou ou trocou durante a renovação). `null`: um
     *  `POST /auth/logout` em segundo plano, sem esperar resposta. */
    revogarParDescartado: ((String) -> Unit)? = null,
) : RedefinicaoSenhaAPI, SyncApi, ListasAPI, ExportarAPI, ExtracaoAPI, FaturaApi, CotacaoApi, ViagemCompartilhadaAPI {
    private val baseUrl = baseUrl.trimEnd('/')
    private val refresher = TokenRefresher()

    /** Par renovado que o cofre recusou gravar, esperando nova tentativa. */
    private val parPendente = AtomicReference<ParDeTokensPendente?>(null)

    /**
     * A trava dos tokens da sessão. Serializa:
     * - a conferência de sessão + gravação do par renovado (uma região só);
     * - a retentativa do par pendente (uma que leu o pendente velho não o
     *   grava depois do par novo);
     * - a saída de sessão ([comTravaDosTokens]: ler o refresh para revogar,
     *   descartar o pendente e apagar o cofre). Assim nenhum par renovado é
     *   gravado depois de a pessoa sair.
     */
    private val gravacaoDoPar = Any()

    /** Quantas saídas de sessão já descartaram os tokens (protegido por
     *  [gravacaoDoPar]): a renovação que viu o número mudar durante a própria
     *  região não grava. */
    private var saidasDeSessao = 0L

    private val revogarParDescartado: (String) -> Unit = revogarParDescartado ?: { refreshToken ->
        refresher.revogarEmSegundoPlano(refreshToken)
    }

    /** Logout por login ilegível já disparado: vários pedidos em voo não
     *  deslogam várias vezes. Zera numa leitura que acha o token. */
    private val jaDeslogouPorLoginIlegivel = AtomicBoolean(false)

    // region Par pendente e login ilegível

    /** Leitura do access token: com par pendente ele é o cofre (o cofre tem o
     *  refresh velho, já trocado no servidor, e nem é consultado). */
    fun buscarAccessToken(): ResultadoLeituraToken =
        parPendente.get()?.let { ResultadoLeituraToken.Achou(it.accessToken) } ?: tokens.buscarAccessToken()

    fun buscarRefreshToken(): ResultadoLeituraToken =
        parPendente.get()?.let { ResultadoLeituraToken.Achou(it.refreshToken) } ?: tokens.buscarRefreshToken()

    /** O par pendente, para os testes conferirem. */
    internal val parDeTokensPendente: ParDeTokensPendente? get() = parPendente.get()

    /**
     * Grava o par que a renovação acabou de receber. Refresh antes do access:
     * com o app fechado entre as duas gravações, o refresh antigo (já trocado
     * no servidor) ficaria no cofre e, passado 1 minuto, reenviá-lo seria
     * reuso. Recusou o refresh? O access nem tenta.
     *
     * - As duas gravaram: o pendente de antes é descartado (o refresh dele já
     *   foi trocado no servidor por este).
     * - Alguma recusou: o par novo fica em memória e a renovação dá certo do
     *   mesmo jeito, sem erro e sem logout. O log leva o motivo, nunca o token.
     */
    internal fun gravarParRenovado(par: ParDeTokensPendente): Unit = synchronized(gravacaoDoPar) {
        val gravacaoRefresh = tokens.gravarRefreshToken(par.refreshToken)
        val gravacaoAccess =
            if (gravacaoRefresh == ResultadoGravacaoToken.Gravou) tokens.gravarAccessToken(par.accessToken) else null
        if (gravacaoRefresh == ResultadoGravacaoToken.Gravou && gravacaoAccess == ResultadoGravacaoToken.Gravou) {
            parPendente.set(null)
            return
        }
        val motivo = (gravacaoRefresh as? ResultadoGravacaoToken.Recusou ?: gravacaoAccess as? ResultadoGravacaoToken.Recusou)
            ?.motivo
        parPendente.set(par)
        registrar("Par de tokens renovado ficou só em memória: $motivo")
    }

    /**
     * Tenta gravar o par pendente de novo, na ordem refresh → access. Chamado
     * no começo de cada pedido e antes de uma nova renovação. Recusou de
     * novo: segue em memória, sem erro e sem logout.
     */
    fun tentarGravarParPendente() {
        if (parPendente.get() == null) return
        synchronized(gravacaoDoPar) {
            val par = parPendente.get() ?: return
            if (tokens.gravarRefreshToken(par.refreshToken) != ResultadoGravacaoToken.Gravou) return
            if (tokens.gravarAccessToken(par.accessToken) != ResultadoGravacaoToken.Gravou) return
            parPendente.compareAndSet(par, null)
        }
    }

    /** Descarta o par pendente: logout, troca de conta e `deleteAccount`.
     *  Quem desloga chama junto com o [CofreDeTokens.apagarTokens], dentro de
     *  [comTravaDosTokens]. Conta como saída de sessão: uma renovação no meio
     *  da região de gravação não grava mais. */
    fun descartarParDeTokensPendente(): Unit = synchronized(gravacaoDoPar) {
        parPendente.set(null)
        saidasDeSessao++
    }

    /**
     * Roda [bloco] na trava da gravação do par. A saída de sessão do
     * `AuthService` lê o refresh para revogar, descarta o pendente e apaga o
     * cofre aqui dentro: uma renovação que já conferiu a sessão termina de
     * gravar antes (e a saída apaga e revoga o par novo), ou espera e, depois,
     * vê a sessão encerrada e descarta o par.
     */
    fun <T> comTravaDosTokens(bloco: () -> T): T = synchronized(gravacaoDoPar) { bloco() }

    /** O cofre não leu o login: logout local, sem revogar no servidor, uma
     *  vez só por sessão ilegível. */
    private fun deslogarPorLoginIlegivel() {
        if (jaDeslogouPorLoginIlegivel.compareAndSet(false, true)) aoDeslogarPorLoginIlegivel()
    }

    // endregion

    // region Pedido e execução

    /** Monta o pedido (`makeRequest` do iOS). Com [incluirToken], vai o
     *  access token do cofre; cofre ilegível: o pedido não sai. */
    internal fun montarPedido(
        caminho: String,
        metodo: String = "GET",
        corpo: String? = null,
        tipo: String = "application/json",
        incluirToken: Boolean = true,
        /** Corpo já montado (o multipart do comprovante); vale no lugar de [corpo]. */
        corpoPronto: RequestBody? = null,
    ): Request {
        // Par pendente aguardando gravação? O começo de cada pedido é uma das
        // horas de tentar de novo (custo zero sem pendente).
        tentarGravarParPendente()
        val corpoDoPedido = corpoPronto
            ?: corpo?.toRequestBody(tipo.toMediaType())
            // O OkHttp exige corpo em POST/PUT/PATCH: sem corpo, vai vazio.
            ?: if (metodo in METODOS_COM_CORPO) ByteArray(0).toRequestBody() else null
        val construtor = Request.Builder().url(baseUrl + caminho).method(metodo, corpoDoPedido)
        if (incluirToken) {
            when (val busca = buscarAccessToken()) {
                is ResultadoLeituraToken.Achou -> {
                    // Voltou a ler: um login ilegível no futuro precisa deslogar de novo.
                    jaDeslogouPorLoginIlegivel.set(false)
                    construtor.header("Authorization", "Bearer ${busca.valor}")
                }
                // Sem login: sai sem token; o 401 leva ao refresh e, sem refresh token, ao logout.
                ResultadoLeituraToken.NaoExiste -> Unit
                is ResultadoLeituraToken.Ilegivel -> {
                    registrar("montarPedido: login ilegível (${busca.motivo}), logout local")
                    deslogarPorLoginIlegivel()
                    throw APIError.LoginIlegivel()
                }
            }
        }
        return construtor.build()
    }

    /**
     * Envia o pedido (`execute` do iOS). Fora de 2xx lança
     * [APIError.ServerError] com o `error` e o `request_id` do corpo (`"-"`
     * quando o corpo não veio da API); no 422 com `campos`, a frase de
     * [mensagem422]. O 401 (com [logout401]) renova o token pelas regras do
     * iOS; [permitirRenovar] é falso no reenvio, que acontece uma vez só.
     *
     * O corpo 2xx é lido inteiro na memória; o export usa [executarComCorpo]
     * para descê-lo por streaming direto para o arquivo.
     */
    internal suspend fun executar(
        pedido: Request,
        cliente: OkHttpClient = this.cliente,
        logout401: Boolean = true,
        permitirRenovar: Boolean = true,
        refreshDaSessao: String? = null,
        mensagem422: (List<String>?) -> String? = CampoRecusado::mensagem,
    ): ByteArray = executarComCorpo(
        pedido, cliente, logout401, permitirRenovar, refreshDaSessao, mensagem422,
    ) { it.bytes() }

    /**
     * O [executar] que entrega o corpo 2xx a [lerCorpo] com a resposta ainda
     * aberta, em vez de carregá-lo na memória. Cancelar a corrotina no meio
     * da leitura aborta o pedido na hora (um filho vigilante cancela a chamada).
     */
    internal suspend fun <T : Any> executarComCorpo(
        pedido: Request,
        cliente: OkHttpClient = this.cliente,
        logout401: Boolean = true,
        permitirRenovar: Boolean = true,
        refreshDaSessao: String? = null,
        mensagem422: (List<String>?) -> String? = CampoRecusado::mensagem,
        lerCorpo: suspend (ResponseBody) -> T,
    ): T = withContext(despachante) {
        val caminho = pedido.url.encodedPath
        registrar("execute: ${pedido.method} $caminho")
        // O token que vai neste pedido: no 401, decide se o cofre ainda é da mesma sessão.
        val tokenEnviado = tokenDoCabecalho(pedido.header("Authorization"))
        // Reenvio: o refresh token da sessão com que ele saiu. No 401, só
        // desloga se o cofre ainda tem esse.
        val sessaoDoPedido = if (permitirRenovar) null else (refreshDaSessao ?: buscarRefreshToken().token)
        val inicio = System.nanoTime()

        // O filho é cancelado assim que a corrotina é cancelada, mesmo com esta
        // thread presa no `execute`/na leitura do corpo; o `finally` dele fecha a
        // chamada na hora. No fim normal ele é descartado depois do `use`.
        val chamada = cliente.newCall(pedido)
        val vigiaCancelamento = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                chamada.cancel()
            }
        }
        val corpo: T? = try {
            chamada.execute().use { resposta ->
                registrar(
                    "execute: status ${resposta.code} " +
                        "em ${(System.nanoTime() - inicio) / 1_000_000} ms para $caminho",
                )
                when {
                    deveRenovarToken(resposta.code, logout401) -> null
                    resposta.code !in 200..299 -> {
                        val decodificado = try {
                            jsonDaAPI.decodeFromString(
                                APIErrorResponse.serializer(),
                                (resposta.body?.bytes() ?: ByteArray(0)).decodeToString(),
                            )
                        } catch (e: Exception) {
                            null
                        }
                        // O 422 de validação traz `campos`: a frase diz o que
                        // editar em vez do genérico. Sem `campos`, segue a
                        // mensagem do servidor.
                        val mensagem = (if (resposta.code == 422) mensagem422(decodificado?.campos) else null)
                            ?: decodificado?.error
                            ?: "Erro no servidor"
                        throw APIError.ServerError(mensagem, decodificado?.requestId ?: "-", resposta.code)
                    }
                    else -> resposta.body?.let { lerCorpo(it) } ?: lerCorpo("".toResponseBody())
                }
            }
        } catch (erro: IOException) {
            // O socket fechado pelo vigilante vira `IOException`; com a corrotina
            // cancelada, quem sai da tela precisa receber cancelamento, não erro de rede.
            coroutineContext.ensureActive()
            throw erro
        } finally {
            vigiaCancelamento.cancel()
        }
        if (corpo != null) return@withContext corpo

        // 401: a resposta já fechou (o `use` libera a conexão) e aqui valem as
        // regras de sessão do iOS.
        if (!permitirRenovar) {
            // 401 do reenvio: se o cofre já tem outra sessão (a conta mudou
            // no meio), não desloga quem está logado agora.
            val refreshAgora = buscarRefreshToken()
            if (refreshAgora is ResultadoLeituraToken.Ilegivel) {
                deslogarPorLoginIlegivel()
                throw APIError.LoginIlegivel()
            }
            if (refreshAgora.token != sessaoDoPedido) throw APIError.SessaoTrocada()
            aoDeslogar()
            throw APIError.Authentication()
        }

        // Lidos juntos, sem suspensão no meio: o refresh token entregue à
        // renovação é da mesma sessão do access token comparado.
        val (buscaAccess, buscaRefresh) = synchronized(gravacaoDoPar) {
            buscarAccessToken() to buscarRefreshToken()
        }
        if (buscaAccess is ResultadoLeituraToken.Ilegivel || buscaRefresh is ResultadoLeituraToken.Ilegivel) {
            deslogarPorLoginIlegivel()
            throw APIError.LoginIlegivel()
        }
        val refreshAtual = buscaRefresh.token

        when (val decisao = decidirApos401(tokenEnviado, buscaAccess.token)) {
            // Sem renovar, sem reenviar e sem deslogar: o pedido era de outra conta.
            DecisaoApos401.SessaoTrocada -> throw APIError.SessaoTrocada()

            // Outra renovação da mesma conta já trocou o token.
            is DecisaoApos401.ReenviarCom ->
                reenviarUmaVez(pedido, decisao.token, refreshAtual, cliente, mensagem422, lerCorpo)

            DecisaoApos401.Renovar -> {
                // O refresh que a renovação devolveu: é a sessão do reenvio.
                var refreshRenovado: String? = null
                renovandoEReenviando(
                    renovar = {
                        val par = refresher.renovar(refreshAtual)
                        refreshRenovado = par.refreshToken
                        par.accessToken
                    },
                    reenviar = { token -> reenviarUmaVez(pedido, token, refreshRenovado, cliente, mensagem422, lerCorpo) },
                    deslogar = {
                        // A conta mudou entre a falha e aqui: não desloga a nova.
                        if (buscarRefreshToken() == ResultadoLeituraToken.de(refreshAtual)) aoDeslogar()
                    },
                )
            }
        }
    }

    /** Reenvia o pedido uma vez com [token], sem nova renovação. O 401 dele
     *  desloga só se o cofre ainda tem [refreshDaSessao]. */
    private suspend fun <T : Any> reenviarUmaVez(
        pedido: Request,
        token: String,
        refreshDaSessao: String?,
        cliente: OkHttpClient,
        mensagem422: (List<String>?) -> String?,
        lerCorpo: suspend (ResponseBody) -> T,
    ): T = executarComCorpo(
        pedido.newBuilder().header("Authorization", "Bearer $token").build(),
        cliente = cliente,
        logout401 = true,
        permitirRenovar = false,
        refreshDaSessao = refreshDaSessao,
        mensagem422 = mensagem422,
        lerCorpo = lerCorpo,
    )

    // endregion

    // region Rotas de conta (`/auth`)

    suspend fun login(dados: LoginRequest): AuthResponse {
        val pedido = montarPedido("/auth/login", "POST", jsonDaAPI.encodeToString(LoginRequest.serializer(), dados), incluirToken = false)
        val corpo = executar(pedido, logout401 = false, mensagem422 = CampoRecusado::mensagemConta)
        return decodificar(AuthResponse.serializer(), corpo)
    }

    suspend fun register(dados: RegisterRequest): AuthResponse {
        val pedido = montarPedido("/auth/register", "POST", jsonDaAPI.encodeToString(RegisterRequest.serializer(), dados), incluirToken = false)
        val corpo = executar(pedido, logout401 = false, mensagem422 = CampoRecusado::mensagemConta)
        return decodificar(AuthResponse.serializer(), corpo)
    }

    suspend fun refreshAccessToken(refreshToken: String): AuthResponse {
        val corpoDoPedido = jsonDaAPI.encodeToString(RefreshTokenRequest.serializer(), RefreshTokenRequest(refreshToken))
        val pedido = montarPedido("/auth/refresh", "POST", corpoDoPedido, incluirToken = false)
        return decodificar(AuthResponse.serializer(), executar(pedido, logout401 = false))
    }

    suspend fun logout(refreshToken: String) {
        val corpoDoPedido = jsonDaAPI.encodeToString(LogoutRequest.serializer(), LogoutRequest(refreshToken))
        executar(montarPedido("/auth/logout", "POST", corpoDoPedido, incluirToken = false), logout401 = false)
    }

    /** Apagar a conta demora no servidor (apaga tudo em cascata): vai pelo
     *  cliente de upload, senão o app desiste com o servidor ainda apagando. */
    suspend fun deleteAccount() {
        executar(montarPedido("/auth/conta", "DELETE"), cliente = clienteUpload)
    }

    override suspend fun pedirCodigoRedefinicao(email: String): EsqueciSenhaResponse {
        val corpoDoPedido = jsonDaAPI.encodeToString(EsqueciSenhaRequest.serializer(), EsqueciSenhaRequest.de(email))
        val pedido = montarPedido("/auth/senha/esqueci", "POST", corpoDoPedido, incluirToken = false)
        return decodificar(EsqueciSenhaResponse.serializer(), executar(pedido, logout401 = false))
    }

    override suspend fun redefinirSenha(email: String, codigo: String, novaSenha: String) {
        val corpoDoPedido = jsonDaAPI.encodeToString(
            RedefinirSenhaRequest.serializer(),
            RedefinirSenhaRequest.de(email, codigo, novaSenha),
        )
        executar(montarPedido("/auth/senha/redefinir", "POST", corpoDoPedido, incluirToken = false), logout401 = false)
    }

    private fun <T> decodificar(serializador: kotlinx.serialization.DeserializationStrategy<T>, corpo: ByteArray): T =
        jsonDaAPI.decodeFromString(serializador, corpo.decodeToString())

    // endregion

    // region Rotas do sync (`SyncApi`, docs/sync-android.md §3)
    //
    // Só os caminhos e os ids no log: título, valor e categoria nunca.
    // Sem `PUT /ciclos/{id}/dias/lote` de propósito (R3/T3).

    // region Rotas de leitura (`ListasAPI`, fase 3d)

    /** Sempre com `compartilhadas=true`: sem ele o servidor manda só as viagens próprias. */
    override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> {
        var caminho = "/usuario/ciclos/resumo?skip=$skip&limit=$limit&compartilhadas=true"
        if (antesDe != null) caminho += "&antes_de=$antesDe"
        return decodificar(
            kotlinx.serialization.builtins.ListSerializer(CicloResponse.serializer()),
            executar(montarPedido(caminho)),
        )
    }

    override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> =
        decodificar(
            kotlinx.serialization.builtins.ListSerializer(DiaSoftexResponse.serializer()),
            executar(montarPedido("/ciclos/$cicloId/dias?skip=$skip&limit=$limit")),
        )

    /** `GET /ciclos/{id}` (da [ListasAPI] e da [SyncApi]: uma rota só). */
    override suspend fun getCiclo(cicloId: Long): CicloResponse =
        decodificar(CicloResponse.serializer(), executar(montarPedido("/ciclos/$cicloId")))

    // endregion

    // region Viagem compartilhada (`ViagemCompartilhadaAPI`). O código do convite nunca vai para o log.

    override suspend fun gerarConvite(cicloId: Long): ConviteResponse =
        decodificar(ConviteResponse.serializer(), executar(montarPedido("/ciclos/$cicloId/convites", "POST")))

    override suspend fun cancelarConvites(cicloId: Long) {
        executar(montarPedido("/ciclos/$cicloId/convites", "DELETE"))
    }

    override suspend fun aceitarConvite(codigo: String): CicloResponse {
        val corpo = jsonDaAPI.encodeToString(AceitarConviteRequest.serializer(), AceitarConviteRequest(codigo))
        return decodificar(CicloResponse.serializer(), executar(montarPedido("/convites/aceitar", "POST", corpo)))
    }

    override suspend fun getParticipantes(cicloId: Long): List<MembroResponse> =
        decodificar(MembrosDaAPI, executar(montarPedido("/ciclos/$cicloId/participantes"))).orEmpty()

    /** O [userId] vem do servidor (um UUID): outro formato não entra no caminho do endereço. */
    override suspend fun removerParticipante(cicloId: Long, userId: String) {
        require(ID_DE_CONTA_VALIDO.matches(userId)) { "Id de participante inválido" }
        executar(montarPedido("/ciclos/$cicloId/participantes/$userId", "DELETE"))
    }

    // endregion

    // region Cotação sugerida (`CotacaoApi`, gasto em outra moeda)

    /** `GET /cotacao/{moeda}`: cotação do Banco Central sugerida para o gasto
     *  em outra moeda. Só aceita código ISO de 3 letras maiúsculas — nada que
     *  venha de fora entra no caminho do endereço. */
    override suspend fun cotacao(moeda: String): CotacaoSugerida {
        require(CotacaoResponse.CODIGO_VALIDO.matches(moeda)) { "Código de moeda inválido" }
        val resposta = decodificar(CotacaoResponse.serializer(), executar(montarPedido("/cotacao/$moeda")))
        return resposta.sugestao(moeda) ?: throw CotacaoIlegivel()
    }

    // endregion

    // region Relatório (`ExportarAPI`, fase 4e)

    /** O servidor monta o PDF com as fotos e pode demorar: vai pelo cliente
     *  de upload (90 s de leitura), como o `executeUpload` do iOS.
     *  `comprovantes` fixo em `imagem`, como o iOS. O corpo não passa por
     *  `ByteArray`: desce por streaming direto para [gravar] (o
     *  `PastaDeRelatorios.gravar` da tela), que recebe o `Content-Length`
     *  anunciado (-1 se não veio) para conferir o teto antes de escrever. */
    override suspend fun exportarCiclo(
        cicloId: Long,
        formato: FormatoExportacao,
        gravar: suspend (entrada: InputStream, tamanhoAnunciado: Long) -> File,
    ): File = executarComCorpo(
        montarPedido("/ciclos/$cicloId/export?formato=${formato.valor}&comprovantes=imagem"),
        cliente = clienteUpload,
    ) { corpo ->
        corpo.byteStream().use { gravar(it, corpo.contentLength()) }
    }

    // endregion

    override suspend fun postCiclo(pedido: CicloCreateRequest): CicloResponse {
        val corpo = jsonDaAPI.encodeToString(CicloCreateRequest.serializer(), pedido)
        return decodificar(CicloResponse.serializer(), executar(montarPedido("/ciclos", "POST", corpo)))
    }

    override suspend fun putCiclo(cicloId: Long, pedido: CicloUpdateRequest): CicloResponse {
        val corpo = jsonDaAPI.encodeToString(CicloUpdateRequest.serializer(), pedido)
        return decodificar(CicloResponse.serializer(), executar(montarPedido("/ciclos/$cicloId", "PUT", corpo)))
    }

    override suspend fun deleteCiclo(cicloId: Long) {
        executar(montarPedido("/ciclos/$cicloId", "DELETE"))
    }

    override suspend fun postDiasLote(cicloId: Long, dias: List<DiaLoteRequest>): List<DiaSoftexResponse> {
        val corpo = jsonDaAPI.encodeToString(ListSerializer(DiaLoteRequest.serializer()), dias)
        val resposta = executar(montarPedido("/ciclos/$cicloId/dias/lote", "POST", corpo))
        return decodificar(ListSerializer(DiaSoftexResponse.serializer()), resposta)
    }

    override suspend fun deleteDia(diaId: Long) {
        executar(montarPedido("/dias/$diaId", "DELETE"))
    }

    override suspend fun postGasto(pedido: GastoCreateRequest): GastosDiaResponse {
        // As três chaves de moeda vão sempre, com `null` no gasto em reais.
        val corpo = jsonDaAPI.encodeToString(GastoCreateRequest.serializadorDaAPI, pedido)
        val resposta = executar(montarPedido("/dias/${pedido.diaId}/gastos", "POST", corpo))
        return decodificar(GastosDiaResponse.serializer(), resposta)
    }

    override suspend fun putGasto(gastoId: Long, pedido: GastoUpdateRequest): GastosDiaResponse {
        // As três chaves de moeda vão sempre: chave ausente faria o servidor manter a cotação antiga.
        val corpo = jsonDaAPI.encodeToString(GastoUpdateRequest.serializadorDaAPI, pedido)
        return decodificar(GastosDiaResponse.serializer(), executar(montarPedido("/gastos/$gastoId", "PUT", corpo)))
    }

    override suspend fun deleteGasto(gastoId: Long) {
        executar(montarPedido("/gastos/$gastoId", "DELETE"))
    }

    // region Comprovante (fase 5a, docs/comprovante-android.md §6). Nunca bytes no log.

    override suspend fun uploadComprovante(gastoId: Long, bytes: ByteArray, mime: String): GastosDiaResponse {
        val pedido = montarPedido("/gastos/$gastoId/comprovante", "POST", corpoPronto = corpoDaImagem(bytes, mime))
        return decodificar(GastosDiaResponse.serializer(), executar(pedido, cliente = clienteUpload))
    }

    override suspend fun deleteComprovante(gastoId: Long): GastosDiaResponse =
        decodificar(GastosDiaResponse.serializer(), executar(montarPedido("/gastos/$gastoId/comprovante", "DELETE")))

    override suspend fun extrairGastoDeImagem(imagem: ByteArray): GastoExtraidoResponse {
        val pedido = montarPedido("/gastos/extrair", "POST", corpoPronto = corpoDaImagem(imagem, MIME_JPEG))
        return decodificar(GastoExtraidoResponse.serializer(), executar(pedido, cliente = clienteUpload))
    }

    // endregion

    // endregion

    // region Fatura importada por arquivo (`FaturaApi`, docs/comprovante-android.md §9.1)
    //
    // O log leva só método, caminho e status (o `executar`): nem a senha do
    // PDF, nem o nome do arquivo, nem o conteúdo.

    override suspend fun lerFatura(
        arquivo: ByteArray,
        nomeArquivo: String,
        tipo: ArquivoFatura.Tipo,
        senha: String?,
        cicloId: Long?,
    ): FaturaLida {
        val pedido = montarPedido("/api/faturas/ler", "POST", corpoPronto = corpoDaFatura(arquivo, nomeArquivo, tipo, senha, cicloId))
        return decodificar(FaturaLida.serializer(), executar(pedido, cliente = clienteUpload))
    }

    override suspend fun gravarFatura(lida: FaturaLida): CreditCardBillDetailResponse {
        val corpo = jsonDaAPI.encodeToString(FaturaLida.serializer(), lida)
        val resposta = executar(montarPedido("/api/faturas", "POST", corpo), cliente = clienteUpload)
        return decodificar(CreditCardBillDetailResponse.serializer(), resposta)
    }

    override suspend fun conciliarFatura(faturaId: Long): CreditCardBillDetailResponse =
        decodificar(CreditCardBillDetailResponse.serializer(), executar(montarPedido("/api/faturas/$faturaId/conciliar", "POST")))

    override suspend fun confirmarMatchFatura(matchId: Long): ExpenseTransactionMatchResponse =
        decodificar(
            ExpenseTransactionMatchResponse.serializer(),
            executar(montarPedido("/api/faturas/matches/$matchId/confirm", "POST")),
        )

    override suspend fun removerMatchFatura(matchId: Long): ExpenseTransactionMatchResponse =
        decodificar(ExpenseTransactionMatchResponse.serializer(), executar(montarPedido("/api/faturas/matches/$matchId", "DELETE")))

    // endregion

    /**
     * Uma renovação por vez (`TokenRefresher` do iOS). Vários 401 ao mesmo
     * tempo esperam a MESMA renovação em voo: um único `/auth/refresh`. A
     * renovação roda num escopo próprio: se quem a começou for cancelado, os
     * outros que esperam continuam recebendo o resultado.
     */
    private inner class TokenRefresher {
        private val trava = Mutex()
        private val escopo = CoroutineScope(SupervisorJob() + despachante)

        /** A renovação em voo e o refresh token que ela enviou. */
        private var emVoo: Pair<String, Deferred<AuthResponse>>? = null

        suspend fun renovar(refreshToken: String?): AuthResponse {
            if (refreshToken == null) throw APIError.Authentication()

            // Antes de uma nova renovação vale tentar gravar o par pendente.
            tentarGravarParPendente()

            val tarefa = trava.withLock {
                val atual = emVoo
                if (atual != null) {
                    // A renovação em voo é de outra sessão: o resultado dela não serve.
                    if (atual.first != refreshToken) throw APIError.SessaoTrocada()
                    atual.second
                } else {
                    val nova = escopo.async(start = CoroutineStart.LAZY) {
                        val eu = coroutineContext.job
                        try {
                            renovarDeFato(refreshToken)
                        } finally {
                            withContext(NonCancellable) {
                                trava.withLock { if (emVoo?.second === eu) emVoo = null }
                            }
                        }
                    }
                    emVoo = refreshToken to nova
                    nova.start()
                    nova
                }
            }
            return tarefa.await()
        }

        private suspend fun renovarDeFato(refreshToken: String): AuthResponse {
            // Antes da 1ª tentativa: uma renovação que cruzou com o DELETE da
            // conta não serve de prova de que ela existe.
            val iniciadoEm = relogio()
            // Todas as tentativas reenviam este mesmo token.
            val resposta = try {
                repetindoSeTransitorio(esperasRefresh, dormir = dormir) { refreshAccessToken(refreshToken) }
            } catch (erro: Throwable) {
                // A conta mudou enquanto a renovação estava fora: a falha é da
                // sessão antiga e não pode deslogar a nova.
                if (erro !is CancellationException) conferirMesmaSessao(refreshToken)
                throw erro
            }
            // Só grava se o cofre ainda é da sessão que renovou: senão os
            // tokens de A iriam por cima dos de B, ou ressuscitariam uma
            // sessão que a pessoa encerrou.
            conferirEGravar(refreshToken, ParDeTokensPendente(refreshToken = resposta.refreshToken, accessToken = resposta.accessToken))
            // A conta desta sessão existe: o servidor acabou de renovar o login
            // dela. Falha de quem escuta não derruba a renovação.
            try {
                aoRenovar(iniciadoEm)
            } catch (erro: Exception) {
                registrar("aoRenovar falhou: ${erro::class.simpleName}")
            }
            return resposta
        }

        /**
         * Conferência da sessão e gravação do [par] numa região só, a mesma
         * trava da saída de sessão ([comTravaDosTokens]): um "Sair" no meio
         * não deixa o par novo no cofre nem em memória. A sessão acabou ou
         * trocou: o par é descartado, o refresh dele é revogado no servidor
         * em segundo plano (senão continuaria válido por 7 dias) e o erro da
         * conferência sobe.
         */
        private fun conferirEGravar(refreshToken: String, par: ParDeTokensPendente) {
            try {
                synchronized(gravacaoDoPar) {
                    val saidasAntes = saidasDeSessao
                    conferirMesmaSessao(refreshToken)
                    if (saidasDeSessao != saidasAntes) throw APIError.SessaoTrocada()
                    gravarParRenovado(par)
                }
            } catch (erro: APIError) {
                registrar("Par de tokens renovado descartado: sessão encerrada ou trocada")
                try {
                    revogarParDescartado(par.refreshToken)
                } catch (falha: Exception) {
                    registrar("Revogação do par descartado falhou: ${falha::class.simpleName}")
                }
                throw erro
            }
        }

        /** `POST /auth/logout` do [refreshToken] no escopo do refresher, sem
         *  esperar a resposta; falha fica só no log (sem token). */
        fun revogarEmSegundoPlano(refreshToken: String) {
            escopo.launch {
                try {
                    logout(refreshToken)
                } catch (erro: CancellationException) {
                    throw erro
                } catch (erro: Throwable) {
                    registrar("Revogação do par descartado não saiu: ${erro::class.simpleName}")
                }
            }
        }

        /** O cofre ainda tem [refreshToken]? Ilegível lança [APIError.LoginIlegivel]
         *  (sem gravar nem deslogar: o próximo pedido cai no logout único);
         *  outro token, ou nenhum, lança [APIError.SessaoTrocada]. */
        private fun conferirMesmaSessao(refreshToken: String) {
            when (val busca = buscarRefreshToken()) {
                is ResultadoLeituraToken.Ilegivel -> throw APIError.LoginIlegivel()
                is ResultadoLeituraToken.Achou -> if (busca.valor != refreshToken) throw APIError.SessaoTrocada()
                ResultadoLeituraToken.NaoExiste -> throw APIError.SessaoTrocada()
            }
        }
    }

    companion object {
        private const val TAG = "NetworkManager"
        private val METODOS_COM_CORPO = setOf("POST", "PUT", "PATCH")
        private const val MIME_JPEG = "image/jpeg"
        private const val MIME_PDF = "application/pdf"

        /** O id de conta que pode ir no caminho do `DELETE .../participantes/{id}` (o UUID do servidor). */
        private val ID_DE_CONTA_VALIDO = Regex("^[A-Za-z0-9-]{1,64}$")

        /**
         * O multipart da nota (`makeImageUploadRequest` do iOS): campo `imagem`,
         * parte `comprovante.pdf` ou `comprovante.jpg` com o `Content-Type` real
         * (o servidor confere os bytes).
         */
        internal fun corpoDaImagem(bytes: ByteArray, mime: String): RequestBody {
            val nome = if (mime == MIME_PDF) "comprovante.pdf" else "comprovante.jpg"
            return MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("imagem", nome, bytes.toRequestBody(mime.toMediaType()))
                .build()
        }

        /**
         * O multipart de `POST /api/faturas/ler` (`makeFaturaUploadRequest` do
         * iOS): os campos de texto `senha` (só se houver) e `ciclo_id` (só se
         * houver) e o arquivo no campo `arquivo`, com o mime do tipo. O nome vai
         * sem `"`, `\r` e `\n`: um nome escolhido pela pessoa não pode quebrar o
         * cabeçalho da parte.
         */
        internal fun corpoDaFatura(
            arquivo: ByteArray,
            nomeArquivo: String,
            tipo: ArquivoFatura.Tipo,
            senha: String?,
            cicloId: Long?,
        ): RequestBody {
            val construtor = MultipartBody.Builder().setType(MultipartBody.FORM)
            if (!senha.isNullOrEmpty()) construtor.addFormDataPart("senha", senha)
            if (cicloId != null) construtor.addFormDataPart("ciclo_id", cicloId.toString())
            val nomeSeguro = nomeArquivo.filter { it != '"' && it != '\r' && it != '\n' }
            construtor.addFormDataPart("arquivo", nomeSeguro, arquivo.toRequestBody(tipo.mime.toMediaType()))
            return construtor.build()
        }

        /** Base compartilhada: os dois clientes usam o mesmo pool de conexões. */
        private val base by lazy { OkHttpClient() }

        /** [leitura] vale para conectar, ler e escrever (o `timeoutIntervalForRequest`
         *  do iOS); [total] é o teto do pedido inteiro (`timeoutIntervalForResource`). */
        fun clientePadrao(leitura: Duration, total: Duration): OkHttpClient = base.newBuilder()
            .connectTimeout(leitura.toJavaDuration())
            .readTimeout(leitura.toJavaDuration())
            .writeTimeout(leitura.toJavaDuration())
            .callTimeout(total.toJavaDuration())
            .build()
    }
}
