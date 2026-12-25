package br.com.softspend.app.services

import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.DiaPainel
import br.com.softspend.app.models.LoginRequest
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.RegisterRequest
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `AuthService` com servidor e cofre falsos — os casos de
 * `FalhaDoKeychainLoginTests.swift` §4.7 (entrada fail-closed) e
 * `MensagemErroEntradaTests.swift` do iOS, mais a abertura direta com sessão
 * salva e o logout.
 */
class AuthServiceTest {

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    /** As costuras do construtor: usuário e cofre em memória, servidor e
     *  revogação gravados para o teste conferir. */
    private inner class Bancada {
        val usuario = GuardaUsuarioEmMemoria()
        val cofre = CofreDeTokensFalso(access = null, refresh = null)
        val api = FakeRedefinicaoSenhaAPI()
        val revogadas = mutableListOf<String>()
        val dadosApagados = mutableListOf<String>()
        val notaRecebida = NotaRecebida()
        val consentimento = ConsentimentoEmMemoria()
        val guardaCotacoes = GuardaDeCotacoesEmMemoria()
        /** Limpezas só da conta excluída (outra conta logada). */
        val dadosDaContaApagados = mutableListOf<String>()
        /** O marcador "apagar dados pendente": sobrevive a um novo [servico] (a "próxima abertura"). */
        val exclusoes = ExclusoesPendentesEmMemoria()
        var apagadas = 0
        var descartadas = 0
        var refreshParaRevogar: String? = null
        var entrar: suspend (LoginRequest) -> AuthResponse = { respostaAuth }
        var registrar: suspend (RegisterRequest) -> AuthResponse = { respostaAuth }
        var deletarConta: suspend () -> Unit = {}
        var falharLimpeza = false
        var naRevogacao: () -> Unit = {}
        var apagarResumo: () -> Unit = {}
        /** O relógio monotônico do serviço (o fim do DELETE é lido dele). */
        @Volatile var agora = 0L

        /** O escopo do serviço: `Unconfined` roda a limpeza disparada pelo logout na hora. */
        val pai = SupervisorJob()
        val escopo = CoroutineScope(pai + Dispatchers.Unconfined)

        suspend fun esperarSegundoPlano() = pai.children.toList().joinAll()

        fun servico() = AuthService(
            usuario = usuario,
            tokens = cofre,
            apiDeSessao = api,
            entrarNoServidor = { entrar(it) },
            registrarNoServidor = { registrar(it) },
            deletarContaNoServidor = { deletarConta() },
            apagarDadosLocais = { if (falharLimpeza) throw IllegalStateException("disco") else dadosApagados.add(it) },
            lerRefreshTokenParaRevogar = { refreshParaRevogar },
            descartarTokensEmMemoria = { descartadas++ },
            revogarSessaoNoServidor = { revogadas.add(it); naRevogacao() },
            apagarTokensDoCofre = { apagadas++; cofre.apagarTokens() },
            registrar = {},
            escopo = escopo,
            apagarResumoDoWidget = { apagarResumo() },
            exclusoes = exclusoes,
            apagarDadosDaConta = {
                if (falharLimpeza) throw IllegalStateException("disco") else dadosDaContaApagados.add(it)
            },
            esvaziarNotaRecebida = notaRecebida::esvaziar,
            consentimento = consentimento,
            apagarCotacoes = guardaCotacoes::apagarTudo,
            relogio = { agora },
        )
    }

    private fun bancada() = Bancada()

    // MARK: Entrada

    @Test fun loginCertoEntra() = runBlocking {
        val b = bancada()
        val auth = b.servico()

        auth.login("u1@x.com", "senha")

        assertTrue(auth.autenticado)
        assertEquals("u1@x.com", auth.usuarioAtual?.email)
        // O par grava antes de marcar como logado — refresh primeiro (§1.2).
        assertEquals(listOf("refresh", "access"), b.cofre.gravacoes)
        assertEquals("refresh-teste", b.cofre.refreshToken)
        assertEquals("access-teste", b.cofre.accessToken)
        // O usuário (sem tokens) ficou salvo para a abertura direta.
        assertEquals(UserDTO("u1", "Teste", "u1", "u1@x.com"), b.usuario.salvo)
        assertNull(auth.mensagemDeErro)
    }

