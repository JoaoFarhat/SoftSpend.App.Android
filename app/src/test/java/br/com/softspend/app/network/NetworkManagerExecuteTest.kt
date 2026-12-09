package br.com.softspend.app.network

import br.com.softspend.app.models.LoginRequest
import br.com.softspend.app.models.RegisterRequest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Casos de `SoftSpendTests/NetworkManagerExecuteTests.swift`. */
class NetworkManagerExecuteTest {
    private val servidor = ServidorDeTeste()

    @After fun fechar() = servidor.close()

    // region (a) request_id no erro do servidor

    @Test fun quatroZeroQuatroComRequestIdDoServidor() {
        servidor.rota = { resposta(404, """{"error":"não encontrado","request_id":"abc"}""") }
        val e = esperarErro<APIError.ServerError> { managerDeTeste(servidor).buscarFeatures() }
        assertEquals(404, e.statusCode)
        assertEquals("abc", e.requestId)
        assertEquals("não encontrado", e.mensagem)
    }

    @Test fun quatroZeroQuatroSemRequestIdViraTraco() {
        servidor.rota = { resposta(404, """{"detail":"Not Found"}""") }
        val e = esperarErro<APIError.ServerError> { managerDeTeste(servidor).buscarFeatures() }
        assertEquals("-", e.requestId)
        assertEquals("Erro no servidor", e.mensagem)
    }

    @Test fun erroHtmlViraErroNoServidorComTraco() {
        servidor.rota = { resposta(502, "<html><body>Bad Gateway</body></html>") }
        val e = esperarErro<APIError.ServerError> { managerDeTeste(servidor).buscarFeatures() }
        assertEquals(502, e.statusCode)
        assertEquals("-", e.requestId)
        assertEquals("Erro no servidor", e.message)
    }

    // endregion

    // region (b) 422

    @Test fun quatrocentosEVinteEDoisComCamposUsaFraseDoCampoRecusado() {
        servidor.rota = {
            resposta(422, """{"error":"Dados de entrada invalidos","request_id":"r1","campos":["valor"]}""")
        }
        val e = esperarErro<APIError.ServerError> { managerDeTeste(servidor).buscarFeatures() }
        assertEquals(422, e.statusCode)
        assertEquals("O servidor não aceitou o valor. Edite ou apague este item.", e.message)
    }

    @Test fun quatrocentosEVinteEDoisSemCamposMantemOCodigoDoServidor() {
        servidor.rota = { resposta(422, """{"error":"total_da_viagem_acima_do_limite","request_id":"r1"}""") }
        val e = esperarErro<APIError.ServerError> { managerDeTeste(servidor).buscarFeatures() }
        assertEquals("total_da_viagem_acima_do_limite", e.mensagem)
        assertEquals(
            "O total da viagem passaria de R$ 99.999.999,99. Diminua o valor ou apague outro gasto.",
            e.message,
        )
    }

    @Test fun quatrocentosEVinteEDoisNoLoginUsaAFraseDaConta() {
        servidor.rota = { resposta(422, """{"error":"x","request_id":"r1","campos":["senha","email"]}""") }
        val e = esperarErro<APIError.ServerError> {
            managerDeTeste(servidor).login(LoginRequest.de("ana@x.com ", "Senha#123"))
        }
        assertEquals(
            "A senha precisa ter de 8 a 128 caracteres, com letra maiúscula, minúscula, número e caractere especial. " +
                "Confira o e-mail digitado.",
            e.message,
        )
    }

    // endregion

    // region (c) 401 → refresh → reenvio

    @Test fun refreshRenovaEReenviaComOTokenNovo() {
        servidor.rota = { pedido ->
            when {
                pedido.path!!.endsWith("/auth/refresh") -> resposta(200, jsonAuth())
                pedido.getHeader("Authorization") == "Bearer token-velho" ->
                    resposta(401, """{"error":"expirado","request_id":"r-exp"}""")
                else -> resposta(200, """{"open_finance":true}""")
            }
        }
        val cofre = CofreDeTokensFalso()
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, cofre, deslogar)

        val corpo = runBlocking { manager.buscarFeatures() }

