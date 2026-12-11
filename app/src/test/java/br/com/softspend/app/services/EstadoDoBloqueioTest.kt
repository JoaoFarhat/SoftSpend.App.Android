package br.com.softspend.app.services

import br.com.softspend.app.services.EstadoDoBloqueio.Contando
import br.com.softspend.app.services.EstadoDoBloqueio.Livre
import br.com.softspend.app.services.EstadoDoBloqueio.Pedindo
import br.com.softspend.app.services.EstadoDoBloqueio.Trancado
import br.com.softspend.app.services.EventoDoBloqueio.Comecou
import br.com.softspend.app.services.EventoDoBloqueio.Desligou
import br.com.softspend.app.services.EventoDoBloqueio.Parou
import br.com.softspend.app.services.EventoDoBloqueio.PedidoComecou
import br.com.softspend.app.services.EventoDoBloqueio.PedidoTerminou
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tabela de transições de `docs/bloqueio-do-app.md`, uma linha por teste
 * (o nome começa com o código da linha). Só a função pura: sem Android, sem
 * relógio, sem corrotina.
 */
class EstadoDoBloqueioTest {

    private val t0 = 1_000_000L
    private fun depois(segundos: Int) = t0 + segundos * 1_000L

    private val pode = { true }
    private val naoPode = { false }

    /** Falha se a transição consultar [podeTrancar]: a linha não depende dele. */
    private val naoConsulta: () -> Boolean = { error("não devia consultar podeTrancar") }

    private val naoDesbloqueios = listOf(
        FimDoPedido.Cancelou,
        FimDoPedido.NaoAbriu,
        FimDoPedido.Falhou,
        FimDoPedido.Interrompido,
    )

    // --- onStart (Comecou) ---

    @Test fun c1_partidaAFrioComSessaoTranca() {
        assertEquals(Trancado(true), transicao(EstadoDoBloqueio.INICIAL, Comecou(t0), pode))
    }

    @Test fun c2_partidaAFrioDesligadoOuSemSessaoFicaLivre() {
        assertEquals(Livre, transicao(Contando(null), Comecou(t0), naoPode))
    }

    @Test fun c3_voltaDepoisDeMaisDe30sTranca() {
        assertEquals(Trancado(true), transicao(Contando(t0), Comecou(depois(31)), pode))
    }

    @Test fun c4_voltaEmAte30sFicaLivreSemConsultar() {
        assertEquals(Livre, transicao(Contando(t0), Comecou(depois(30)), naoConsulta))
        assertEquals(Livre, transicao(Contando(t0), Comecou(depois(29)), naoConsulta))
    }

    @Test fun c5_voltaDepoisDe30sDesligadoOuSemSessaoFicaLivre() {
        assertEquals(Livre, transicao(Contando(t0), Comecou(depois(3600)), naoPode))
    }

    @Test fun c6_livreIgnoraOnStart() {
        assertEquals(Livre, transicao(Livre, Comecou(t0), naoConsulta))
    }

    @Test fun c7_trancadoIgnoraOnStart() {
        assertEquals(Trancado(true), transicao(Trancado(true), Comecou(t0), naoConsulta))
        assertEquals(Trancado(false), transicao(Trancado(false), Comecou(t0), naoConsulta))
    }

    @Test fun c8_pedindoSemParadaIgnoraOnStart() {
        val pedindo = Pedindo(1, OrigemDoPedido.Livre, null)
        assertEquals(pedindo, transicao(pedindo, Comecou(t0), naoConsulta))
    }

