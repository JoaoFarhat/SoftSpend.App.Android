package br.com.softspend.app.network

import java.util.Base64
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/**
 * Cofre falso em memória (o `CofreEmMemoria`/`CofreDeTokensFalso` dos testes
 * do iOS): grava e lê na hora, e recusa a gravação ou ilegibiliza a leitura
 * sob comando.
 */
class CofreDeTokensFalso(access: String? = "token-velho", refresh: String? = "refresh-velho") : CofreDeTokens {
    @Volatile var accessToken: String? = access
    @Volatile var refreshToken: String? = refresh
    @Volatile var recusarGravacao = false
    @Volatile var leituraIlegivel = false

    /** Cada gravação aceita, na ordem: "refresh" ou "access". */
    val gravacoes: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val tentativasDeGravacao = AtomicInteger()

    override fun buscarAccessToken(): ResultadoLeituraToken =
        if (leituraIlegivel) ResultadoLeituraToken.Ilegivel("Teste") else ResultadoLeituraToken.de(accessToken)

    override fun buscarRefreshToken(): ResultadoLeituraToken =
        if (leituraIlegivel) ResultadoLeituraToken.Ilegivel("Teste") else ResultadoLeituraToken.de(refreshToken)

    override fun gravarAccessToken(token: String): ResultadoGravacaoToken = gravar("access") { accessToken = token }
    override fun gravarRefreshToken(token: String): ResultadoGravacaoToken = gravar("refresh") { refreshToken = token }

    override fun apagarTokens() {
        accessToken = null
        refreshToken = null
    }

    @Synchronized
    private fun gravar(nome: String, aplicar: () -> Unit): ResultadoGravacaoToken {
        tentativasDeGravacao.incrementAndGet()
        if (recusarGravacao) return ResultadoGravacaoToken.Recusou("Teste")
        aplicar()
        gravacoes.add(nome)
        return ResultadoGravacaoToken.Gravou
    }
}

/** Conta quantas vezes o logout foi chamado. */
class Contador {
    private val n = AtomicInteger()
    val chamadas: Int get() = n.get()
    fun registrar() { n.incrementAndGet() }
}

/** MockWebServer que responde por uma função e guarda os pedidos recebidos. */
class ServidorDeTeste : AutoCloseable {
    val servidor = MockWebServer()
    val pedidos: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

    @Volatile var rota: (RecordedRequest) -> MockResponse = { resposta(200, "{}") }

    init {
        servidor.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                pedidos.add(request)
                return rota(request)
            }
        }
        servidor.start()
    }

    val url: String get() = servidor.url("/").toString()

    fun pedidosPara(sufixo: String): List<RecordedRequest> =
        synchronized(pedidos) { pedidos.filter { it.path.orEmpty().substringBefore('?').endsWith(sufixo) } }

    override fun close() = servidor.shutdown()
}

fun resposta(status: Int, corpo: String = ""): MockResponse =
    MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(corpo)

/** Corpo do `/auth/refresh` que devolve o par [access]/[refresh]. */
fun jsonAuth(access: String = "token-novo", refresh: String = "refresh-novo"): String =
    """{"id":"u1","nome":"Ana","username":"ana","email":"ana@x.com","access_token":"$access",""" +
        """"refresh_token":"$refresh","expires_in":900,"token_type":"bearer"}"""

/** JWT de mentira (assinatura qualquer) com o [sub] dado; [marca] diferencia tokens da mesma conta. */
fun jwt(sub: String, marca: String): String {
    val codificador = Base64.getUrlEncoder().withoutPadding()
    val cabecalho = codificador.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
    val payload = codificador.encodeToString("""{"sub":"$sub","m":"$marca"}""".toByteArray())
    return "$cabecalho.$payload.assinatura"
}

/** Cliente rápido para os testes, com uma marca no cabeçalho para saber por qual cliente o pedido saiu. */
fun clienteDeTeste(marca: String): OkHttpClient = OkHttpClient.Builder()
    .callTimeout(10, TimeUnit.SECONDS)
    .addInterceptor { cadeia -> cadeia.proceed(cadeia.request().newBuilder().header("X-Cliente-Teste", marca).build()) }
    .build()

/** Monta o `NetworkManager` dos testes: sem esperas de verdade e com o log guardado em [logs]. */
fun managerDeTeste(
    servidor: ServidorDeTeste,
    cofre: CofreDeTokens = CofreDeTokensFalso(),
    deslogar: Contador = Contador(),
    deslogarIlegivel: Contador = Contador(),
    aoRenovar: (Long) -> Unit = {},
    esperas: MutableList<Duration> = Collections.synchronizedList(mutableListOf()),
    logs: MutableList<String> = Collections.synchronizedList(mutableListOf()),
): NetworkManager = NetworkManager(
    tokens = cofre,
    aoDeslogar = deslogar::registrar,
    aoDeslogarPorLoginIlegivel = deslogarIlegivel::registrar,
    aoRenovar = aoRenovar,
    baseUrl = servidor.url,
    cliente = clienteDeTeste("comum"),
    clienteUpload = clienteDeTeste("upload"),
    dormir = { esperas.add(it) },
    registrar = { logs.add(it) },
)

/** Roda [bloco] e devolve o erro do tipo [tipo] que ele lançou (falha o teste se não lançou ou lançou outro). */
fun <E : Throwable> esperarErroDe(tipo: Class<E>, bloco: suspend () -> Unit): E {
    val erro = try {
        kotlinx.coroutines.runBlocking { bloco() }
        null
    } catch (e: Throwable) {
        e
    }
    if (erro == null) throw AssertionError("devia lançar ${tipo.simpleName}")
    if (!tipo.isInstance(erro)) throw AssertionError("esperava ${tipo.simpleName}, veio ${erro::class.simpleName}")
    return tipo.cast(erro)!!
}

inline fun <reified E : Throwable> esperarErro(noinline bloco: suspend () -> Unit): E =
    esperarErroDe(E::class.java, bloco)

/** Um pedido autenticado qualquer (o `fetchFeatures` dos testes do iOS). */
suspend fun NetworkManager.buscarFeatures(): String =
    executar(montarPedido("/api/features")).decodeToString()
