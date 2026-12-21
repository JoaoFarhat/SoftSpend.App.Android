package br.com.softspend.app.services

import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokens
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.network.NetworkManager
import br.com.softspend.app.network.ResultadoGravacaoToken
import br.com.softspend.app.network.ResultadoLeituraToken
import br.com.softspend.app.network.ServidorDeTeste
import br.com.softspend.app.network.buscarFeatures
import br.com.softspend.app.network.clienteDeTeste
import br.com.softspend.app.network.esperarErro
import br.com.softspend.app.network.jsonAuth
import br.com.softspend.app.network.resposta
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Sair" no meio de um `/auth/refresh`: a conferência de sessão e a gravação
 * do par renovado são uma região só, a mesma trava que o logout pega para
 * apagar os tokens. O par novo nunca fica no cofre nem em memória depois da
 * saída, e o refresh dele é revogado no servidor.
 */
class SairDuranteRenovacaoTest {
    private val servidor = ServidorDeTeste()

    @After fun fechar() = servidor.close()

    /**
     * Cofre falso com ganchos: [naConferencia] roda na primeira leitura do
     * refresh depois que o servidor respondeu ao `/auth/refresh` (a
     * conferência da renovação), DEPOIS de a leitura já ter visto o refresh
     * antigo — a conferência passa e a pessoa sai logo em seguida.
     * [naGravacaoDoRefresh] roda na gravação do refresh renovado.
     */
    private class CofreComGanchos(val base: CofreDeTokensFalso = CofreDeTokensFalso()) : CofreDeTokens by base {
        val refreshRespondido = AtomicBoolean(false)
        @Volatile var naConferencia: () -> Unit = {}
        @Volatile var naGravacaoDoRefresh: () -> Unit = {}

        override fun buscarRefreshToken(): ResultadoLeituraToken {
            val lido = base.buscarRefreshToken()
            if (refreshRespondido.compareAndSet(true, false)) naConferencia()
            return lido
        }

        override fun gravarRefreshToken(token: String): ResultadoGravacaoToken {
            naGravacaoDoRefresh()
            return base.gravarRefreshToken(token)
        }
    }

    private class Bancada(val cofre: CofreComGanchos, servidor: ServidorDeTeste) {
        /** Refresh revogado pela própria renovação (par descartado). */
        val revogadosPelaRenovacao: MutableList<String> = Collections.synchronizedList(mutableListOf())
        /** Refresh revogado pelo logout. */
        val revogadosPeloLogout: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        lateinit var auth: AuthService

        val rede = NetworkManager(
            tokens = cofre,
            aoDeslogar = { auth.logout(revogandoNoServidor = false) },
            aoDeslogarPorLoginIlegivel = { auth.logoutPorLoginIlegivel() },
            baseUrl = servidor.url,
            cliente = clienteDeTeste("comum"),
            clienteUpload = clienteDeTeste("upload"),
            dormir = {},
            registrar = { logs.add(it) },
            revogarParDescartado = { revogadosPelaRenovacao.add(it) },
        )

        init {
            // Como o `doAparelho`: a saída de sessão pega a trava dos tokens da rede.
            auth = AuthService(
                usuario = GuardaUsuarioEmMemoria(),
                tokens = cofre,
                apiDeSessao = FakeRedefinicaoSenhaAPI(),
                entrarNoServidor = { error("sem login neste teste") },
                registrarNoServidor = { error("sem cadastro neste teste") },
                deletarContaNoServidor = {},
                apagarDadosLocais = {},
                lerRefreshTokenParaRevogar = { rede.buscarRefreshToken().token },
                descartarTokensEmMemoria = { rede.descartarParDeTokensPendente() },
                revogarSessaoNoServidor = { revogadosPeloLogout.add(it) },
                registrar = { logs.add(it) },
                escopo = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                exclusoes = ExclusoesPendentesEmMemoria(),
                comTravaDosTokens = { bloco -> rede.comTravaDosTokens(bloco) },
            )
        }
    }

    /** Servidor: o token velho dá 401; o `/auth/refresh` devolve o par novo
     *  (refresh-novo/token-novo) e arma o gancho da conferência. */
    private fun rotaComRefresh(cofre: CofreComGanchos) {
        servidor.rota = { pedido ->
            when {
                pedido.path.orEmpty().endsWith("/auth/refresh") -> {
                    cofre.refreshRespondido.set(true)
                    resposta(200, jsonAuth())
                }
                pedido.getHeader("Authorization") == "Bearer token-velho" -> resposta(401, "{}")
                else -> resposta(200, "ok")
            }
        }
    }

