package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.models.contar
import br.com.softspend.app.models.semearViagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensNoCofre
import br.com.softspend.app.network.CofreEmMemoria
import br.com.softspend.app.network.NetworkManager
import br.com.softspend.app.network.ServidorDeTeste
import br.com.softspend.app.network.buscarFeatures
import br.com.softspend.app.network.esperarErro
import br.com.softspend.app.network.jsonAuth
import br.com.softspend.app.network.jwt
import br.com.softspend.app.network.resposta
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A exclusão de conta de ponta a ponta (docs/exclusao-de-conta.md):
 * `AuthService` + `NetworkManager` contra um servidor de mentira, com a
 * limpeza de verdade ([ApagarDadosLocais]) sobre banco, arquivos, preferências
 * e cofre. Confere que nada da conta excluída sobra no aparelho — e que o
 * que é da outra conta fica.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExclusaoDeContaTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco = bancoEmMemoria(contexto)
    private val servidor = ServidorDeTeste()
    private val cofre = CofreEmMemoria()
    private val tokens = CofreDeTokensNoCofre(cofre)
    private val usuario = UsuarioSalvo(contexto)
    private val arquivoDoMarcador = File(contexto.noBackupFilesDir, ExclusoesPendentesNoArquivo.NOME_ARQUIVO)
    private val exclusoes = ExclusoesPendentesNoArquivo(arquivoDoMarcador)
    private val notas = NotasCifradas(
        contexto.noBackupFilesDir, ComprovanteCrypto(ArmazemDeChaveEmMemoria(), registrar = {}), registrar = {},
    )
    private val arquivoDaFila = File(contexto.noBackupFilesDir, ComprasAguardandoViagem.NOME_ARQUIVO)
    private val pai = SupervisorJob()

    /** A conta ainda existe no servidor? O DELETE que chega a apaga. */
    @Volatile private var contaExiste = true

    /** A abertura do banco da limpeza; o teste troca para simular o banco ocupado. */
    private var abrirBanco: suspend () -> BancoLocal.Abertura = { BancoLocal.Abertura(banco, false, null) }

    @After fun fechar() {
        servidor.close()
        banco.close()
    }

    private fun clienteRapido() = OkHttpClient.Builder().callTimeout(1, TimeUnit.SECONDS).build()

    /** Monta o serviço como o `doAparelho`, com o servidor e o banco do teste. */
    /** A rede do último [servico] montado (o teste faz o "próximo pedido" por ela). */
    private lateinit var rede: NetworkManager

    private fun servico(cliente: OkHttpClient = clienteRapido()): AuthService {
        lateinit var auth: AuthService
        val rede = NetworkManager(
            tokens = tokens,
            aoDeslogar = { auth.logout(revogandoNoServidor = false) },
            aoDeslogarPorLoginIlegivel = { auth.logoutPorLoginIlegivel() },
            aoRenovar = { iniciadoEm -> auth.renovacaoConfirmouConta(iniciadoEm) },
            baseUrl = servidor.url,
            cliente = cliente,
            clienteUpload = clienteRapido(),
            dormir = {},
            registrar = {},
        )
        auth = AuthService(
            usuario = usuario,
            tokens = tokens,
            apiDeSessao = rede,
            entrarNoServidor = { rede.login(it) },
            registrarNoServidor = { rede.register(it) },
            deletarContaNoServidor = { rede.deleteAccount() },
            apagarDadosLocais = { userId -> ApagarDadosLocais.apagar(userId, contexto, cofre) { abrirBanco() } },
            apagarDadosDaConta = { userId ->
                ApagarDadosLocais.apagar(userId, contexto, cofre, somenteDaConta = true) { abrirBanco() }
            },
            lerRefreshTokenParaRevogar = { rede.buscarRefreshToken().token },
            descartarTokensEmMemoria = { rede.descartarParDeTokensPendente() },
            revogarSessaoNoServidor = {},
            registrar = {},
            escopo = CoroutineScope(pai + Dispatchers.Default),
            exclusoes = exclusoes,
            comTravaDosTokens = { bloco -> rede.comTravaDosTokens(bloco) },
        )
        this.rede = rede
        return auth
    }

    private suspend fun esperarSegundoPlano() = pai.children.toList().joinAll()

    /** A conta u1 logada, com viagem no banco, nota cifrada e compra na fila; u2 com dados próprios. */
    private suspend fun prepararAparelho() {
        tokens.gravarRefreshToken("refresh-u1")
        tokens.gravarAccessToken(jwt("u1", "a"))
        usuario.gravar(UserDTO("u1", "Ana", "ana", "ana@x.com"))
        contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE).edit().putBoolean("x", true).commit()
        banco.semearViagem("u1")
        banco.semearViagem("u2")
        notas.gravar("u1", byteArrayOf(1, 2, 3))
        notas.gravar("u2", byteArrayOf(4))
        val fila = ComprasAguardandoViagem(arquivoDaFila)
        fila.adicionar(compra("u1"))
        fila.adicionar(compra("u2"))
        // O servidor: DELETE apaga a conta (e a resposta se perde); sem conta,
        // todo pedido autenticado e o refresh dão 401.
        servidor.rota = { pedido ->
            val caminho = pedido.path.orEmpty()
            when {
                caminho.startsWith("/auth/conta") -> {
                    contaExiste = false
                    resposta(204).setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
                caminho.startsWith("/auth/refresh") ->
                    resposta(401, """{"error":"Refresh token invalido ou expirado","request_id":"r"}""")
                contaExiste -> resposta(200, "{}")
                else -> resposta(401, """{"error":"Não autenticado","request_id":"r"}""")
            }
        }
    }

    /** Nada da conta u1 sobrou; o que é da u2 ficou. */
    private suspend fun conferirQueNadaDaContaSobrou() {
        assertEquals(emptyList<Any>(), banco.cicloDao().listar("u1"))
        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("gasto"))
        assertFalse(notas.pasta("u1").exists())
        assertTrue(notas.pasta("u2").exists())
        val fila = ComprasAguardandoViagem(arquivoDaFila)
        assertTrue(fila.ler("u1").isEmpty())
        assertEquals(1, fila.ler("u2").size)
        assertEquals(emptyList<String>(), cofre.nomes())
        assertNull(usuario.ler())
        assertTrue(contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE).all.isEmpty())
        // O marcador só sai quando tudo saiu.
        assertFalse(arquivoDoMarcador.exists())
    }

    @Test fun respostaPerdidaDoDeleteSeguidaDe401DeContaInexistenteApagaTudo() = runBlocking {
        prepararAparelho()
        val auth = servico()
        assertTrue(auth.autenticado)

        auth.deleteAccount()

        // A resposta do DELETE se perdeu: a tela mostra o erro, a sessão segue
        // e os dados continuam (a conta pode existir) — com o marcador gravado.
        assertFalse(contaExiste)
        assertTrue(auth.autenticado)
        assertEquals(AuthService.MENSAGEM_SE_NAO_APAGAR_CONTA, auth.mensagemDeErro)
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), exclusoes.ler())
        assertEquals(1, banco.cicloDao().listar("u1").size)

        // O próximo pedido dá 401 e o refresh é recusado: a conta não existe.
        esperarErro<APIError.Authentication> { rede.buscarFeatures() }
        esperarSegundoPlano()

        assertFalse(auth.autenticado)
        conferirQueNadaDaContaSobrou()
    }

    @Test fun bancoOcupadoDeixaOPendenteEAProximaAberturaConclui() = runBlocking {
        prepararAparelho()
        servidor.rota = { resposta(204) }
        abrirBanco = { throw IllegalStateException("database is locked") }
        val auth = servico()

        auth.deleteAccount()

        // A conta saiu do servidor e a sessão também; o banco não abriu, então
        // as viagens ficaram — e o marcador também.
        assertFalse(auth.autenticado)
        assertNull(auth.mensagemDeErro)
        assertEquals(1, banco.cicloDao().listar("u1").size)
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), exclusoes.ler())

        // Próxima abertura, banco livre: a retomada conclui.
        abrirBanco = { BancoLocal.Abertura(banco, false, null) }
        val reaberto = servico()
        reaberto.retomarExclusoesPendentes().join()

        conferirQueNadaDaContaSobrou()
    }

    @Test fun retomadaComOutraContaLogadaNaoTocaNaSessaoDela() = runBlocking {
        prepararAparelho()
        servidor.rota = { resposta(204) }
        abrirBanco = { throw IllegalStateException("database is locked") }
        servico().deleteAccount()
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), exclusoes.ler())

        // A u2 entrou antes da próxima abertura.
        tokens.gravarRefreshToken("refresh-u2")
        tokens.gravarAccessToken(jwt("u2", "a"))
        usuario.gravar(UserDTO("u2", "Bia", "bia", "bia@x.com"))
        abrirBanco = { BancoLocal.Abertura(banco, false, null) }
        val reaberto = servico()
        reaberto.retomarExclusoesPendentes().join()

        // Os dados da u1 saíram; a sessão, o cofre e os dados da u2 ficaram.
        assertTrue(reaberto.autenticado)
        assertEquals("u2", usuario.ler()?.id)
        assertEquals(2, cofre.nomes().size)
        assertEquals(emptyList<Any>(), banco.cicloDao().listar("u1"))
        assertEquals(1, banco.cicloDao().listar("u2").size)
        assertFalse(notas.pasta("u1").exists())
        assertTrue(ComprasAguardandoViagem(arquivoDaFila).ler("u1").isEmpty())
        assertFalse(arquivoDoMarcador.exists())
    }

    /**
     * O DELETE NÃO chega (a conta continua existindo) e a resposta se perde; o
     * access token "a" venceu: o pedido com ele dá 401 e o refresh renova
     * (2xx), antes passando por [antesDoRefresh].
     */
    private fun contaContinuaExistindo(antesDoRefresh: () -> Unit = {}) {
        val vencido = "Bearer ${jwt("u1", "a")}"
        servidor.rota = { pedido ->
            val caminho = pedido.path.orEmpty()
            when {
                caminho.startsWith("/auth/conta") -> resposta(204).setSocketPolicy(SocketPolicy.NO_RESPONSE)
                caminho.startsWith("/auth/refresh") -> {
                    antesDoRefresh()
                    resposta(200, jsonAuth(access = jwt("u1", "b"), refresh = "refresh-u1-b"))
                }
                pedido.getHeader("Authorization") == vencido -> resposta(401, """{"error":"Token expirado","request_id":"r"}""")
                else -> resposta(200, "{}")
            }
        }
    }

    /** Os dados da u1 (inclusive os gastos ainda não enviados) continuam no aparelho. */
    private suspend fun conferirQueOsDadosDaContaFicaram() {
        assertEquals(1, banco.cicloDao().listar("u1").size)
        assertEquals(2, banco.contar("gasto"))
        assertTrue(notas.pasta("u1").exists())
        assertEquals(1, ComprasAguardandoViagem(arquivoDaFila).ler("u1").size)
    }

    @Test fun respostaPerdidaERefresh2xxDepoisTiraOMarcadorEOSairNaoApaga() = runBlocking {
        prepararAparelho()
        contaContinuaExistindo()
        val auth = servico()

        auth.deleteAccount()
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), exclusoes.ler())

        // Semanas depois: o access venceu, o refresh 2xx prova que a conta existe.
        assertEquals("{}", rede.buscarFeatures())
        assertTrue(exclusoes.ler().isEmpty())
        assertFalse(arquivoDoMarcador.exists())

        // O "Sair" seguinte não apaga nada.
        auth.logout()
        esperarSegundoPlano()
        assertFalse(auth.autenticado)
        conferirQueOsDadosDaContaFicaram()
    }

    @Test fun refresh2xxQueComecouAntesDoFimDoDeleteNaoTiraOMarcador() = runBlocking {
        prepararAparelho()
        val refreshChegou = CountDownLatch(1)
        val liberarRefresh = CountDownLatch(1)
        contaContinuaExistindo(antesDoRefresh = {
            refreshChegou.countDown()
            liberarRefresh.await(10, TimeUnit.SECONDS)
        })
        // O cliente comum espera o refresh preso; o DELETE (upload) desiste em 1 s.
        val auth = servico(cliente = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build())

        // O refresh sai antes do DELETE e só volta (2xx) depois do fim dele.
        val pedido = async(Dispatchers.IO) { rede.buscarFeatures() }
        assertTrue(refreshChegou.await(10, TimeUnit.SECONDS))
        auth.deleteAccount()
        liberarRefresh.countDown()
        assertEquals("{}", pedido.await())

        // Cruzou com o DELETE: não prova nada, o marcador fica.
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), exclusoes.ler())
    }

    @Test fun marcadorConfirmadoNaoSaiComRefresh2xx() = runBlocking {
        prepararAparelho()
        contaContinuaExistindo()
        exclusoes.marcar("u1", confirmada = true)
        servico()

        assertEquals("{}", rede.buscarFeatures())

        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), exclusoes.ler())
    }

    private fun compra(userId: String) = CompraAguardandoViagem(
        id = UUID.randomUUID(),
        userId = userId,
        valor = BigDecimal("43.10"),
        estabelecimento = "Spoleto",
        cartao = null,
        categoria = Categoria.ALIMENTACAO,
        recebidaEm = Instant.parse("2026-11-14T14:32:00Z"),
    )
}
