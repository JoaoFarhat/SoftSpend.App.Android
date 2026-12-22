package br.com.softspend.app.network

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A renovação do token pelas regras do iOS (`RefreshRetryTests.swift`,
 * `NetworkManagerExecuteTests.swift`, `SessaoTrocadaRedeTests` e §4 de
 * `docs/keychain-login.md`), com MockWebServer e o cofre falso em memória.
 */
class RenovacaoDeTokenTest {
    private val servidor = ServidorDeTeste()

    @After fun fechar() = servidor.close()

    private fun ehRefresh(caminho: String?) = caminho.orEmpty().endsWith("/auth/refresh")

    @Test fun doisPedidosCom401AoMesmoTempoFazemUmSoRefresh() {
        // Tokens JWT da mesma conta, como no app: o 401 que chega depois de a
        // renovação já ter gravado o token novo é reenviado com ele (sem
        // renovar de novo). Com tokens que não são JWT esse 401 tardio virava
        // `SessaoTrocada` e o teste falhava às vezes no CI.
        val velho = jwt("u1", "velho")
        val novo = jwt("u1", "novo")
        val doisLevaram401 = CountDownLatch(2)
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> {
                    // Só responde depois que os dois pedidos voltaram 401.
                    doisLevaram401.await(5, TimeUnit.SECONDS)
                    resposta(200, jsonAuth(access = novo))
                }
                pedido.getHeader("Authorization") == "Bearer $velho" -> {
                    doisLevaram401.countDown()
                    resposta(401, """{"error":"expirado","request_id":"r"}""")
                }
                else -> resposta(200, "ok")
            }
        }
        val cofre = CofreDeTokensFalso(access = velho)
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar)

        val corpos = runBlocking {
            listOf(
                async(Dispatchers.IO) { manager.buscarFeatures() },
                async(Dispatchers.IO) { manager.buscarFeatures() },
            ).awaitAll()
        }

        assertEquals(listOf("ok", "ok"), corpos)
        assertEquals(0, doisLevaram401.count)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
        val reenvios = servidor.pedidosPara("/api/features").filter { it.getHeader("Authorization") == "Bearer $novo" }
        assertEquals(2, reenvios.size)
        assertEquals(novo, cofre.accessToken)
        assertEquals(0, deslogar.chamadas)
    }

    @Test fun segundo401DuranteAGravacaoDoParReenviaComTokenNovo() {
        val velho = jwt("u1", "velho")
        val novo = jwt("u1", "novo")
        val refreshNovo = "refresh-novo"
        val refreshGravado = CountDownLatch(1)
        val liberarGravacaoAccess = CountDownLatch(1)
        val liberarAoRenovar = CountDownLatch(1)
        val proximaLeituraEhDoY = AtomicBoolean(false)
        val yLeuAccessApos401 = CountDownLatch(1)

        val cofreEmMemoria = CofreDeTokensFalso(access = velho)
        val cofre = CofreComGanchos(cofreEmMemoria)
        cofre.depoisDeGravarRefresh = {
            refreshGravado.countDown()
            liberarGravacaoAccess.await(5, TimeUnit.SECONDS)
        }
        cofre.aoDevolverAccess = {
            if (proximaLeituraEhDoY.compareAndSet(true, false)) yLeuAccessApos401.countDown()
        }

        servidor.rota = { pedido ->
            val caminho = pedido.path.orEmpty()
            when {
                ehRefresh(pedido.path) -> resposta(200, jsonAuth(access = novo, refresh = refreshNovo))
                pedido.getHeader("Authorization") == "Bearer $velho" && "pedido=y" in caminho -> {
                    refreshGravado.await(5, TimeUnit.SECONDS)
                    proximaLeituraEhDoY.set(true)
                    resposta(401, """{"error":"expirado","request_id":"r"}""")
                }
                pedido.getHeader("Authorization") == "Bearer $velho" -> resposta(401, """{"error":"expirado","request_id":"r"}""")
                else -> resposta(200, "ok")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(
            servidor,
            cofre,
            deslogar,
            aoRenovar = { liberarAoRenovar.await(5, TimeUnit.SECONDS) },
        )

        val corpos = runBlocking {
            val x = async(Dispatchers.IO) {
                manager.executar(manager.montarPedido("/api/features?pedido=x")).decodeToString()
            }
            val y = async(Dispatchers.IO) {
                manager.executar(manager.montarPedido("/api/features?pedido=y")).decodeToString()
            }
            try {
                yLeuAccessApos401.await(150, TimeUnit.MILLISECONDS)
                liberarGravacaoAccess.countDown()
                val corpoY = try {
                    y.await()
                } finally {
                    liberarAoRenovar.countDown()
                }
                listOf(x.await(), corpoY)
            } finally {
                liberarGravacaoAccess.countDown()
                liberarAoRenovar.countDown()
            }
        }

        assertEquals(listOf("ok", "ok"), corpos)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
        val reenvios = servidor.pedidosPara("/api/features").filter { it.getHeader("Authorization") == "Bearer $novo" }
        assertEquals(2, reenvios.size)
        assertTrue(reenvios.any { "pedido=y" in it.path.orEmpty() })
        assertEquals(novo, cofreEmMemoria.accessToken)
        assertEquals(refreshNovo, cofreEmMemoria.refreshToken)
        assertEquals(0, deslogar.chamadas)
    }

    @Test fun refresh503503200RenovaNaTerceiraComOMesmoToken() {
        val statusDoRefresh = ArrayDeque(listOf(503, 503, 200))
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> {
                    val status = synchronized(statusDoRefresh) { statusDoRefresh.removeFirst() }
                    if (status == 200) resposta(200, jsonAuth()) else resposta(status, """{"error":"fora"}""")
                }
                pedido.getHeader("Authorization") == "Bearer token-velho" -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
        val esperas = Collections.synchronizedList(mutableListOf<Duration>())
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar, esperas = esperas)

        assertEquals("ok", runBlocking { manager.buscarFeatures() })

        val refresh = servidor.pedidosPara("/auth/refresh")
        assertEquals(3, refresh.size)
        refresh.forEach { assertEquals("""{"refresh_token":"refresh-velho"}""", it.body.readUtf8()) }
        assertEquals(listOf(1.seconds, 3.seconds), esperas.toList())
        assertEquals(0, deslogar.chamadas)
    }

    @Test fun refreshQueFalhaNasTresTentativasDesloga() {
        servidor.rota = { pedido -> if (ehRefresh(pedido.path)) resposta(503, "{}") else resposta(401, "{}") }
        val esperas = Collections.synchronizedList(mutableListOf<Duration>())
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar, esperas = esperas)

        esperarErro<APIError.Authentication> { manager.buscarFeatures() }

        assertEquals(3, servidor.pedidosPara("/auth/refresh").size)
        assertEquals(listOf(1.seconds, 3.seconds), esperas.toList())
        assertEquals(1, deslogar.chamadas)
    }

    @Test fun refresh429NaoDeslogaNemRepete() {
        servidor.rota = { pedido ->
            if (ehRefresh(pedido.path)) resposta(429, """{"error":"Rate limit exceeded","request_id":"r"}""") else resposta(401, "{}")
        }
        val cofre = CofreDeTokensFalso()
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar)

        val e = esperarErro<APIError.ServerError> { manager.buscarFeatures() }

        assertEquals(429, e.statusCode)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
        assertEquals(0, deslogar.chamadas)
        // O mesmo refresh continua no cofre, para tentar depois.
        assertEquals("refresh-velho", cofre.refreshToken)
        assertEquals("token-velho", cofre.accessToken)
    }

    @Test fun quatrocentosEUmComOCofreJaDeOutraContaNaoRenovaNemDesloga() {
        val tokenA = jwt("conta-a", "1")
        val tokenB = jwt("conta-b", "1")
        val cofre = CofreDeTokensFalso(access = tokenA, refresh = "refresh-a")
        servidor.rota = { pedido ->
            if (pedido.getHeader("Authorization") == "Bearer $tokenA") {
                // Enquanto o pedido de A estava fora, A saiu e B entrou.
                cofre.accessToken = tokenB
                cofre.refreshToken = "refresh-b"
                resposta(401, "{}")
            } else {
                resposta(200, "ok")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar)

        esperarErro<APIError.SessaoTrocada> { manager.buscarFeatures() }

        assertEquals(0, servidor.pedidosPara("/auth/refresh").size)
        assertEquals(1, servidor.pedidosPara("/api/features").size)
        assertEquals(0, deslogar.chamadas)
        assertEquals(tokenB, cofre.accessToken)
    }

    @Test fun quatrocentosEUmComOCofreJaRenovadoNaMesmaContaReenviaSemRenovar() {
        val tokenVelho = jwt("conta-a", "1")
        val tokenNovo = jwt("conta-a", "2")
        val cofre = CofreDeTokensFalso(access = tokenVelho, refresh = "refresh-a1")
        servidor.rota = { pedido ->
            if (pedido.getHeader("Authorization") == "Bearer $tokenVelho") {
                // Outra renovação da mesma conta trocou o par no meio-tempo.
                cofre.accessToken = tokenNovo
                cofre.refreshToken = "refresh-a2"
                resposta(401, "{}")
            } else {
                resposta(200, "ok")
            }
        }
        val manager = managerDeTeste(servidor, cofre)

        assertEquals("ok", runBlocking { manager.buscarFeatures() })

        assertEquals(0, servidor.pedidosPara("/auth/refresh").size)
        val features = servidor.pedidosPara("/api/features")
        assertEquals(2, features.size)
        assertEquals("Bearer $tokenNovo", features[1].getHeader("Authorization"))
    }

    @Test fun contaTrocadaDuranteORefreshNaoDeslogaANova() {
        val cofre = CofreDeTokensFalso()
        servidor.rota = { pedido ->
            if (ehRefresh(pedido.path)) {
                // A saiu e B entrou enquanto a renovação de A estava fora.
                cofre.accessToken = "token-b"
                cofre.refreshToken = "refresh-b"
                resposta(401, "{}")
            } else {
                resposta(401, "{}")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar)

        esperarErro<APIError.SessaoTrocada> { manager.buscarFeatures() }

        assertEquals(0, deslogar.chamadas)
        assertEquals("refresh-b", cofre.refreshToken)
    }

    @Test fun cancelamentoDuranteORefreshNaoDesloga() {
        val refreshChegou = CountDownLatch(1)
        val liberarRefresh = CountDownLatch(1)
        val refreshRespondido = CountDownLatch(1)
        servidor.rota = { pedido ->
            if (ehRefresh(pedido.path)) {
                refreshChegou.countDown()
                liberarRefresh.await(5, TimeUnit.SECONDS)
                refreshRespondido.countDown()
                resposta(401, "{}")
            } else {
                resposta(401, "{}")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        runBlocking {
            val pedido = launch(Dispatchers.IO) { manager.buscarFeatures() }
            assertTrue(refreshChegou.await(5, TimeUnit.SECONDS))
            pedido.cancel()
            pedido.join()
            assertTrue(pedido.isCancelled)
        }
        liberarRefresh.countDown()
        assertTrue(refreshRespondido.await(5, TimeUnit.SECONDS))
        Thread.sleep(300)

        assertEquals(0, deslogar.chamadas)
    }

    @Test fun gravacaoRecusadaMantemOParEmMemoriaEOProximoPedidoUsaOParNovo() {
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> resposta(200, jsonAuth())
                pedido.getHeader("Authorization") == "Bearer token-velho" -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
        val cofre = CofreDeTokensFalso().apply { recusarGravacao = true }
        val deslogar = Contador()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val manager = managerDeTeste(servidor, cofre, deslogar, logs = logs)

        // A renovação dá certo mesmo com a gravação recusada.
        assertEquals("ok", runBlocking { manager.buscarFeatures() })
        assertNotNull(manager.parDeTokensPendente)
        assertEquals("refresh-velho", cofre.refreshToken)
        // Recusou o refresh: o access nem tentou.
        assertEquals(1, cofre.tentativasDeGravacao.get())
        assertTrue(logs.any { it.contains("ficou só em memória") })

        // Ainda recusando: o próximo pedido sai com o token novo da memória, sem nova renovação.
        assertEquals("ok", runBlocking { manager.buscarFeatures() })
        val features = servidor.pedidosPara("/api/features").map { it.getHeader("Authorization") }
        assertEquals(listOf("Bearer token-velho", "Bearer token-novo", "Bearer token-novo"), features)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)

        // O cofre voltou a aceitar: o começo do próximo pedido grava o par (refresh → access).
        cofre.recusarGravacao = false
        assertEquals("ok", runBlocking { manager.buscarFeatures() })
        assertEquals(listOf("refresh", "access"), cofre.gravacoes.toList())
        assertEquals("refresh-novo", cofre.refreshToken)
        assertEquals("token-novo", cofre.accessToken)
        assertNull(manager.parDeTokensPendente)
        assertEquals(0, deslogar.chamadas)
    }

    @Test fun renovacaoComPendenteUsaORefreshDaMemoriaENaoReenviaOAntigo() {
        var rodada = 0
        var expirados = setOf("Bearer token-velho")
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> {
                    rodada++
                    resposta(200, jsonAuth(access = "token-$rodada", refresh = "refresh-$rodada"))
                }
                pedido.getHeader("Authorization") in expirados -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
        val cofre = CofreDeTokensFalso().apply { recusarGravacao = true }
        val manager = managerDeTeste(servidor, cofre)

        runBlocking {
            manager.buscarFeatures() // renova para o par 1, que fica pendente
            cofre.recusarGravacao = false
            expirados = setOf("Bearer token-velho", "Bearer token-1")
            // O par 1 é gravado no começo deste pedido; o 401 do token-1 renova com o refresh-1.
            manager.buscarFeatures()
        }

        val enviados = servidor.pedidosPara("/auth/refresh").map { it.body.readUtf8() }
        assertEquals(listOf("""{"refresh_token":"refresh-velho"}""", """{"refresh_token":"refresh-1"}"""), enviados)
        assertEquals("refresh-2", cofre.refreshToken)
        assertNull(manager.parDeTokensPendente)
    }

    @Test fun logoutDescartaOParPendente() {
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> resposta(200, jsonAuth())
                pedido.getHeader("Authorization") == "Bearer token-velho" -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
        val cofre = CofreDeTokensFalso().apply { recusarGravacao = true }
        val manager = managerDeTeste(servidor, cofre)
        runBlocking { manager.buscarFeatures() }
        assertNotNull(manager.parDeTokensPendente)

        manager.descartarParDeTokensPendente()
        cofre.apagarTokens()

        assertNull(manager.parDeTokensPendente)
        assertEquals(ResultadoLeituraToken.NaoExiste, manager.buscarAccessToken())
    }

    @Test fun loginIlegivelNaoEnviaEDeslogaUmaVezSo() {
        servidor.rota = { resposta(200, "ok") }
        val cofre = CofreDeTokensFalso().apply { leituraIlegivel = true }
        val deslogar = Contador()
        val deslogarIlegivel = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar, deslogarIlegivel)

        repeat(3) { esperarErro<APIError.LoginIlegivel> { manager.buscarFeatures() } }

        assertEquals(0, servidor.pedidos.size)
        assertEquals(1, deslogarIlegivel.chamadas)
        assertEquals(0, deslogar.chamadas)
        assertEquals("Não foi possível ler seu login neste celular. Entre de novo.", APIError.LoginIlegivel().message)

        // A pessoa entrou de novo: um login ilegível depois volta a deslogar.
        cofre.leituraIlegivel = false
        assertEquals("ok", runBlocking { manager.buscarFeatures() })
        cofre.leituraIlegivel = true
        esperarErro<APIError.LoginIlegivel> { manager.buscarFeatures() }
        assertEquals(2, deslogarIlegivel.chamadas)
    }

    @Test fun nenhumLogLevaToken() {
        servidor.rota = { pedido ->
            when {
                ehRefresh(pedido.path) -> resposta(200, jsonAuth())
                pedido.getHeader("Authorization") == "Bearer token-velho" -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
        val cofre = CofreDeTokensFalso().apply { recusarGravacao = true }
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val manager = managerDeTeste(servidor, cofre, logs = logs)

        runBlocking {
            manager.buscarFeatures()
            manager.logout("refresh-novo")
        }
        cofre.leituraIlegivel = true
        manager.descartarParDeTokensPendente()
        esperarErro<APIError.LoginIlegivel> { manager.buscarFeatures() }

        assertTrue(logs.size > 5)
        val segredos = listOf("token-velho", "token-novo", "refresh-velho", "refresh-novo")
        logs.forEach { linha -> segredos.forEach { assertFalse(linha.contains(it)) } }
    }

    private class CofreComGanchos(private val dentro: CofreDeTokensFalso) : CofreDeTokens {
        var aoDevolverAccess: () -> Unit = {}
        var depoisDeGravarRefresh: () -> Unit = {}

        override fun buscarAccessToken(): ResultadoLeituraToken {
            val resultado = dentro.buscarAccessToken()
            aoDevolverAccess()
            return resultado
        }

        override fun buscarRefreshToken(): ResultadoLeituraToken = dentro.buscarRefreshToken()

        override fun gravarAccessToken(token: String): ResultadoGravacaoToken = dentro.gravarAccessToken(token)

        override fun gravarRefreshToken(token: String): ResultadoGravacaoToken {
            val resultado = dentro.gravarRefreshToken(token)
            if (resultado == ResultadoGravacaoToken.Gravou) depoisDeGravarRefresh()
            return resultado
        }

        override fun apagarTokens() = dentro.apagarTokens()
    }
}