    @Test fun loginComGravacaoRecusadaFechaOAcesso() = runBlocking {
        val b = bancada()
        b.cofre.recusarGravacao = true
        val auth = b.servico()

        auth.login("u1@x.com", "senha")

        // Fail-closed (§1.2): não entra, `user_data` não é gravado, o que foi
        // gravado sai e a sessão nova é revogada em segundo plano.
        assertFalse(auth.autenticado)
        assertNull(auth.usuarioAtual)
        assertNull(b.usuario.salvo)
        assertEquals(1, b.apagadas)
        assertEquals(listOf("refresh-teste"), b.revogadas)
        assertEquals(AuthService.MENSAGEM_SE_NAO_GRAVAR_LOGIN, auth.mensagemDeErro)
    }

    @Test fun cadastroComGravacaoRecusadaFechaOAcessoComMensagemPropria() = runBlocking {
        val b = bancada()
        b.cofre.recusarGravacao = true
        val auth = b.servico()

        auth.register("Teste", "u1", "u1@x.com", "senha")

        assertFalse(auth.autenticado)
        assertNull(auth.usuarioAtual)
        assertNull(b.usuario.salvo)
        assertEquals(1, b.apagadas)
        assertEquals(listOf("refresh-teste"), b.revogadas)
        assertEquals(AuthService.MENSAGEM_SE_NAO_GRAVAR_CADASTRO, auth.mensagemDeErro)
    }

    @Test fun loginSemRedeMostraFraseDeConexao() = runBlocking {
        val b = bancada()
        b.entrar = { throw UnknownHostException("sem dns") }
        val auth = b.servico()

        auth.login("u1@x.com", "senha")

        assertFalse(auth.autenticado)
        assertEquals(AuthService.SEM_CONEXAO, auth.mensagemDeErro)
    }

    @Test fun mesmoErroDeLoginDuasVezesSobeOTentativasComErro() = runBlocking {
        val b = bancada()
        b.entrar = { throw UnknownHostException("sem dns") }
        val auth = b.servico()

        auth.login("u1@x.com", "senha")
        assertEquals(1, auth.tentativasComErro)

        auth.login("u1@x.com", "outra senha")

        assertEquals(2, auth.tentativasComErro)
        assertEquals(AuthService.SEM_CONEXAO, auth.mensagemDeErro)
    }

    @Test fun mesmoErroDeCadastroDuasVezesSobeOTentativasComErro() = runBlocking {
        val b = bancada()
        b.registrar = { throw UnknownHostException("sem dns") }
        val auth = b.servico()

        auth.register("Teste", "u1", "u1@x.com", "senha")
        assertEquals(1, auth.tentativasComErro)

        auth.register("Teste", "u1", "u1@x.com", "senha")

        assertEquals(2, auth.tentativasComErro)
        assertEquals(AuthService.SEM_CONEXAO, auth.mensagemDeErro)
    }

    @Test fun cancelamentoNoMeioDoLoginNaoViraMensagemDeErro() = runBlocking {
        val b = bancada()
        b.entrar = { awaitCancellation() }   // o pedido trava como uma rede lenta
        val auth = b.servico()

        val trabalho = launch { auth.login("u1@x.com", "senha") }
        yield()                            // deixa o login chegar ao "servidor"
        trabalho.cancelAndJoin()           // a tela morreu no meio do pedido

        // O cancelamento não é erro de formulário: nada de mensagem na tela.
        assertNull(auth.mensagemDeErro)
        assertFalse(auth.carregando)
        assertFalse(auth.autenticado)
    }