    private fun conferirSessaoEncerrada(b: Bancada) {
        assertNull(b.cofre.base.refreshToken)
        assertNull(b.cofre.base.accessToken)
        assertNull(b.rede.parDeTokensPendente)
        assertEquals(ResultadoLeituraToken.NaoExiste, b.rede.buscarRefreshToken())
        assertEquals(ResultadoLeituraToken.NaoExiste, b.rede.buscarAccessToken())
    }

    private fun conferirLogsSemToken(b: Bancada) {
        val segredos = listOf("token-velho", "token-novo", "refresh-velho", "refresh-novo")
        b.logs.forEach { linha -> segredos.forEach { assertTrue(linha, !linha.contains(it)) } }
    }

    @Test fun sairDepoisDaConferenciaNaoGravaOParNovoERevogaOR2() {
        val cofre = CofreComGanchos()
        val b = Bancada(cofre, servidor)
        cofre.naConferencia = { b.auth.logout() }
        rotaComRefresh(cofre)

        esperarErro<APIError.SessaoTrocada> { b.rede.buscarFeatures() }

        conferirSessaoEncerrada(b)
        assertTrue(cofre.base.gravacoes.isEmpty())
        // O logout revogou o refresh que estava no cofre; a renovação, o R2 que descartou.
        assertEquals(listOf("refresh-velho"), b.revogadosPeloLogout.toList())
        assertEquals(listOf("refresh-novo"), b.revogadosPelaRenovacao.toList())
        assertEquals(1, servidor.pedidosPara("/auth/refresh").size)
        conferirLogsSemToken(b)
    }

    @Test fun sairDepoisDaConferenciaComCofreRecusandoNaoDeixaParPendente() {
        val cofre = CofreComGanchos(CofreDeTokensFalso().apply { recusarGravacao = true })
        val b = Bancada(cofre, servidor)
        cofre.naConferencia = { b.auth.logout() }
        rotaComRefresh(cofre)

        esperarErro<APIError.SessaoTrocada> { b.rede.buscarFeatures() }
        // O começo do próximo pedido tenta gravar o pendente: não há nenhum.
        b.rede.tentarGravarParPendente()

        conferirSessaoEncerrada(b)
        assertEquals(0, cofre.base.tentativasDeGravacao.get())
        assertEquals(listOf("refresh-novo"), b.revogadosPelaRenovacao.toList())
        conferirLogsSemToken(b)
    }

    @Test fun sairDeOutraThreadDuranteAGravacaoEsperaEApagaOParNovo() {
        for (recusar in listOf(false, true)) {
            val cofre = CofreComGanchos(CofreDeTokensFalso().apply { recusarGravacao = recusar })
            val b = Bancada(cofre, servidor)
            var saida: Thread? = null
            cofre.naGravacaoDoRefresh = {
                if (saida == null) {
                    // A pessoa toca em "Sair" com a gravação do par em andamento:
                    // a saída espera a região terminar e só então apaga.
                    saida = thread { b.auth.logout() }
                    Thread.sleep(200)
                }
            }
            rotaComRefresh(cofre)

            runCatching { runBlocking { b.rede.buscarFeatures() } }
            saida!!.join(5_000)

            conferirSessaoEncerrada(b)
            // A saída leu o par novo (do cofre ou da memória) e revogou o R2.
            assertEquals("recusar=$recusar", listOf("refresh-novo"), b.revogadosPeloLogout.toList())
            assertTrue(b.revogadosPelaRenovacao.isEmpty())
            conferirLogsSemToken(b)
        }
    }

    @Test fun refreshNormalGravaOParENaoRevogaNada() {
        val cofre = CofreComGanchos()
        val b = Bancada(cofre, servidor)
        rotaComRefresh(cofre)

        assertEquals("ok", runBlocking { b.rede.buscarFeatures() })

        assertEquals(listOf("refresh", "access"), cofre.base.gravacoes.toList())
        assertEquals("refresh-novo", cofre.base.refreshToken)
        assertEquals("token-novo", cofre.base.accessToken)
        assertNull(b.rede.parDeTokensPendente)
        assertTrue(b.revogadosPelaRenovacao.isEmpty())
        assertTrue(b.revogadosPeloLogout.isEmpty())
    }
}
