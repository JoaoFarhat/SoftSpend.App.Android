package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AgendadorFalso
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.GuardaLembreteEmMemoria
import br.com.softspend.app.services.LembreteFimDoDiaApp
import br.com.softspend.app.services.BancadaDeAvisos
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioEmMemoria
import br.com.softspend.app.services.ResultadoBiometria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.PermissaoFalsa
import br.com.softspend.app.services.TemaEmMemoria
import br.com.softspend.app.tema.PreferenciaTema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Perfil e ajustes (docs/telas-android.md §9.8 e as correções da revisão da
 * 2c, §7.8): excluir conta sobrevive à destruição do ViewModel (escopo do
 * `AuthService`); "Sair" desligado enquanto `carregando`; trocar o tema grava
 * e vale na hora; sair apaga os relatórios exportados.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PerfilViewModelTest {

    private val scheduler = TestCoroutineScheduler()

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))
    @After fun limpar() = Dispatchers.resetMain()

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private inner class Bancada {
        val cofre = CofreDeTokensFalso(access = null, refresh = null)
        val revogadas = mutableListOf<String>()
        val dadosApagados = mutableListOf<String>()
        var exclusoes = 0
        var relatoriosApagados = 0
        var notificacoesCanceladas = 0
        var deletarConta: suspend () -> Unit = {}
        val tema = TemaEmMemoria()
        val avisos = BancadaDeAvisos(
            CoroutineScope(StandardTestDispatcher(scheduler)),
            permissao = PermissaoFalsa(permitidaAgora = true),
        )

        val auth = AuthService(
            usuario = GuardaUsuarioEmMemoria(),
            tokens = cofre,
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { respostaAuth },
            registrarNoServidor = { respostaAuth },
            deletarContaNoServidor = { exclusoes++; deletarConta() },
            apagarDadosLocais = { dadosApagados.add(it) },
            lerRefreshTokenParaRevogar = { cofre.refreshToken },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = { revogadas.add(it) },
            exclusoes = br.com.softspend.app.services.ExclusoesPendentesEmMemoria(),
            registrar = {},
            // O escopo do serviço: o mesmo relógio do teste, mas não o da tela.
            escopo = CoroutineScope(StandardTestDispatcher(scheduler)),
            apagarRelatorios = { relatoriosApagados++ },
            cancelarNotificacoes = { notificacoesCanceladas++ },
        ).also { runBlocking { it.login("u1@x.com", "senha") } }

        /** O ViewModel dentro de um `ViewModelStore`, como a entrada da pilha de navegação. */
        val store = ViewModelStore()
        val vm: PerfilViewModel = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = PerfilViewModel(auth, tema, avisos = avisos.avisos) as T
            },
        )[PerfilViewModel::class.java]
    }

    @Test fun mostraNomeEmailETema() {
        val b = Bancada()
        scheduler.advanceUntilIdle()

        val e = b.vm.estado.value
        assertEquals("Teste", e.nome)
        assertEquals("u1@x.com", e.email)
        assertEquals(PreferenciaTema.automatico, e.tema)
        assertFalse(e.carregando)
        assertNull(e.erro)
    }

    /** Correção (1) da 2c: a exclusão roda no escopo do `AuthService`, não no da tela. */
    @Test fun excluirContaSobreviveADestruicaoDoViewModel() {
        val b = Bancada()
        val servidor = CompletableDeferred<Unit>()
        b.deletarConta = { servidor.await() }

        b.vm.pedirExclusao()
        b.vm.confirmarExclusao()
        scheduler.advanceUntilIdle()
        assertEquals(1, b.exclusoes)

        // A tela some no meio do DELETE (voltou, ou o Android destruiu a entrada).
        b.store.clear()
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()

        assertEquals(listOf("u1"), b.dadosApagados)
        assertFalse(b.auth.autenticado)
        assertTrue(b.revogadas.isEmpty())
    }

    /** Correção (2) da 2c: "Sair da conta" desligado enquanto a exclusão está em andamento. */
    @Test fun sairDesligadoEnquantoCarregando() {
        val b = Bancada()
        val servidor = CompletableDeferred<Unit>()
        b.deletarConta = { servidor.await() }

        b.vm.confirmarExclusao()
        scheduler.advanceUntilIdle()
        assertTrue(b.vm.estado.value.carregando)

        b.vm.sair()
        assertTrue(b.auth.autenticado)
        assertTrue(b.revogadas.isEmpty())

        // Também não abre outra confirmação nem outra exclusão.
        b.vm.pedirExclusao()
        assertFalse(b.vm.estado.value.confirmandoExclusao)
        b.vm.confirmarExclusao()
        scheduler.advanceUntilIdle()
        assertEquals(1, b.exclusoes)

        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        assertFalse(b.vm.estado.value.carregando)
    }

    @Test fun sairDeslogaNaHoraEApagaOsRelatorios() {
        val b = Bancada()

        b.vm.sair()

        assertFalse(b.auth.autenticado)
        assertEquals(listOf("refresh-teste"), b.revogadas)
        assertEquals(1, b.relatoriosApagados)
    }

    /** Fase 6a: valor de gasto não fica na bandeja de quem saiu. */
    @Test fun sairCancelaAsNotificacoes() {
        val b = Bancada()
        b.vm.sair()
        assertEquals(1, b.notificacoesCanceladas)
    }

    @Test fun excluirContaCancelaAsNotificacoes() {
        val b = Bancada()
        b.vm.confirmarExclusao()
        scheduler.advanceUntilIdle()
        assertFalse(b.auth.autenticado)
        assertEquals(1, b.notificacoesCanceladas)
    }

    @Test fun interruptorDosAvisosGravaEValeNaHora() {
        val b = Bancada()
        scheduler.advanceUntilIdle()
        assertTrue(b.vm.estado.value.temAvisos)
        assertTrue("ausente = ligado", b.vm.estado.value.avisosAtivos)

        b.vm.mudarAvisos(false)
        scheduler.advanceUntilIdle()

        assertFalse(b.avisos.guarda.ativos.value)
        assertFalse(b.vm.estado.value.avisosAtivos)
    }

    @Test fun notificacoesDesligadasNoAndroidMostramOAviso() {
        val b = Bancada()
        scheduler.advanceUntilIdle()
        assertFalse(b.vm.estado.value.notificacoesDesligadas)

        // A pessoa desligou nas configurações e voltou ao Perfil.
        b.avisos.permissao.permitidaAgora = false
        b.vm.reconferirNotificacoes()
        scheduler.advanceUntilIdle()
        assertTrue(b.vm.estado.value.notificacoesDesligadas)

        // Com os avisos desligados no app, não há o que avisar.
        b.vm.mudarAvisos(false)
        scheduler.advanceUntilIdle()
        assertFalse(b.vm.estado.value.notificacoesDesligadas)
    }

    @Test fun confirmacaoAbreECancela() {
        val b = Bancada()
        b.vm.pedirExclusao()
        scheduler.advanceUntilIdle()
        assertTrue(b.vm.estado.value.confirmandoExclusao)

        b.vm.cancelarExclusao()
        scheduler.advanceUntilIdle()

        assertFalse(b.vm.estado.value.confirmandoExclusao)
        assertEquals(0, b.exclusoes)
        assertTrue(b.auth.autenticado)
    }

    @Test fun excluirComFalhaMostraOAlertaEContinuaLogado() {
        val b = Bancada()
        b.deletarConta = { throw APIError.ServerError("Não foi possível excluir a conta agora.", "req-1", 500) }

        b.vm.confirmarExclusao()
        scheduler.advanceUntilIdle()

        val erro = b.vm.estado.value.erro
        assertEquals("Erro ao excluir conta", erro?.titulo)
        assertEquals("Não foi possível excluir a conta agora.", erro?.mensagem)
        assertTrue(b.auth.autenticado)
        assertTrue(b.dadosApagados.isEmpty())

        b.vm.erroLido()
        scheduler.advanceUntilIdle()
        assertNull(b.vm.estado.value.erro)
    }

    // region "Bloquear o app"

    private fun bloqueio(resposta: ResultadoBiometria?, pedidos: MutableList<Unit> = mutableListOf()) =
        BloqueioDoApp(BloqueioEmMemoria(), agora = { 0L }, temSessao = { true }).apply {
            ligarPedido {
                pedidos.add(Unit)
                resposta
            }
        }

    @Test fun semBloqueioNaoHaLinha() {
        val b = Bancada()
        scheduler.advanceUntilIdle()
        assertFalse(b.vm.estado.value.temBloqueio)
    }

    @Test fun ligarOBloqueioPedeAConfirmacaoEGrava() {
        val b = Bancada()
        val pedidos = mutableListOf<Unit>()
        val bloqueio = bloqueio(ResultadoBiometria.Desbloqueou, pedidos)
        val vm = PerfilViewModel(b.auth, b.tema, bloqueio = bloqueio)
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.temBloqueio)
        assertFalse("padrão desligado", vm.estado.value.bloqueioAtivo)

        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()

        assertEquals(1, pedidos.size)
        assertTrue(bloqueio.ativo.value)
        assertTrue(vm.estado.value.bloqueioAtivo)

        // Desligar também pede (regra 1).
        vm.mudarBloqueio(false)
        scheduler.advanceUntilIdle()
        assertEquals(2, pedidos.size)
        assertFalse(bloqueio.ativo.value)
        assertFalse(vm.estado.value.bloqueioAtivo)
    }

    @Test fun cancelarAoDesligarContinuaLigado() {
        val b = Bancada()
        var resposta = ResultadoBiometria.Desbloqueou
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(), agora = { 0L }, temSessao = { true }).apply {
            ligarPedido { resposta }
        }
        val vm = PerfilViewModel(b.auth, b.tema, bloqueio = bloqueio)
        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()
        assertTrue(bloqueio.ativo.value)

        resposta = ResultadoBiometria.Cancelou
        vm.mudarBloqueio(false)
        scheduler.advanceUntilIdle()

        assertTrue(bloqueio.ativo.value)
        assertTrue(vm.estado.value.bloqueioAtivo)
    }

    /** O pedido responde "sem bloqueio de tela": a preferência ligada não se apaga. */
    @Test fun respostaSemTravaMantemLigadoEMostraCelularSemTrava() {
        val b = Bancada()
        var resposta = ResultadoBiometria.Desbloqueou
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(), agora = { 0L }, temSessao = { true }).apply {
            ligarPedido { resposta }
        }
        val vm = PerfilViewModel(b.auth, b.tema, bloqueio = bloqueio)
        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()

        resposta = ResultadoBiometria.SemTrava
        vm.mudarBloqueio(false)
        scheduler.advanceUntilIdle()

        assertTrue(bloqueio.ativo.value)
        assertTrue(vm.estado.value.bloqueioAtivo)
        assertTrue(vm.estado.value.semTravaNoCelular)
    }

    /** Ligado e sem trava no celular: a chave segue ligada e desligar não pede nada. */
    @Test fun ligadoComCelularSemTravaMantemChaveEDesligarNaoPede() {
        val b = Bancada()
        val pedidos = mutableListOf<Unit>()
        var temTrava = true
        val bloqueio = bloqueio(ResultadoBiometria.Desbloqueou, pedidos)
        val vm = PerfilViewModel(b.auth, b.tema, bloqueio = bloqueio, celularTemTrava = { temTrava })
        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()
        assertEquals(1, pedidos.size)

        // Voltou das configurações depois de tirar o bloqueio de tela do celular.
        temTrava = false
        vm.reconferirNotificacoes()
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.semTravaNoCelular)
        assertTrue("a chave continua ligada", vm.estado.value.bloqueioAtivo)

        vm.mudarBloqueio(false)
        scheduler.advanceUntilIdle()

        assertEquals("desligar sem trava do celular não abre pedido", 1, pedidos.size)
        assertFalse(bloqueio.ativo.value)
        assertFalse(vm.estado.value.bloqueioAtivo)
        assertTrue("desligado e sem trava continua explicado", vm.estado.value.semTravaNoCelular)
    }

    @Test fun cancelarAoLigarContinuaDesligado() {
        val b = Bancada()
        val vm = PerfilViewModel(b.auth, b.tema, bloqueio = bloqueio(ResultadoBiometria.Cancelou))

        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()

        assertFalse(vm.estado.value.bloqueioAtivo)
    }

    @Test fun celularSemBloqueioDeTelaNaoLigaEExplica() {
        val b = Bancada()
        val pedidos = mutableListOf<Unit>()
        var temTrava = false
        val vm = PerfilViewModel(
            b.auth, b.tema,
            bloqueio = bloqueio(ResultadoBiometria.Desbloqueou, pedidos),
            celularTemTrava = { temTrava },
        )
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.semTravaNoCelular)

        vm.mudarBloqueio(true)
        scheduler.advanceUntilIdle()
        assertTrue(pedidos.isEmpty())
        assertFalse(vm.estado.value.bloqueioAtivo)

        // Voltou das configurações com o bloqueio de tela ligado.
        temTrava = true
        vm.reconferirNotificacoes()
        scheduler.advanceUntilIdle()
        assertFalse(vm.estado.value.semTravaNoCelular)
    }

    // endregion

    @Test fun trocarOTemaGravaEValeNaHora() {
        val b = Bancada()

        b.vm.escolherTema(PreferenciaTema.escuro)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(PreferenciaTema.escuro), b.tema.gravados)
        // A raiz observa o mesmo `GuardaTema`: o valor novo já está lá.
        assertEquals(PreferenciaTema.escuro, b.tema.tema.value)
        assertEquals(PreferenciaTema.escuro, b.vm.estado.value.tema)
    }

    /** "Lembrete de fim do dia": ligado de início; desligar grava, cancela o alarme e não pede permissão. */
    @Test fun chaveDoLembreteLigadaDeInicioEDesligarCancela() {
        val b = Bancada()
        val agendador = AgendadorFalso(permitidaAgora = true)
        val guarda = GuardaLembreteEmMemoria()
        val permissao = PermissaoFalsa(permitidaAgora = true)
        val lembrete = LembreteFimDoDiaApp(
            agendador = agendador,
            guarda = guarda,
            pedido = permissao,
            usuarioAtual = { "u1" },
            lerViagens = { _, _ -> emptyList() },
            escopo = CoroutineScope(StandardTestDispatcher(scheduler)),
            registrar = {},
        )
        agendador.agendar(java.time.Instant.parse("2026-07-21T23:00:00Z"), "lembrete-x")
        val vm = PerfilViewModel(b.auth, b.tema, avisos = b.avisos.avisos, lembrete = lembrete)
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.temLembrete)
        assertTrue(vm.estado.value.lembreteAtivo)

        vm.mudarLembrete(false)
        scheduler.advanceUntilIdle()

        assertFalse(guarda.lembreteAtivo.value)
        assertFalse(vm.estado.value.lembreteAtivo)
        assertTrue(agendador.alarmes.isEmpty())
        assertEquals(0, permissao.pedidos)
    }
}