    @Test fun cancelamentoNoMeioDoCadastroNaoViraMensagemDeErro() = runBlocking {
        val b = bancada()
        b.registrar = { awaitCancellation() }
        val auth = b.servico()

        val trabalho = launch { auth.register("Teste", "u1", "u1@x.com", "senha") }
        yield()
        trabalho.cancelAndJoin()

        assertNull(auth.mensagemDeErro)
        assertFalse(auth.emailJaCadastrado)
        assertFalse(auth.carregando)
        assertFalse(auth.autenticado)
    }

    @Test fun cadastroComEmailJaUsadoLigaAMarca() = runBlocking {
        val b = bancada()
        b.registrar = {
            throw APIError.ServerError(
                mensagem = APIError.CODIGO_EMAIL_JA_CADASTRADO,
                requestId = "r",
                statusCode = 409,
            )
        }
        val auth = b.servico()

        auth.register("Teste", "u1", "u1@x.com", "senha")

        assertFalse(auth.autenticado)
        assertTrue(auth.emailJaCadastrado)
        assertEquals(AuthService.MENSAGEM_EMAIL_JA_CADASTRADO, auth.mensagemDeErro)

        // Limpar o erro desliga a marca junto (o `didSet` do iOS).
        auth.limparErro()
        assertFalse(auth.emailJaCadastrado)
        assertNull(auth.mensagemDeErro)
    }

    // MARK: Abertura

    @Test fun aoAbrirComSessaoSalvaEntraDireto() {
        val b = bancada()
        b.cofre.accessToken = "access-velho"
        b.cofre.refreshToken = "refresh-velho"
        b.usuario.salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")

        val auth = b.servico()

        assertTrue(auth.autenticado)
        assertEquals("u1", auth.usuarioAtual?.id)
    }

    @Test fun tokenSemUsuarioSalvoNaoEntra() {
        val b = bancada()
        b.cofre.accessToken = "access-velho"

        val auth = b.servico()

        assertFalse(auth.autenticado)
        assertNull(auth.usuarioAtual)
    }

    // MARK: Saída

    @Test fun logoutRevogaORefreshELimpaASessao() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.refreshParaRevogar = "refresh-teste"

        auth.logout()