        assertEquals("""{"open_finance":true}""", corpo)
        val features = servidor.pedidosPara("/api/features")
        assertEquals(2, features.size)
        assertEquals("Bearer token-velho", features[0].getHeader("Authorization"))
        assertEquals("Bearer token-novo", features[1].getHeader("Authorization"))
        val refresh = servidor.pedidosPara("/auth/refresh")
        assertEquals(1, refresh.size)
        assertEquals("""{"refresh_token":"refresh-velho"}""", refresh[0].body.readUtf8())
        assertEquals(null, refresh[0].getHeader("Authorization"))
        // O cofre ficou com o par novo (refresh antes do access) e ninguém deslogou.
        assertEquals("token-novo", cofre.accessToken)
        assertEquals("refresh-novo", cofre.refreshToken)
        assertEquals(listOf("refresh", "access"), cofre.gravacoes.toList())
        assertEquals(0, deslogar.chamadas)
    }

    // endregion

    // region (d) refresh recusado desloga

    @Test fun refreshCom401DeslogaUmaVez() {
        servidor.rota = { resposta(401, """{"error":"token inválido","request_id":"r2"}""") }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        esperarErro<APIError.Authentication> { manager.buscarFeatures() }

        assertEquals(1, deslogar.chamadas)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
        // Desloga sem revogar no servidor.
        assertEquals(0, servidor.pedidosPara("/auth/logout").size)
    }

    // endregion

    // region (e) reenvio que volta 401 desloga; 500 não

    @Test fun reenvioQueVolta401Desloga() {
        servidor.rota = { pedido ->
            if (pedido.path!!.endsWith("/auth/refresh")) {
                resposta(200, jsonAuth())
            } else {
                resposta(401, """{"error":"ainda expirado","request_id":"r3"}""")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        esperarErro<APIError.Authentication> { manager.buscarFeatures() }

        assertEquals(1, deslogar.chamadas)
        assertEquals(2, servidor.pedidosPara("/api/features").size)
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
    }

    @Test fun reenvioQueVolta500NaoDesloga() {
        servidor.rota = { pedido ->
            when {
                pedido.path!!.endsWith("/auth/refresh") -> resposta(200, jsonAuth())
                pedido.getHeader("Authorization") == "Bearer token-velho" ->
                    resposta(401, """{"error":"expirado","request_id":"r4"}""")
                else -> resposta(500, """{"error":"falha interna","request_id":"r5"}""")
            }
        }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        val e = esperarErro<APIError.ServerError> { manager.buscarFeatures() }

        assertEquals(500, e.statusCode)
        assertEquals(0, deslogar.chamadas)
    }

    // endregion

    // region (f) só o 401 mexe na sessão

    @Test fun assinaturaNecessariaNaoChamaRefresh() {
        servidor.rota = { resposta(403, """{"error":"subscription_required","request_id":"r9"}""") }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        val e = esperarErro<APIError.ServerError> { manager.buscarFeatures() }

        assertTrue(e.assinaturaNecessaria)
        assertEquals(0, servidor.pedidosPara("/auth/refresh").size)
        assertEquals(0, deslogar.chamadas)
    }

    @Test fun quatrocentosEUmNoLoginNaoRenovaNemDesloga() {
        servidor.rota = { resposta(401, """{"error":"invalid_credentials","request_id":"r7"}""") }
        val deslogar = Contador()
        val manager = managerDeTeste(servidor, deslogar = deslogar)

        val e = esperarErro<APIError.ServerError> { manager.login(LoginRequest.de(" ana@x.com", "errada")) }

        assertEquals(401, e.statusCode)
        assertEquals(0, servidor.pedidosPara("/auth/refresh").size)
        assertEquals(0, deslogar.chamadas)
        val login = servidor.pedidosPara("/auth/login").single()
        assertEquals(null, login.getHeader("Authorization"))
        assertEquals("""{"email":"ana@x.com","senha":"errada"}""", login.body.readUtf8())
    }

    // endregion

    // region (h) clientes

    @Test fun deleteAccountSaiPeloClienteDeUpload() {
        servidor.rota = { resposta(200) }
        val manager = managerDeTeste(servidor)

        runBlocking { manager.deleteAccount() }

        val pedido = servidor.pedidosPara("/auth/conta").single()
        assertEquals("DELETE", pedido.method)
        assertEquals("upload", pedido.getHeader("X-Cliente-Teste"))
        assertEquals("Bearer token-velho", pedido.getHeader("Authorization"))
    }

    @Test fun clientesPadraoTemOsTemposDoIOS() {
        val manager = NetworkManager(CofreDeTokensFalso(), {}, {})
        assertEquals(8_000, manager.cliente.readTimeoutMillis)
        assertEquals(8_000, manager.cliente.connectTimeoutMillis)
        assertEquals(8_000, manager.cliente.callTimeoutMillis)
        assertEquals(90_000, manager.clienteUpload.readTimeoutMillis)
        assertEquals(90_000, manager.clienteUpload.writeTimeoutMillis)
        assertEquals(300_000, manager.clienteUpload.callTimeoutMillis)
    }

    // endregion

    // region (i) cancelamento na hora

    /** Espera o pedido chegar ao servidor: sem isso o cancelamento podia
     *  acontecer antes da chamada nascer e o teste não mediria nada. */
    private suspend fun esperarPedidoEmVoo(caminho: String = "/api/features") {
        val saiu = withTimeoutOrNull(1_000) {
            while (servidor.pedidosPara(caminho).isEmpty()) delay(10)
            true
        }
        assertTrue("o pedido não chegou ao servidor", saiu == true)
    }

    @Test fun cancelamentoDuranteDownloadTerminaNaHora() = runBlocking {
        val corpoGrande = "x".repeat(256 * 1024)
        servidor.rota = { resposta(200, corpoGrande).throttleBody(1024, 1, TimeUnit.SECONDS) }
        val trabalho = async { managerDeTeste(servidor).buscarFeatures() }
        esperarPedidoEmVoo()
        delay(300)

        val inicio = System.nanoTime()
        trabalho.cancel()
        val terminou = withTimeoutOrNull(2_000) {
            trabalho.join()
            true
        }
        val decorrido = (System.nanoTime() - inicio) / 1_000_000

        assertTrue("o pedido seguiu por ${decorrido} ms depois do cancelamento", terminou == true)
    }

    @Test fun cancelamentoSemRespostaDoServidorTerminaNaHora() = runBlocking {
        servidor.rota = { MockResponse().apply { setSocketPolicy(SocketPolicy.NO_RESPONSE) } }
        val trabalho = async { managerDeTeste(servidor).buscarFeatures() }
        esperarPedidoEmVoo()
        delay(300)

        val inicio = System.nanoTime()
        trabalho.cancel()
        val terminou = withTimeoutOrNull(2_000) {
            trabalho.join()
            true
        }
        val decorrido = (System.nanoTime() - inicio) / 1_000_000

        assertTrue("o pedido seguiu por ${decorrido} ms depois do cancelamento", terminou == true)
    }

    @Test fun pedido200NormalDevolveOCorpoInteiro() = runBlocking {
        val corpoGrande = "x".repeat(256 * 1024)
        servidor.rota = { resposta(200, corpoGrande) }

        val corpo = managerDeTeste(servidor).buscarFeatures()

        assertEquals(corpoGrande, corpo)
    }

    // endregion

    // region Rotas de conta

    @Test fun rotasDeContaUsamOsCaminhosEOsCorposDoIOS() {
        servidor.rota = { pedido ->
            when {
                pedido.path!!.endsWith("/auth/senha/esqueci") ->
                    resposta(200, """{"expires_in_seconds":600,"resend_after_seconds":60}""")
                pedido.path!!.endsWith("/auth/register") -> resposta(201, jsonAuth())
                else -> resposta(204)
            }
        }
        val manager = managerDeTeste(servidor)

        runBlocking {
            val esqueci = manager.pedirCodigoRedefinicao(" ana@x.com\n")
            assertEquals(600, esqueci.expiresInSeconds)
            assertEquals(60, esqueci.resendAfterSeconds)
            manager.redefinirSenha("ana@x.com ", " 123456 ", "Nova#Senha1")
            manager.logout("refresh-velho")
            val auth = manager.register(RegisterRequest.de("Ana", "ana", "ana@x.com ", "Senha#123"))
            assertEquals("token-novo", auth.accessToken)
        }

        assertEquals("""{"email":"ana@x.com"}""", servidor.pedidosPara("/auth/senha/esqueci").single().body.readUtf8())
        assertEquals(
            """{"email":"ana@x.com","codigo":"123456","nova_senha":"Nova#Senha1"}""",
            servidor.pedidosPara("/auth/senha/redefinir").single().body.readUtf8(),
        )
        val logout = servidor.pedidosPara("/auth/logout").single()
        assertEquals("POST", logout.method)
        assertEquals("""{"refresh_token":"refresh-velho"}""", logout.body.readUtf8())
        assertEquals(
            """{"nome":"Ana","username":"ana","email":"ana@x.com","senha":"Senha#123"}""",
            servidor.pedidosPara("/auth/register").single().body.readUtf8(),
        )
        // Nenhuma rota de conta (fora o DELETE /auth/conta) leva o token.
        synchronized(servidor.pedidos) { servidor.pedidos.forEach { assertEquals(null, it.getHeader("Authorization")) } }
    }

    // endregion
}
