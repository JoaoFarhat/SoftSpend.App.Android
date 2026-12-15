package br.com.softspend.app.services

import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A máquina de estados do bloqueio do app (`services/BloqueioDoApp.kt`), com
 * relógio e pedido falsos: desligado nunca tranca; partida a frio tranca;
 * 29 s fora não tranca, 31 s tranca; o `onStop` do próprio pedido não tranca
 * de novo; cancelar mantém trancado; sair da conta desliga.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BloqueioDoAppTest {

    private class Bancada(ativo: Boolean = true, var sessao: Boolean = true) {
        var agora = 1_000_000L
        var temTrava = true
        val guarda = BloqueioEmMemoria(ativo)
        val bloqueio = BloqueioDoApp(
            guarda,
            agora = { agora },
            temSessao = { sessao },
            celularTemTrava = { temTrava },
        )
        var pedidos = 0

        /** O próximo pedido responde isto (`null` = fica esperando [resposta]). */
        var responder: ResultadoBiometria? = ResultadoBiometria.Desbloqueou
        var resposta = CompletableDeferred<ResultadoBiometria>()

        init {
            bloqueio.ligarPedido {
                pedidos++
                responder ?: resposta.await()
            }
        }

        fun passar(segundos: Int) {
            agora += segundos * 1_000L
        }

        /** Partida a frio já destrancada (o primeiro `onStart` e o desbloqueio). */
        fun aberto(): Bancada {
            bloqueio.aoComecar()
            runBlocking { bloqueio.desbloquear() }
            check(!bloqueio.trancado.value)
            return this
        }

        /** Sai do app por [segundos] e volta. */
        fun foraPor(segundos: Int) {
            bloqueio.aoParar()
            passar(segundos)
            bloqueio.aoComecar()
        }
    }

    @Test fun desligadoNuncaTranca() {
        val b = Bancada(ativo = false)
        b.bloqueio.aoComecar()
        assertFalse(b.bloqueio.trancado.value)

        b.foraPor(3600)
        assertFalse(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.devePedirSozinho())
    }

    @Test fun partidaAFrioComSessaoTranca() {
        val b = Bancada()
        b.bloqueio.aoComecar()
        assertTrue(b.bloqueio.trancado.value)
        assertTrue("pede sozinho no primeiro onResume", b.bloqueio.devePedirSozinho())
    }

    @Test fun partidaAFrioSemSessaoNaoTranca() {
        val b = Bancada(sessao = false)
        b.bloqueio.aoComecar()
        assertFalse(b.bloqueio.trancado.value)
    }

    @Test fun vinteENoveSegundosForaNaoTranca() {
        val b = Bancada().aberto()
        b.foraPor(29)
        assertFalse(b.bloqueio.trancado.value)
    }

    @Test fun trintaSegundosCravadosNaoTranca() {
        val b = Bancada().aberto()
        b.foraPor(30)
        assertFalse("tranca só com MAIS de 30 s", b.bloqueio.trancado.value)
    }

    @Test fun trintaEUmSegundosForaTranca() {
        val b = Bancada().aberto()
        b.foraPor(31)
        assertTrue(b.bloqueio.trancado.value)
        assertTrue(b.bloqueio.devePedirSozinho())
    }

    @Test fun desbloquearAbreACortina() = runTest {
        val b = Bancada()
        b.bloqueio.aoComecar()

        assertEquals(ResultadoBiometria.Desbloqueou, b.bloqueio.desbloquear())
        assertFalse(b.bloqueio.trancado.value)
        assertFalse("a resposta normal encerra o pedido", b.bloqueio.pedindo)
        assertEquals(1, b.pedidos)
        // Destrancado, "Desbloquear" não pede de novo.
        assertNull(b.bloqueio.desbloquear())
        assertEquals(1, b.pedidos)
    }

    @Test fun aSondaDizSeOPedidoEhAutomatico() = runTest {
        val b = Bancada()
        val sondas = mutableListOf<SondaDeAberturaDoPedido>()
        b.bloqueio.ligarPedido { sonda ->
            sondas += sonda
            ResultadoBiometria.Cancelou
        }
        b.bloqueio.aoComecar()

        b.bloqueio.desbloquearSozinho()
        b.bloqueio.desbloquear()
        b.bloqueio.ligarComConfirmacao()
        b.bloqueio.desligarComConfirmacao()

        assertEquals(4, sondas.size)
        assertTrue(sondas[0].automatico)
        assertFalse(sondas[1].automatico)
        assertFalse(sondas[2].automatico)
        assertFalse(sondas[3].automatico)
    }

    /**
     * No Android 8 a 10 a senha do celular abre outra tela: a `MainActivity`
     * para (`onStop`) e volta (`onStart`) durante o pedido. Mesmo demorando
     * mais de 30 s, essa volta não tranca de novo depois do desbloqueio.
     */
    @Test fun onStopDuranteOPedidoNaoTrancaDeNovo() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = null

        val pedido = launch { b.bloqueio.desbloquear() }
        assertTrue(b.bloqueio.pedindo)

        b.bloqueio.aoParar() // a tela da senha cobre a activity
        b.passar(60)
        b.resposta.complete(ResultadoBiometria.Desbloqueou)
        pedido.join()
        b.bloqueio.aoComecar() // a activity volta depois do desbloqueio

        assertFalse(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.pedindo)

        // Depois disso, a regra dos 30 s continua valendo.
        b.foraPor(31)
        assertTrue(b.bloqueio.trancado.value)
    }

    /** Quando o `onStart` chega antes da resposta, também não tranca de novo. */
    @Test fun onStartAntesDaRespostaNaoTrancaDeNovo() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = null

        val pedido = launch { b.bloqueio.desbloquear() }
        b.bloqueio.aoParar()
        b.passar(60)
        b.bloqueio.aoComecar()
        b.resposta.complete(ResultadoBiometria.Desbloqueou)
        pedido.join()

        assertFalse(b.bloqueio.trancado.value)
    }

    /**
     * A brecha da rodada 2: com o app aberto, toca na chave do Perfil (abre o
     * pedido) e aperta Home. O pedido cancela; o `onStop` do meio dele conta, e
     * a volta 31 s depois tranca.
     */
    @Test fun homeDuranteOPedidoDoPerfilTrancaDepoisDe31s() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada().aberto()
        b.responder = null

        val pedido = launch { b.bloqueio.desligarComConfirmacao() }
        b.bloqueio.aoParar() // Home com o pedido aberto
        b.resposta.complete(ResultadoBiometria.Cancelou) // o sistema cancela o pedido
        pedido.join()
        assertTrue("cancelou: continua ligado", b.bloqueio.ativo.value)
        assertFalse(b.bloqueio.trancado.value)

        b.passar(31)
        b.bloqueio.aoComecar()

        assertTrue(b.bloqueio.trancado.value)
    }

    @Test fun homeDuranteOPedidoEVoltaEm29sNaoTranca() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada().aberto()
        b.responder = null

        val pedido = launch { b.bloqueio.desligarComConfirmacao() }
        b.bloqueio.aoParar()
        b.resposta.complete(ResultadoBiometria.Cancelou)
        pedido.join()

        b.passar(29)
        b.bloqueio.aoComecar()

        assertFalse(b.bloqueio.trancado.value)
    }

    /** A tela volta antes de o pedido responder e ele cancela depois de 31 s: tranca na hora. */
    @Test fun voltaAntesDoCancelamentoTrancaNaHoraDepoisDe31s() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada().aberto()
        b.responder = null

        val pedido = launch { b.bloqueio.desligarComConfirmacao() }
        b.bloqueio.aoParar()
        b.passar(31)
        b.bloqueio.aoComecar()
        assertFalse("com o pedido aberto, quem decide é o fim dele", b.bloqueio.trancado.value)
        b.resposta.complete(ResultadoBiometria.Cancelou)
        pedido.join()

        assertTrue(b.bloqueio.trancado.value)
    }

    @Test fun cancelarMantemTrancado() = runTest {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = ResultadoBiometria.Cancelou

        assertEquals(ResultadoBiometria.Cancelou, b.bloqueio.desbloquear())
        assertTrue(b.bloqueio.trancado.value)
        assertTrue("a escolha não muda", b.bloqueio.ativo.value)
        // Não pede sozinho de novo (a pessoa toca em "Desbloquear").
        assertFalse(b.bloqueio.devePedirSozinho())

        // Tocar em "Desbloquear" pede de novo.
        b.responder = ResultadoBiometria.Desbloqueou
        assertEquals(ResultadoBiometria.Desbloqueou, b.bloqueio.desbloquear())
        assertFalse(b.bloqueio.trancado.value)
        assertEquals(2, b.pedidos)
    }

    /** Sem a tela em primeiro plano (`RESUMED`) o pedido não abre: continua trancado, sem travar o próximo. */
    @Test fun semTelaEmPrimeiroPlanoContinuaTrancado() = runTest {
        val b = Bancada()
        b.bloqueio.ligarPedido { null }
        b.bloqueio.aoComecar()

        assertNull(b.bloqueio.desbloquear())
        assertTrue(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.pedindo)
    }

    @Test fun erroDoPedidoNaoPropagaEMantemTrancado() = runTest {
        val b = Bancada()
        b.bloqueio.ligarPedido { throw IllegalStateException("fragmento com estado já salvo") }
        b.bloqueio.aoComecar()

        assertNull(b.bloqueio.desbloquear())
        assertFalse(b.bloqueio.pedindo)
        assertTrue(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.devePedirSozinho())
    }

    @Test fun cancelamentoDoPedidoContinuaSubindo() = runTest {
        val b = Bancada()
        b.bloqueio.ligarPedido { throw CancellationException() }
        b.bloqueio.aoComecar()

        var subiu = false
        try {
            b.bloqueio.desbloquear()
        } catch (cancelamento: CancellationException) {
            subiu = true
        }

        assertTrue(subiu)
        assertFalse(b.bloqueio.pedindo)
        assertTrue(b.bloqueio.trancado.value)
    }

    /** A corrotina que chamou `desbloquear` morre no meio (a composição saiu da tela): o pedido limpa. */
    @Test fun cancelarACorrotinaDoPedidoLimpaOPedindo() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = null

        val pedido = launch { b.bloqueio.desbloquear() }
        assertTrue(b.bloqueio.pedindo)

        pedido.cancelAndJoin()

        assertFalse(b.bloqueio.pedindo)
        assertTrue("continua trancado: ninguém desbloqueou", b.bloqueio.trancado.value)
    }

    @Test fun doisToquesNaoAbremDoisPedidos() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = null

        val primeiro = launch { b.bloqueio.desbloquear() }
        assertNull(b.bloqueio.desbloquear())
        b.resposta.complete(ResultadoBiometria.Desbloqueou)
        primeiro.join()

        assertEquals(1, b.pedidos)
    }

    /**
     * A brecha das duas entradas: o pedido automático de uma tela ficou esperando
     * o `RESUMED`; o toque em "Desbloquear" da outra descarta essa espera e roda.
     */
    @Test fun toqueComOutroPedidorDescartaPedidoEsperandoTela() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        val comecouA = CompletableDeferred<Unit>()
        val nunca = CompletableDeferred<ResultadoBiometria>()
        var pedidosB = 0
        val pedidorA: PedidorDeDesbloqueio = {
            comecouA.complete(Unit)
            nunca.await()
        }
        val pedidorB: PedidorDeDesbloqueio = {
            pedidosB++
            ResultadoBiometria.Desbloqueou
        }

        val pedidoA = launch { b.bloqueio.desbloquearSozinho(pedidorA) }
        comecouA.await()
        assertTrue(b.bloqueio.pedindo)

        assertEquals(ResultadoBiometria.Desbloqueou, b.bloqueio.desbloquear(pedidorB))

        assertEquals(1, pedidosB)
        assertFalse(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.pedindo)

        pedidoA.cancelAndJoin()
        assertFalse(b.bloqueio.pedindo)
        assertFalse(b.bloqueio.trancado.value)
    }

    /** A resposta do pedido descartado chega tarde demais: é ignorada. */
    @Test fun respostaTardiaDoPedidoDescartadoNaoTrancaDeNovo() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        val respostaA = CompletableDeferred<ResultadoBiometria>()
        val pedidorA: PedidorDeDesbloqueio = { respostaA.await() }
        val pedidorB: PedidorDeDesbloqueio = { ResultadoBiometria.Desbloqueou }

        val pedidoA = launch { b.bloqueio.desbloquearSozinho(pedidorA) }
        assertTrue(b.bloqueio.pedindo)
        b.bloqueio.aoParar()
        b.passar(31)
        b.bloqueio.aoComecar()

        assertEquals(ResultadoBiometria.Desbloqueou, b.bloqueio.desbloquear(pedidorB))
        assertFalse(b.bloqueio.trancado.value)

        respostaA.complete(ResultadoBiometria.Cancelou)
        pedidoA.join()

        assertFalse("a resposta tardia do pedido descartado não mexe na cortina", b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.pedindo)
    }

    /** O toque só descarta quem ainda não abriu; com o prompt aberto, não entra outro. */
    @Test fun toqueNaoDescartaPedidoJaAberto() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        val respostaA = CompletableDeferred<ResultadoBiometria>()
        val comecouA = CompletableDeferred<Unit>()
        var sondaVista: SondaDeAberturaDoPedido? = null
        var pedidosB = 0
        val pedidorA: PedidorDeDesbloqueio = { sonda ->
            sondaVista = sonda
            sonda.marcarAberto()
            comecouA.complete(Unit)
            respostaA.await()
        }
        val pedidorB: PedidorDeDesbloqueio = {
            pedidosB++
            ResultadoBiometria.Desbloqueou
        }

        val pedidoA = launch { b.bloqueio.desbloquearSozinho(pedidorA) }
        comecouA.await()
        assertTrue(b.bloqueio.pedindo)
        assertTrue(sondaVista != null)

        assertNull(b.bloqueio.desbloquear(pedidorB))
        assertEquals(0, pedidosB)

        respostaA.complete(ResultadoBiometria.Cancelou)
        pedidoA.join()
        assertTrue(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.pedindo)
    }

    /** A cortina de outra entrada pedindo sozinha não passa por cima de um pedido em andamento. */
    @Test fun pedidoSozinhoDeOutraTelaNaoDescartaEspera() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        val respostaA = CompletableDeferred<ResultadoBiometria>()
        var pedidosB = 0
        val pedidorA: PedidorDeDesbloqueio = { respostaA.await() }
        val pedidorB: PedidorDeDesbloqueio = {
            pedidosB++
            ResultadoBiometria.Desbloqueou
        }

        val pedidoA = launch { b.bloqueio.desbloquearSozinho(pedidorA) }
        assertTrue(b.bloqueio.pedindo)

        assertNull(b.bloqueio.desbloquearSozinho(pedidorB))
        assertEquals(0, pedidosB)

        respostaA.complete(ResultadoBiometria.Cancelou)
        pedidoA.join()
        assertFalse(b.bloqueio.pedindo)
    }

    /** O celular perdeu o bloqueio de tela: não há o que pedir; destranca só desta vez, sem gravar nada. */
    @Test fun celularSemTravaDestrancaSemDesligar() = runTest {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.responder = ResultadoBiometria.SemTrava

        b.bloqueio.desbloquear()

        assertFalse(b.bloqueio.trancado.value)
        assertTrue("a preferência segue ligada", b.bloqueio.ativo.value)
        assertTrue("nada foi gravado", b.guarda.gravados.isEmpty())
    }

    /**
     * Com o celular sem bloqueio de tela, a preferência ligada não tranca nem
     * pede — na partida a frio nem na volta depois de 30 s. Com a trava do
     * celular de volta, a partida seguinte tranca como antes.
     */
    @Test fun celularSemTravaNaoVoltaATrancarNaProximaPartida() = runTest {
        val guarda = BloqueioEmMemoria(ativo = true)
        var agora = 1_000_000L
        var temTrava = false
        var pedidos = 0
        val pedidor: PedidorDeDesbloqueio = {
            pedidos++
            ResultadoBiometria.Desbloqueou
        }
        val primeiraPartida = BloqueioDoApp(
            guarda,
            agora = { agora },
            temSessao = { true },
            celularTemTrava = { temTrava },
        )
        primeiraPartida.ligarPedido(pedidor)

        primeiraPartida.aoComecar()

        assertTrue(primeiraPartida.ativo.value)
        assertFalse("partida a frio sem trava do celular não tranca", primeiraPartida.trancado.value)
        assertFalse(primeiraPartida.devePedirSozinho())
        assertEquals("nenhum pedido na partida sem trava do celular", 0, pedidos)
        assertTrue(guarda.gravados.isEmpty())

        // Na mesma execução do app, sair por mais de 30 s e voltar também não tranca.
        primeiraPartida.aoParar()
        agora += 31_000L
        primeiraPartida.aoComecar()
        assertFalse(primeiraPartida.trancado.value)
        assertFalse(primeiraPartida.devePedirSozinho())
        assertEquals(0, pedidos)

        // O PIN voltou: a próxima partida a frio tranca com a mesma preferência ligada.
        temTrava = true
        val segundaPartida = BloqueioDoApp(
            guarda,
            agora = { agora },
            temSessao = { true },
            celularTemTrava = { temTrava },
        )
        segundaPartida.ligarPedido(pedidor)

        segundaPartida.aoComecar()

        assertTrue(segundaPartida.ativo.value)
        assertTrue(segundaPartida.trancado.value)
        assertTrue(segundaPartida.devePedirSozinho())
        assertTrue("a preferência nunca foi regravada", guarda.gravados.isEmpty())
    }

    /** Com a trava do celular de volta durante a mesma execução, a volta depois de 30 s também tranca. */
    @Test fun travaDoCelularDeVoltaFazVoltaDepoisDe30sTrancar() = runTest {
        val b = Bancada()
        b.temTrava = false
        b.bloqueio.aoComecar()
        assertFalse(b.bloqueio.trancado.value)

        b.temTrava = true
        b.foraPor(31)

        assertTrue(b.bloqueio.trancado.value)
        assertTrue(b.bloqueio.devePedirSozinho())
    }

    @Test fun ligarPedeAConfirmacaoAntesDeGravar() = runTest {
        val b = Bancada(ativo = false)
        b.bloqueio.aoComecar()

        b.responder = ResultadoBiometria.Cancelou
        b.bloqueio.ligarComConfirmacao()
        assertFalse(b.bloqueio.ativo.value)
        assertTrue(b.guarda.gravados.isEmpty())

        b.responder = ResultadoBiometria.Desbloqueou
        b.bloqueio.ligarComConfirmacao()
        assertTrue(b.bloqueio.ativo.value)
        assertEquals(listOf(true), b.guarda.gravados)
        // Ligar não tranca na hora.
        assertFalse(b.bloqueio.trancado.value)
    }

    /** Regra 1: desligar também confere; cancelou, fica ligado. */
    @Test fun desligarPedeAConfirmacao() = runTest {
        val b = Bancada()
        b.bloqueio.aoComecar()
        b.bloqueio.desbloquear()

        b.responder = ResultadoBiometria.Cancelou
        b.bloqueio.desligarComConfirmacao()
        assertTrue(b.bloqueio.ativo.value)
        assertTrue(b.guarda.gravados.isEmpty())

        b.responder = ResultadoBiometria.Desbloqueou
        b.bloqueio.desligarComConfirmacao()
        assertFalse(b.bloqueio.ativo.value)
        assertEquals(listOf(false), b.guarda.gravados)
    }

    /** O pedido responde "sem bloqueio de tela": não confirma o desligar nem grava nada. */
    @Test fun desligarSemTravaNaoGrava() = runTest {
        val b = Bancada()
        b.responder = ResultadoBiometria.SemTrava

        b.bloqueio.desligarComConfirmacao()

        assertTrue(b.bloqueio.ativo.value)
        assertTrue(b.guarda.gravados.isEmpty())
    }

    /** Sair da conta pelo `AuthService` desliga a escolha e abre a cortina. */
    @Test fun sairDaContaDesliga() {
        val b = Bancada()
        b.bloqueio.aoComecar()
        assertTrue(b.bloqueio.trancado.value)

        val auth = authLogado(desligarBloqueio = { b.bloqueio.desligar() })
        auth.logout()

        assertFalse(b.bloqueio.ativo.value)
        assertFalse(b.bloqueio.trancado.value)
        assertEquals(listOf(false), b.guarda.gravados)
        // Sem a escolha, a próxima volta não tranca.
        b.foraPor(3600)
        assertFalse(b.bloqueio.trancado.value)
    }

    /** Mesmo com o celular sem trava, sair da conta continua gravando a preferência desligada. */
    @Test fun sairDaContaComCelularSemTravaAindaGravaFalse() {
        val b = Bancada()
        b.temTrava = false
        b.bloqueio.aoComecar()
        assertFalse(b.bloqueio.trancado.value)

        val auth = authLogado(desligarBloqueio = { b.bloqueio.desligar() })
        auth.logout()

        assertFalse(b.bloqueio.ativo.value)
        assertEquals(listOf(false), b.guarda.gravados)
    }

    /** Apagar a conta passa pelo mesmo `logout`: desliga também. */
    @Test fun apagarAContaDesliga() = runTest {
        val b = Bancada()
        val auth = authLogado(desligarBloqueio = { b.bloqueio.desligar() })

        auth.deleteAccount()

        assertFalse(auth.autenticado)
        assertFalse(b.bloqueio.ativo.value)
    }

    // --- máquina de estados: erro à parte, saída durante o pedido com falha, duas entradas ---

    @Test fun erroDoPedidoFicaNoLogECancelarNao() = runTest {
        val registros = mutableListOf<String>()
        val bloqueio = BloqueioDoApp(
            BloqueioEmMemoria(true),
            agora = { 0L },
            temSessao = { true },
            registrar = { registros += it },
        )
        bloqueio.aoComecar()

        bloqueio.ligarPedido { ResultadoBiometria.Cancelou }
        assertEquals(ResultadoBiometria.Cancelou, bloqueio.desbloquear())
        assertTrue("cancelar não é erro", registros.isEmpty())

        bloqueio.ligarPedido { throw IllegalStateException("texto que não pode ir ao log") }
        assertNull(bloqueio.desbloquear())
        assertEquals(listOf("pedido de desbloqueio falhou (IllegalStateException)"), registros)
        assertEquals(EstadoDoBloqueio.Trancado(pedirSozinho = false), bloqueio.estado)
    }

    /**
     * Pedido do Perfil aberto, a pessoa sai (Home) e o pedido falha antes de a
     * tela voltar: o `onStop` do meio conta; a volta 31 s depois tranca.
     */
    @Test fun saidaDuranteOPedidoComFalhaAntesDaVoltaTranca() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada().aberto()
        val falha = CompletableDeferred<Unit>()
        b.bloqueio.ligarPedido {
            falha.await()
            throw IllegalStateException("fragmento com estado já salvo")
        }

        val pedido = launch { b.bloqueio.desligarComConfirmacao() }
        b.bloqueio.aoParar()
        falha.complete(Unit)
        pedido.join()
        assertEquals(EstadoDoBloqueio.Contando(b.agora), b.bloqueio.estado)
        assertTrue(b.bloqueio.ativo.value)

        b.passar(31)
        b.bloqueio.aoComecar()

        assertTrue(b.bloqueio.trancado.value)
        assertTrue(b.bloqueio.devePedirSozinho())
    }

    /** A mesma saída, com a tela voltando antes da falha: o resultado não depende da ordem dos avisos. */
    @Test fun saidaDuranteOPedidoComFalhaDepoisDaVoltaTranca() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada().aberto()
        val falha = CompletableDeferred<Unit>()
        b.bloqueio.ligarPedido {
            falha.await()
            throw IllegalStateException("fragmento com estado já salvo")
        }

        val pedido = launch { b.bloqueio.desligarComConfirmacao() }
        b.bloqueio.aoParar()
        b.passar(31)
        b.bloqueio.aoComecar()
        assertFalse(b.bloqueio.trancado.value)
        falha.complete(Unit)
        pedido.join()

        assertTrue(b.bloqueio.trancado.value)
        assertTrue(b.bloqueio.devePedirSozinho())
    }

    /** Com a cortina fechada, a saída e a falha do pedido deixam trancado, sem pedir sozinho de novo. */
    @Test fun saidaDuranteOPedidoTrancadoComFalhaContinuaTrancado() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        val falha = CompletableDeferred<Unit>()
        b.bloqueio.ligarPedido {
            falha.await()
            throw IllegalStateException("fragmento com estado já salvo")
        }

        val pedido = launch { b.bloqueio.desbloquearSozinho() }
        b.bloqueio.aoParar()
        falha.complete(Unit)
        pedido.join()
        b.passar(5)
        b.bloqueio.aoComecar()

        assertTrue(b.bloqueio.trancado.value)
        assertFalse(b.bloqueio.devePedirSozinho())
        assertFalse(b.bloqueio.pedindo)
    }

    /**
     * As duas entradas trancadas (`MainActivity` e o atalho): as duas cortinas
     * querem pedir sozinhas; só a primeira pede. O toque na outra descarta o
     * pedido que ainda espera o `RESUMED`, desbloqueia, e a resposta tardia do
     * primeiro (cancelado) não fecha a cortina de novo.
     */
    @Test fun duasEntradasTrancadas() = runTest(UnconfinedTestDispatcher()) {
        val b = Bancada()
        b.bloqueio.aoComecar()
        assertTrue(b.bloqueio.devePedirSozinho())

        val respostaPrincipal = CompletableDeferred<ResultadoBiometria>()
        var sondaPrincipal: SondaDeAberturaDoPedido? = null
        val pedidorPrincipal: PedidorDeDesbloqueio = { sonda ->
            sondaPrincipal = sonda
            respostaPrincipal.await()
        }
        var pedidosAtalho = 0
        val pedidorAtalho: PedidorDeDesbloqueio = {
            pedidosAtalho++
            ResultadoBiometria.Desbloqueou
        }

        val principal = launch { b.bloqueio.desbloquearSozinho(pedidorPrincipal) }
        assertFalse("a outra cortina não pede sozinha por cima", b.bloqueio.devePedirSozinho())
        assertNull(b.bloqueio.desbloquearSozinho(pedidorAtalho))
        assertEquals(0, pedidosAtalho)

        assertEquals(ResultadoBiometria.Desbloqueou, b.bloqueio.desbloquear(pedidorAtalho))
        assertEquals(1, pedidosAtalho)
        assertTrue("o pedido que esperava a tela foi descartado", sondaPrincipal!!.descartado.value)
        assertEquals(EstadoDoBloqueio.Livre, b.bloqueio.estado)

        respostaPrincipal.complete(ResultadoBiometria.Cancelou)
        principal.join()
        assertEquals(EstadoDoBloqueio.Livre, b.bloqueio.estado)
        assertFalse(b.bloqueio.trancado.value)
    }

    @Test fun preferenciaPadraoDesligada() {
        assertFalse(BloqueioDoApp(BloqueioEmMemoria(), agora = { 0L }, temSessao = { true }).ativo.value)
    }

    private fun authLogado(desligarBloqueio: () -> Unit): AuthService {
        val resposta = AuthResponse(
            id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
            accessToken = "access-teste", refreshToken = "refresh-teste",
            expiresIn = 3600, tokenType = "bearer",
        )
        val cofre = CofreDeTokensFalso(access = null, refresh = null)
        return AuthService(
            usuario = GuardaUsuarioEmMemoria(),
            tokens = cofre,
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { resposta },
            registrarNoServidor = { resposta },
            deletarContaNoServidor = {},
            apagarDadosLocais = {},
            lerRefreshTokenParaRevogar = { null },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = {},
            exclusoes = ExclusoesPendentesEmMemoria(),
            registrar = {},
            desligarBloqueio = desligarBloqueio,
        ).also { runBlocking { it.login("u1@x.com", "senha") } }
    }
}