        assertFalse(auth.autenticado)
        assertNull(auth.usuarioAtual)
        assertNull(b.usuario.salvo)
        assertEquals(1, b.descartadas)
        assertEquals(1, b.apagadas)
        assertEquals(listOf("refresh-teste"), b.revogadas)
    }

    @Test fun logoutSemRevogarNaoChamaOServidor() {
        val b = bancada()
        b.refreshParaRevogar = "refresh-teste"
        val auth = b.servico()

        auth.logout(revogandoNoServidor = false)

        assertTrue(b.revogadas.isEmpty())
        assertFalse(auth.autenticado)
    }

    /** O aceite da leitura por IA é da conta que saiu, nunca do aparelho. */
    @Test fun logoutZeraOConsentimentoDaLeitura() {
        val b = bancada()
        b.consentimento.leituraAutomatica = true
        b.consentimento.avisoFatura = true
        val auth = b.servico()

        auth.logout()

        assertNull(b.consentimento.leituraAutomatica)
        assertFalse(b.consentimento.avisoFatura)
    }

    /** A última cotação usada é da conta que saiu, nunca do aparelho. */
    @Test fun logoutApagaAsUltimasCotacoes() {
        val b = bancada()
        GastoEmMoeda.gravarUltimaCotacao(BigDecimal("6.21"), moeda = "EUR", guarda = b.guardaCotacoes)
        GastoEmMoeda.gravarUltimaCotacao(BigDecimal("5.4321"), moeda = "USD", guarda = b.guardaCotacoes)
        val auth = b.servico()

        auth.logout()

        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = b.guardaCotacoes))
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "USD", guarda = b.guardaCotacoes))
    }

    /** Regra 8 do compartilhamento: sair da conta apaga a nota que ainda esperava. */
    @Test fun logoutEsvaziaANotaRecebida() {
        val b = bancada()
        b.notaRecebida.guardar(NotaFiscal.Arquivo.Pdf(byteArrayOf(1)))
        val auth = b.servico()

        auth.logout()

        assertNull(b.notaRecebida.tomar())
    }

    @Test fun sairLimpaCofreEUsuarioAntesDeChamarOServidor() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.refreshParaRevogar = "refresh-teste"

        // A limpeza local é síncrona (sair não depende de rede): quando a
        // revogação em segundo plano é chamada, cofre e usuário já saíram.
        b.naRevogacao = {
            assertNull(b.cofre.accessToken)
            assertNull(b.cofre.refreshToken)
            assertNull(b.usuario.salvo)
            assertFalse(auth.autenticado)
        }
        auth.logout()

        assertEquals(listOf("refresh-teste"), b.revogadas)
    }

    /**
     * D5 de docs/paridade-android.md: sair apaga o resumo do widget — o valor
     * das viagens não fica na tela inicial — antes de revogar a sessão, e
     * depois de a sessão já estar sem usuário.
     */
    @Test fun sairApagaOResumo() = runBlocking {
        val b = bancada()
        val pasta = Files.createTempDirectory("painel").toFile()
        try {
            val arquivo = File(pasta, PainelHoje.NOME_ARQUIVO)
            val painel = PainelHoje(
                userId = "u1", cicloId = UUID.randomUUID(), cidade = "Cuiabá, MT", diaria = BigDecimal("180"),
                dias = listOf(DiaPainel(LocalDate.of(2026, 7, 11), BigDecimal("96"))),
            )
            assertTrue(PainelHoje.gravar(painel, arquivo))
            val auth = b.servico()
            auth.login("u1@x.com", "senha")
            b.refreshParaRevogar = "refresh-teste"
            var autenticadoNaLimpeza: Boolean? = null
            b.apagarResumo = {
                autenticadoNaLimpeza = auth.autenticado
                PainelHoje.apagar(arquivo)
            }
            b.naRevogacao = { assertFalse(arquivo.exists()) }

            auth.logout()

            assertFalse(arquivo.exists())
            assertEquals(false, autenticadoNaLimpeza)
            assertEquals(listOf("refresh-teste"), b.revogadas)
        } finally {
            pasta.deleteRecursively()
        }
    }

    /** O resumo que não sai fica no log; a saída e a revogação acontecem do mesmo jeito. */
    @Test fun falhaAoApagarOResumoNaoImpedeASaida() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.refreshParaRevogar = "refresh-teste"
        b.apagarResumo = { throw IOException("O resumo do widget não saiu.") }

        auth.logout()

        assertFalse(auth.autenticado)
        assertNull(b.usuario.salvo)
        assertEquals(listOf("refresh-teste"), b.revogadas)
    }

    @Test fun sairSemRefreshLegivelNaoChamaOServidor() {
        val b = bancada()
        // Sem refresh legível (cofre vazio ou ilegível): a limpeza sai e o
        // servidor nem é chamado — nada a revogar.
        val auth = b.servico()

        auth.logout()

        assertTrue(b.revogadas.isEmpty())
        assertFalse(auth.autenticado)
        assertEquals(1, b.apagadas)
    }

    // MARK: Apagar conta

    @Test fun apagarContaCom500NaoApagaNadaLocalEMostraAMensagem() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.deletarConta = {
            throw APIError.ServerError("Não foi possível excluir a conta agora.", "req-1", 500)
        }

        auth.deleteAccount()

        // Falhou no servidor: nada local sai e a sessão continua.
        assertTrue(auth.autenticado)
        assertEquals("u1", auth.usuarioAtual?.id)
        assertTrue(b.dadosApagados.isEmpty())
        assertEquals("refresh-teste", b.cofre.refreshToken)
        assertEquals("access-teste", b.cofre.accessToken)
        assertEquals(UserDTO("u1", "Teste", "u1", "u1@x.com"), b.usuario.salvo)
        assertTrue(b.revogadas.isEmpty())
        assertEquals("Não foi possível excluir a conta agora.", auth.mensagemDeErro)
        assertFalse(auth.carregando)
    }

    @Test fun apagarContaCom204ApagaTudoESaiSemRevogar() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.refreshParaRevogar = "refresh-teste"
        GastoEmMoeda.gravarUltimaCotacao(BigDecimal("6.21"), moeda = "EUR", guarda = b.guardaCotacoes)

        auth.deleteAccount()

        // DELETE certo: o ponto único apaga os dados locais da conta e a
        // sessão sai SEM revogar (a conta e os refresh tokens já saíram do
        // backend — nada de /auth/logout).
        assertEquals(listOf("u1"), b.dadosApagados)
        assertFalse(auth.autenticado)
        assertNull(auth.usuarioAtual)
        assertNull(b.usuario.salvo)
        assertNull(b.cofre.accessToken)
        assertNull(b.cofre.refreshToken)
        assertNull(GastoEmMoeda.ultimaCotacao(moeda = "EUR", guarda = b.guardaCotacoes))
        assertEquals(1, b.apagadas)
        assertEquals(1, b.descartadas)
        assertTrue(b.revogadas.isEmpty())
        assertNull(auth.mensagemDeErro)
        assertFalse(auth.carregando)
    }

    @Test fun apagarContaSemRedeMostraFraseGenerica() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.deletarConta = { throw UnknownHostException("sem dns") }

        auth.deleteAccount()

        assertTrue(auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())
        assertEquals(AuthService.MENSAGEM_SE_NAO_APAGAR_CONTA, auth.mensagemDeErro)
    }

    @Test fun apagarContaComLimpezaFalhandoSaiEDeixaOPendente() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        // A limpeza falha (banco ocupado pelo sync, nota travada): a conta já
        // não existe no servidor e a saída acontece do mesmo jeito — mas o
        // marcador fica para a próxima abertura terminar.
        b.falharLimpeza = true

        auth.deleteAccount()

        assertFalse(auth.autenticado)
        assertTrue(b.revogadas.isEmpty())
        assertNull(auth.mensagemDeErro)
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), b.exclusoes.ler())
    }

    @Test fun falhaNaLimpezaDeixaOPendenteEAProximaAberturaConclui() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.falharLimpeza = true
        auth.deleteAccount()
        // Outra tentativa no mesmo processo também falha: o marcador continua.
        assertFalse(auth.concluirExclusoesPendentes())
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), b.exclusoes.ler())

        // Próxima abertura: o serviço novo lê o marcador e termina a limpeza.
        b.falharLimpeza = false
        val reaberto = b.servico()
        assertTrue(reaberto.concluirExclusoesPendentes())

        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.exclusoes.ler().isEmpty())
        assertFalse(reaberto.autenticado)
        // Concluída, a retomada seguinte não apaga nada de novo (idempotente).
        assertTrue(reaberto.concluirExclusoesPendentes())
        assertEquals(listOf("u1"), b.dadosApagados)
    }

    @Test fun oPendenteEGravadoAntesDoDelete() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        var noDelete: List<ExclusaoPendente>? = null
        b.deletarConta = { noDelete = b.exclusoes.ler() }

        auth.deleteAccount()

        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), noDelete)
        // DELETE certo e limpeza concluída: o marcador sai.
        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.exclusoes.ler().isEmpty())
    }

    @Test fun semGravarOPendenteODeleteNaoSai() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.exclusoes.recusarGravacao = true
        var deletes = 0
        b.deletarConta = { deletes++ }

        auth.deleteAccount()

        // Sem o marcador, uma limpeza que falhasse ficaria sem ninguém para
        // terminar: a conta nem é excluída no servidor.
        assertEquals(0, deletes)
        assertTrue(auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())
        assertEquals(AuthService.MENSAGEM_SE_NAO_APAGAR_CONTA, auth.mensagemDeErro)
    }

    @Test fun recusaClaraDoServidorTiraOPendente() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.deletarConta = { throw APIError.ServerError("Muitas tentativas.", "r", 429) }

        auth.deleteAccount()

        // O servidor respondeu que não apagou: nada local sai, a sessão
        // continua e o marcador não fica valendo para uma saída futura.
        assertTrue(auth.autenticado)
        assertTrue(b.exclusoes.ler().isEmpty())
        auth.logout()
        b.esperarSegundoPlano()
        assertTrue(b.dadosApagados.isEmpty())
    }

    @Test fun respostaPerdidaDoDeleteSeguidaDe401ApagaTudo() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        // O servidor aplicou o DELETE, mas a resposta se perdeu no caminho.
        b.deletarConta = { throw SocketTimeoutException("timeout") }

        auth.deleteAccount()

        // Não se sabe se a conta saiu: a sessão continua e nada é apagado ainda.
        assertTrue(auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), b.exclusoes.ler())
        // A abertura com a pessoa ainda logada espera o servidor dizer.
        assertFalse(auth.concluirExclusoesPendentes())
        assertTrue(b.dadosApagados.isEmpty())

        // O próximo pedido dá 401 e o refresh é recusado (a conta não existe):
        // o `NetworkManager` chama o logout sem revogar — e ele apaga tudo.
        auth.logout(revogandoNoServidor = false)
        b.esperarSegundoPlano()

        assertFalse(auth.autenticado)
        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.exclusoes.ler().isEmpty())
    }

    @Test fun renovacaoSoTiraOMarcadorSeComecouDepoisDoFimDoDelete() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        var marcadorDuranteODelete: List<ExclusaoPendente>? = null
        b.deletarConta = {
            b.agora = 10
            // Renovação com o DELETE ainda fora: não vale, nem começando depois dele.
            auth.renovacaoConfirmouConta(iniciadoEm = 10)
            marcadorDuranteODelete = b.exclusoes.ler()
            b.agora = 20
            throw SocketTimeoutException("timeout")
        }

        auth.deleteAccount()
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), marcadorDuranteODelete)
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), b.exclusoes.ler())

        // Começou antes do fim do DELETE (ou no mesmo instante): cruzou com ele.
        auth.renovacaoConfirmouConta(iniciadoEm = 15)
        auth.renovacaoConfirmouConta(iniciadoEm = 20)
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = false)), b.exclusoes.ler())

        // Começou depois: a conta existe, o marcador sai e o "Sair" não apaga nada.
        auth.renovacaoConfirmouConta(iniciadoEm = 21)
        assertTrue(b.exclusoes.ler().isEmpty())
        auth.logout()
        b.esperarSegundoPlano()
        assertTrue(b.dadosApagados.isEmpty())
    }

    @Test fun renovacaoNaoTiraMarcadorConfirmadoNemDeOutraConta() = runBlocking {
        val b = bancada()
        val auth = b.servico()
        auth.login("u1@x.com", "senha")
        b.exclusoes.marcar("u1", confirmada = true)
        b.exclusoes.marcar("u2", confirmada = false)

        auth.renovacaoConfirmouConta(iniciadoEm = 1)

        assertEquals(
            listOf(ExclusaoPendente("u1", confirmada = true), ExclusaoPendente("u2", confirmada = false)),
            b.exclusoes.ler(),
        )
    }

    @Test fun exclusaoConfirmadaComOProcessoMortoAntesDeSairConcluiNaAbertura() = runBlocking {
        val b = bancada()
        // O DELETE deu 204 e o processo morreu antes da saída: a sessão
        // continua salva, mas a conta não existe mais.
        b.cofre.accessToken = "access-teste"
        b.cofre.refreshToken = "refresh-teste"
        b.usuario.salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        b.exclusoes.marcar("u1", confirmada = true)
        b.consentimento.leituraAutomatica = true
        b.consentimento.avisoFatura = true
        val auth = b.servico()
        assertTrue(auth.autenticado)

        assertTrue(auth.concluirExclusoesPendentes())

        assertFalse(auth.autenticado)
        assertNull(b.consentimento.leituraAutomatica)
        assertFalse(b.consentimento.avisoFatura)
        assertNull(b.usuario.salvo)
        assertNull(b.cofre.accessToken)
        assertTrue(b.revogadas.isEmpty())
        assertEquals(listOf("u1"), b.dadosApagados)
        assertTrue(b.exclusoes.ler().isEmpty())
    }

    @Test fun comOutraContaLogadaApagaSoOsDadosDaContaExcluida() = runBlocking {
        val b = bancada()
        b.exclusoes.marcar("u0", confirmada = true)
        val auth = b.servico()
        auth.login("u1@x.com", "senha")

        assertTrue(auth.concluirExclusoesPendentes())

        // A conta nova continua logada: o cofre e as preferências dela ficam.
        assertTrue(auth.autenticado)
        assertEquals("access-teste", b.cofre.accessToken)
        assertEquals(listOf("u0"), b.dadosDaContaApagados)
        assertTrue(b.dadosApagados.isEmpty())
        assertTrue(b.exclusoes.ler().isEmpty())
    }

    @Test fun apagarContaSemUsuarioAtualUsaOUserData() = runBlocking {
        val b = bancada()
        // `user_data` salvo sem sessão aberta (o app acordou por ação
        // externa): o userId da limpeza vem dele.
        b.usuario.salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        val auth = b.servico()

        auth.deleteAccount()

        assertEquals(listOf("u1"), b.dadosApagados)
    }

    @Test fun logoutPorLoginIlegivelDeixaAMensagemNaTelaDeEntrada() {
        val b = bancada()
        b.consentimento.leituraAutomatica = true
        b.consentimento.avisoFatura = true
        val auth = b.servico()

        auth.logoutPorLoginIlegivel()

        assertFalse(auth.autenticado)
        assertNull(b.consentimento.leituraAutomatica)
        assertFalse(b.consentimento.avisoFatura)
        assertEquals(APIError.LoginIlegivel().message, auth.mensagemDeErro)
        assertTrue(auth.mensagemDeErro!!.contains("celular"))
    }

    // MARK: mensagemDeErroDeEntrada (MensagemErroEntradaTests.swift do iOS)

    @Test fun erroDeRedeViraFraseDeConexao() {
        assertEquals(AuthService.SEM_CONEXAO, AuthService.mensagemDeErroDeEntrada(UnknownHostException()))
        assertEquals(AuthService.SEM_CONEXAO, AuthService.mensagemDeErroDeEntrada(SocketTimeoutException()))
        assertEquals(AuthService.SEM_CONEXAO, AuthService.mensagemDeErroDeEntrada(SocketException()))
        assertEquals(AuthService.SEM_CONEXAO, AuthService.mensagemDeErroDeEntrada(SSLException("handshake")))
        assertEquals(AuthService.SEM_CONEXAO, AuthService.mensagemDeErroDeEntrada(SSLHandshakeException("x")))
    }

    @Test fun apiErrorDevolveAMensagemDele() {
        val erro = APIError.ServerError("E-mail ou senha incorretos.", "x", 401)
        assertEquals("E-mail ou senha incorretos.", AuthService.mensagemDeErroDeEntrada(erro))
    }

    @Test fun erroQualquerViraFraseGenerica() {
        assertEquals(AuthService.ERRO_INESPERADO, AuthService.mensagemDeErroDeEntrada(IllegalStateException("x")))
    }
}