    @Test fun c9_pedindoComParadaMarcaQueVoltouSemDecidir() {
        val pedindo = Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = false))
        assertEquals(
            Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = true)),
            transicao(pedindo, Comecou(depois(60)), naoConsulta),
        )
    }

    // --- onStop (Parou) ---

    @Test fun p1_livreComecaAContar() {
        assertEquals(Contando(t0), transicao(Livre, Parou(t0), naoConsulta))
    }

    @Test fun p2_contandoMantemAPrimeiraSaida() {
        assertEquals(Contando(t0), transicao(Contando(t0), Parou(depois(10)), naoConsulta))
        assertEquals(Contando(null), transicao(Contando(null), Parou(t0), naoConsulta))
    }

    @Test fun p3_trancadoIgnoraOnStop() {
        assertEquals(Trancado(true), transicao(Trancado(true), Parou(t0), naoConsulta))
    }

    @Test fun p4_pedindoGuardaOOnStopAParte() {
        assertEquals(
            Pedindo(1, OrigemDoPedido.Trancado, ParadaNoPedido(t0, voltou = false)),
            transicao(Pedindo(1, OrigemDoPedido.Trancado, null), Parou(t0), naoConsulta),
        )
    }

    @Test fun p5_pedindoJaParadoMantemAPrimeiraSaida() {
        val pedindo = Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = false))
        assertEquals(pedindo, transicao(pedindo, Parou(depois(10)), naoConsulta))
    }

    @Test fun p6_pedindoQueJaVoltouGuardaANovaSaida() {
        val pedindo = Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = true))
        assertEquals(
            Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(depois(10), voltou = false)),
            transicao(pedindo, Parou(depois(10)), naoConsulta),
        )
    }

    // --- um pedido quer abrir (PedidoComecou) ---

    @Test fun q1_livrePedeComOrigemLivre() {
        assertEquals(
            Pedindo(7, OrigemDoPedido.Livre, null),
            transicao(Livre, PedidoComecou(7, peloToque = false, podeDescartarOAtual = false), naoConsulta),
        )
    }

    @Test fun q2_contandoPedeLevandoOTempoFora() {
        assertEquals(
            Pedindo(7, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = false)),
            transicao(Contando(t0), PedidoComecou(7, peloToque = false, podeDescartarOAtual = false), naoConsulta),
        )
    }

    @Test fun q3_trancadoPedeComOrigemTrancado() {
        val pedido = PedidoComecou(7, peloToque = false, podeDescartarOAtual = false)
        assertEquals(Pedindo(7, OrigemDoPedido.Trancado, null), transicao(Trancado(true), pedido, naoConsulta))
        assertEquals(Pedindo(7, OrigemDoPedido.Trancado, null), transicao(Trancado(false), pedido, naoConsulta))
    }

    @Test fun q4_toqueDeOutraEntradaComOPedidoAtualFechadoTroca() {
        val parada = ParadaNoPedido(t0, voltou = true)
        val pedindo = Pedindo(1, OrigemDoPedido.Trancado, parada)
        assertEquals(
            Pedindo(2, OrigemDoPedido.Trancado, parada),
            transicao(pedindo, PedidoComecou(2, peloToque = true, podeDescartarOAtual = true), naoConsulta),
        )
    }

    @Test fun q5_pedidoAutomaticoOuPromptJaAbertoNaoEntra() {
        val pedindo = Pedindo(1, OrigemDoPedido.Trancado, null)
        listOf(
            PedidoComecou(2, peloToque = false, podeDescartarOAtual = true), // automático
            PedidoComecou(2, peloToque = true, podeDescartarOAtual = false), // mesma entrada ou prompt aberto
            PedidoComecou(2, peloToque = false, podeDescartarOAtual = false),
        ).forEach { evento ->
            assertEquals(evento.toString(), pedindo, transicao(pedindo, evento, naoConsulta))
        }
    }

    // --- o pedido terminou (PedidoTerminou) ---

    @Test fun t1_respostaDePedidoQueNaoEhOVigenteNaoMudaNada() {
        val pedindo = Pedindo(2, OrigemDoPedido.Trancado, null)
        FimDoPedido.entries.forEach { fim ->
            assertEquals(fim.name, pedindo, transicao(pedindo, PedidoTerminou(1, fim, t0), naoConsulta))
            assertEquals(fim.name, Livre, transicao(Livre, PedidoTerminou(1, fim, t0), naoConsulta))
        }
    }

    @Test fun t2_desbloqueouLiberaEDescartaOOnStopDoPedido() {
        listOf(
            Pedindo(1, OrigemDoPedido.Trancado, null),
            Pedindo(1, OrigemDoPedido.Trancado, ParadaNoPedido(t0, voltou = false)),
            Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = true)),
        ).forEach { pedindo ->
            assertEquals(
                Livre,
                transicao(pedindo, PedidoTerminou(1, FimDoPedido.Desbloqueou, depois(60)), naoConsulta),
            )
        }
    }

    @Test fun t3_semTravaLibera() {
        assertEquals(
            Livre,
            transicao(Pedindo(1, OrigemDoPedido.Trancado, null), PedidoTerminou(1, FimDoPedido.SemTrava, t0), naoConsulta),
        )
    }

    @Test fun t4_naoDesbloqueouComOrigemTrancadoContinuaTrancadoSemPedirSozinho() {
        naoDesbloqueios.forEach { fim ->
            listOf(null, ParadaNoPedido(t0, voltou = false), ParadaNoPedido(t0, voltou = true)).forEach { parada ->
                assertEquals(
                    "$fim $parada",
                    Trancado(false),
                    transicao(Pedindo(1, OrigemDoPedido.Trancado, parada), PedidoTerminou(1, fim, depois(60)), naoConsulta),
                )
            }
        }
    }

    @Test fun t5_naoDesbloqueouComOrigemLivreSemSaidaFicaLivre() {
        naoDesbloqueios.forEach { fim ->
            assertEquals(
                fim.name,
                Livre,
                transicao(Pedindo(1, OrigemDoPedido.Livre, null), PedidoTerminou(1, fim, t0), naoConsulta),
            )
        }
    }

    @Test fun t6_naoDesbloqueouComOrigemLivreEAppForaPassaAContar() {
        naoDesbloqueios.forEach { fim ->
            assertEquals(
                fim.name,
                Contando(t0),
                transicao(
                    Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = false)),
                    PedidoTerminou(1, fim, depois(60)),
                    naoConsulta,
                ),
            )
        }
    }

    @Test fun t7_naoDesbloqueouDepoisDeVoltarComMaisDe30sTrancaNaHora() {
        naoDesbloqueios.forEach { fim ->
            assertEquals(
                fim.name,
                Trancado(true),
                transicao(
                    Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = true)),
                    PedidoTerminou(1, fim, depois(31)),
                    pode,
                ),
            )
        }
    }

    @Test fun t8_naoDesbloqueouDepoisDeVoltarEmAte30sOuSemPoderFicaLivre() {
        val pedindo = Pedindo(1, OrigemDoPedido.Livre, ParadaNoPedido(t0, voltou = true))
        naoDesbloqueios.forEach { fim ->
            assertEquals(fim.name, Livre, transicao(pedindo, PedidoTerminou(1, fim, depois(30)), naoConsulta))
            assertEquals(fim.name, Livre, transicao(pedindo, PedidoTerminou(1, fim, depois(31)), naoPode))
        }
    }

    // --- desligou (Desligou) ---

    @Test fun d1_trancadoDesligadoAbre() {
        assertEquals(Livre, transicao(Trancado(true), Desligou, naoConsulta))
        assertEquals(Livre, transicao(Trancado(false), Desligou, naoConsulta))
    }

    @Test fun d2_pedindoDesligadoPassaAOrigemLivre() {
        val parada = ParadaNoPedido(t0, voltou = false)
        assertEquals(
            Pedindo(1, OrigemDoPedido.Livre, parada),
            transicao(Pedindo(1, OrigemDoPedido.Trancado, parada), Desligou, naoConsulta),
        )
    }

    @Test fun d3_livreEContandoNaoMudam() {
        assertEquals(Livre, transicao(Livre, Desligou, naoConsulta))
        assertEquals(Contando(t0), transicao(Contando(t0), Desligou, naoConsulta))
        assertEquals(Contando(null), transicao(Contando(null), Desligou, naoConsulta))
    }

    // --- a cortina ---

    @Test fun cortinaFechadaSoTrancadoOuPedindoTrancado() {
        assertTrue(Trancado(true).trancado)
        assertTrue(Trancado(false).trancado)
        assertTrue(Pedindo(1, OrigemDoPedido.Trancado, null).trancado)
        assertFalse(Pedindo(1, OrigemDoPedido.Livre, null).trancado)
        assertFalse(Livre.trancado)
        assertFalse(Contando(null).trancado)
        assertFalse(Contando(t0).trancado)
    }
}
