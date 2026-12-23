package br.com.softspend.app.services

import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.diaDaSemana
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Porta de `AvisoDiariaTests.swift` do iOS (docs/open-finance-e-atalhos-android.md §3.4)
 * e os casos novos do Android: `verificar` (preferência, estado da viagem,
 * chave gravada com a permissão negada, "chegou direto acima") e o pedido de
 * permissão uma vez só. As preferências de verdade estão em `AvisosSalvosTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AvisoDiariaTest {

    private val hoje = LocalDate.of(2025, 7, 21) // uma segunda-feira
    private fun dec(s: String) = BigDecimal(s)
    private val cicloA = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val cicloB = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private fun chave(tipo: String, ciclo: UUID, dia: String) = "$tipo-$ciclo-$dia"

    private fun oitenta(aviso: AvisoDiaria, livre: String, ciclo: UUID = cicloA) {
        aviso as AvisoDiaria.OitentaPorCento
        assertEquals(0, dec(livre).compareTo(aviso.livre))
        assertEquals(ciclo, aviso.cicloId)
        assertEquals(hoje, aviso.data)
    }

    private fun passou(aviso: AvisoDiaria, valor: String, ciclo: UUID = cicloA) {
        aviso as AvisoDiaria.Passou
        assertEquals(0, dec(valor).compareTo(aviso.valor))
        assertEquals(ciclo, aviso.cicloId)
        assertEquals(hoje, aviso.data)
    }

    // region Regra (os 14 casos do iOS)

    @Test fun oitentaPorCentoAvisaQuantoFalta() {
        val avisos = AvisoDiaria.avaliar(dec("360"), dec("450"), emptySet(), cicloA, hoje)
        assertEquals(1, avisos.size)
        oitenta(avisos.single(), "90")
    }

    @Test fun abaixoDeOitentaNaoAvisa() {
        assertTrue(AvisoDiaria.avaliar(dec("359.99"), dec("450"), emptySet(), cicloA, hoje).isEmpty())
    }

    @Test fun oitentaJaAvisadoNoDiaNaoRepete() {
        val avisos = AvisoDiaria.avaliar(dec("360"), dec("450"), setOf(chave("80", cicloA, "2025-07-21")), cicloA, hoje)
        assertTrue(avisos.isEmpty())
    }

    @Test fun chaveDeOutroDiaNaoBloqueia() {
        val avisos = AvisoDiaria.avaliar(dec("360"), dec("450"), setOf(chave("80", cicloA, "2025-07-20")), cicloA, hoje)
        assertEquals(1, avisos.size)
    }

    @Test fun avisoDeOutraViagemNoMesmoDiaNaoBloqueia() {
        val ja = setOf(chave("80", cicloA, "2025-07-21"), chave("passou", cicloA, "2025-07-21"))
        val avisos = AvisoDiaria.avaliar(dec("488"), dec("450"), ja, cicloB, hoje)
        assertEquals(2, avisos.size)
        oitenta(avisos[0], "0", cicloB)
        passou(avisos[1], "38", cicloB)
    }

    @Test fun passouAvisaOValorEOsOitentaAindaNaoAvisados() {
        val avisos = AvisoDiaria.avaliar(dec("488"), dec("450"), emptySet(), cicloA, hoje)
        assertEquals(2, avisos.size)
        oitenta(avisos[0], "0")
        passou(avisos[1], "38")
    }

    @Test fun passouComOitentaJaAvisado() {
        val avisos = AvisoDiaria.avaliar(dec("488"), dec("450"), setOf(chave("80", cicloA, "2025-07-21")), cicloA, hoje)
        assertEquals(1, avisos.size)
        passou(avisos.single(), "38")
    }

    @Test fun passouJaAvisadoNaoRepete() {
        val ja = setOf(chave("80", cicloA, "2025-07-21"), chave("passou", cicloA, "2025-07-21"))
        assertTrue(AvisoDiaria.avaliar(dec("500"), dec("450"), ja, cicloA, hoje).isEmpty())
    }

    @Test fun diariaZeroNaoAvisa() {
        assertTrue(AvisoDiaria.avaliar(dec("100"), BigDecimal.ZERO, emptySet(), cicloA, hoje).isEmpty())
        assertTrue(AvisoDiaria.avaliar(BigDecimal.ZERO, BigDecimal.ZERO, emptySet(), cicloA, hoje).isEmpty())
    }

    @Test fun chaves() {
        val id = UUID.fromString("a1b2c3d4-e5f6-7890-abcd-ef1234567890")
        assertEquals(
            "80-a1b2c3d4-e5f6-7890-abcd-ef1234567890-2025-07-21",
            AvisoDiaria.OitentaPorCento(dec("90"), id, hoje).chave,
        )
        assertEquals(
            "passou-a1b2c3d4-e5f6-7890-abcd-ef1234567890-2025-07-21",
            AvisoDiaria.Passou(dec("38"), id, hoje).chave,
        )
        // A data fica no fim (a poda lê os 10 últimos caracteres).
        assertEquals("2025-07-21", AvisoDiaria.Passou(dec("38"), id, hoje).chave.takeLast(10))
    }

    @Test fun textosDaTela13() {
        val oitenta = AvisoDiaria.OitentaPorCento(dec("90"), cicloA, hoje).conteudo("Cuiabá", dec("450"))
        assertEquals("Você usou 80% da diária de hoje", oitenta.titulo)
        assertEquals("Ainda dá para gastar R$ 90,00 em Cuiabá.", oitenta.corpo)

        val passou = AvisoDiaria.Passou(dec("38"), cicloA, hoje).conteudo("Cuiabá", dec("450"))
        assertEquals("Passou R$ 38,00 da diária", passou.titulo)
        assertEquals("Segunda, 21/07. Os próximos dias continuam com R$ 450.", passou.corpo)
    }

    @Test fun podarGuardaSoAs120MaisRecentes() {
        val base = LocalDate.of(2025, 1, 1)
        val chaves = (0L until 130L).map { chave("80", cicloA, base.plusDays(it).toString()) }.toSet()
        val guardadas = AvisoDiaria.podar(chaves)
        assertEquals(120, guardadas.size)
        assertTrue(chave("80", cicloA, "2025-01-10") !in guardadas)
        assertTrue(chave("80", cicloA, "2025-01-11") in guardadas)
        assertTrue(chave("80", cicloA, "2025-05-10") in guardadas)
    }

    @Test fun diaDaSemanaEmPortugues() {
        assertEquals("Domingo", diaDaSemana(LocalDate.of(2026, 7, 26)))
        assertEquals("Quinta", diaDaSemana(LocalDate.of(2026, 7, 23)))
    }

    // endregion

    // region verificar

    /** Viagem de 20 a 25/07 em Cuiabá (diária 450) com [gastoHoje] no dia 21. */
    private fun viagem(gastoHoje: String, ida: LocalDate = LocalDate.of(2025, 7, 20), volta: LocalDate = LocalDate.of(2025, 7, 25)): Viagem {
        val base = viagemDeTeste(ida = ida, volta = volta)
        return base.copy(
            id = cicloA,
            dias = base.dias.map { dia ->
                if (dia.data == hoje) dia.copy(gastos = listOf(gastoDeTeste(valor = dec(gastoHoje), diaId = dia.id))) else dia
            },
        )
    }

    /** Viagem de convidado com gastos de hoje lançados pelas contas dos pares valor → `lancadoPor`. */
    private fun viagemDeConvidado(gastosHoje: List<Pair<String, String>>): Viagem {
        val base = viagemDeTeste(ida = LocalDate.of(2025, 7, 20), volta = LocalDate.of(2025, 7, 25)).copy(
            id = cicloA,
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
                MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO),
            ),
        )
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data != hoje) return@map dia
                dia.copy(
                    gastos = gastosHoje.map { (valor, autor) ->
                        gastoDeTeste(valor = dec(valor), diaId = dia.id).copy(lancadoPor = autor)
                    },
                )
            },
        )
    }

    private fun TestScope.bancada(permissao: PermissaoFalsa = PermissaoFalsa(permitidaAgora = true), ativos: Boolean = true) =
        BancadaDeAvisos(this, guarda = GuardaAvisosEmMemoria(ativos), permissao = permissao)

    @Test fun verificarNotificaOs80PorCentoComOTextoDaViagem() = runTest {
        val b = bancada()
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        val (enviada, conteudo) = b.notificador.enviadas.single()
        assertEquals(chave("80", cicloA, "2025-07-21"), enviada)
        assertEquals("Ainda dá para gastar R$ 90,00 em Cuiabá.", conteudo.corpo)
        assertEquals(setOf(chave("80", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    /** Separados os gastos não chegam a 80%; somados, os lançamentos das outras contas avisam. */
    @Test fun verificarEmViagemDeConvidadoSomaGastosDeOutrasContas() = runTest {
        val v = viagemDeConvidado(listOf("300" to "dono-1", "60" to "conv-2"))
        assertEquals(PapelNaViagem.CONVIDADO, v.papel)
        assertEquals(
            setOf("dono-1", "conv-2"),
            v.dias.first { it.data == hoje }.gastos.mapNotNull { it.lancadoPor }.toSet(),
        )
        val b = bancada()

        b.avisos.verificar(v, hoje)
        advanceUntilIdle()

        val (enviada, conteudo) = b.notificador.enviadas.single()
        assertEquals(chave("80", cicloA, "2025-07-21"), enviada)
        assertEquals("Ainda dá para gastar R$ 90,00 em Cuiabá.", conteudo.corpo)
        assertEquals(setOf(chave("80", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    @Test fun verificarComPreferenciaDesligadaNaoFazNada() = runTest {
        val b = bancada(ativos = false)
        assertNull(b.avisos.verificar(viagem("500"), hoje))
        advanceUntilIdle()
        assertTrue(b.notificador.enviadas.isEmpty())
        assertTrue(b.guarda.chaves.isEmpty())
    }

    @Test fun verificarForaDeDuranteNaoFazNada() = runTest {
        val b = bancada()
        // Encerrada (acabou ontem) e antes de começar: nenhum dia "hoje" conta.
        b.avisos.verificar(viagem("500", ida = LocalDate.of(2025, 7, 10), volta = LocalDate.of(2025, 7, 20)), hoje)
        b.avisos.verificar(viagem("500", ida = LocalDate.of(2025, 7, 22), volta = LocalDate.of(2025, 7, 25)), hoje)
        advanceUntilIdle()
        assertTrue(b.notificador.enviadas.isEmpty())
        assertTrue(b.guarda.chaves.isEmpty())
    }

    @Test fun chaveGravadaMesmoComPermissaoNegada() = runTest {
        val b = bancada(permissao = PermissaoFalsa(permitidaAgora = false, resposta = false))
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        assertTrue(b.notificador.enviadas.isEmpty())
        assertEquals(setOf(chave("80", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    @Test fun chegouDiretoAcimaDaDiariaSoNotificaPassou() = runTest {
        val b = bancada()
        b.avisos.verificar(viagem("488"), hoje)
        advanceUntilIdle()

        val (enviada, conteudo) = b.notificador.enviadas.single()
        assertEquals(chave("passou", cicloA, "2025-07-21"), enviada)
        assertEquals("Passou R$ 38,00 da diária", conteudo.titulo)
        assertEquals(setOf(chave("80", cicloA, "2025-07-21"), chave("passou", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    @Test fun bloqueioAtivoUsaTextoPorTipoSemValores() = runTest {
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(true), agora = { 0L }, temSessao = { true })
        val b = BancadaDeAvisos(this, bloqueioAtivo = { bloqueio.ativo.value })

        b.avisos.verificar(viagem("360"), hoje)
        b.avisos.verificar(viagem("488"), hoje)
        advanceUntilIdle()

        assertEquals(2, b.notificador.enviadas.size)
        val porChave = b.notificador.enviadas.toMap()
        val oitenta = porChave.getValue(chave("80", cicloA, "2025-07-21"))
        val passou = porChave.getValue(chave("passou", cicloA, "2025-07-21"))

        assertEquals("Você usou 80% da diária de hoje", oitenta.titulo)
        assertEquals("Abra o SoftSpend para ver quanto ainda dá para gastar.", oitenta.corpo)
        assertEquals("Você passou da diária de hoje", passou.titulo)
        assertEquals("Abra o SoftSpend para ver os detalhes.", passou.corpo)
        assertTrue("os tipos não podem sair iguais", oitenta.titulo != passou.titulo)

        for (conteudo in listOf(oitenta, passou)) {
            assertTrue(conteudo.corpo.isNotBlank())
            val texto = "${conteudo.titulo} ${conteudo.corpo}"
            assertTrue("sem valor em reais", !texto.contains("R$"))
            assertTrue("sem a cidade", !texto.contains("Cuiabá"))
        }
    }

    @Test fun permissaoDadaNotificaUmaVezEAChaveFica() = runTest {
        val b = bancada(PermissaoFalsa(permitidaAgora = true, versaoSdk = 33))
        b.avisos.verificar(viagem("360"), hoje)
        b.avisos.verificar(viagem("400"), hoje)
        advanceUntilIdle()

        assertEquals(1, b.notificador.enviadas.size)
        assertEquals(setOf(chave("80", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    // endregion

    // region Permissão

    @Test fun pedeUmaVezSoEPermitiuNotifica() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, resposta = true)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        assertEquals(1, permissao.pedidos)
        assertTrue(b.guarda.permissaoPedida)
        assertEquals(1, b.notificador.enviadas.size)

        b.avisos.verificar(viagem("488"), hoje)
        advanceUntilIdle()
        assertEquals("já permitida: não pede de novo", 1, permissao.pedidos)
        assertEquals(2, b.notificador.enviadas.size)
    }

    @Test fun negouESalvouDeNovoNaoPede() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 33, resposta = false)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()
        b.avisos.verificar(viagem("488"), hoje, podePedirPermissao = false)
        advanceUntilIdle()

        assertEquals(1, permissao.pedidos)
        assertTrue(b.notificador.enviadas.isEmpty())
        // As duas chaves ficaram gravadas mesmo sem notificação.
        assertEquals(
            setOf(chave("80", cicloA, "2025-07-21"), chave("passou", cicloA, "2025-07-21")),
            b.guarda.chaves,
        )
    }

    @Test fun api32NaoPede() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 32, resposta = true)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        assertEquals(0, permissao.pedidos)
        assertTrue(b.notificador.enviadas.isEmpty())
        assertEquals(
            "notificações desligadas pela pessoa: a chave fica",
            setOf(chave("80", cicloA, "2025-07-21")),
            b.guarda.chaves,
        )
    }

    @Test fun api32ComNotificacoesLigadasNotificaSemPedir() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = true, versaoSdk = 32)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        assertEquals(0, permissao.pedidos)
        assertEquals(1, b.notificador.enviadas.size)
    }

    @Test fun pedidoSemTelaNaoDeixaChaveNemMarcaComoPedida() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 33, resposta = null)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje)
        advanceUntilIdle()

        assertEquals(1, permissao.pedidos)
        assertTrue("o próximo aviso ainda pode pedir", !b.guarda.permissaoPedida)
        assertTrue(b.notificador.enviadas.isEmpty())
        assertTrue("o aviso que não saiu não fica marcado como dado", b.guarda.chaves.isEmpty())
    }

    @Test fun registroRapidoSemPermissaoPerguntadaNaoDeixaChave() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 33, resposta = true)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("360"), hoje, podePedirPermissao = false)
        advanceUntilIdle()

        assertEquals(0, permissao.pedidos)
        assertTrue(b.notificador.enviadas.isEmpty())
        assertTrue(!b.guarda.permissaoPedida)
        assertTrue("o aviso que não saiu não fica marcado como dado", b.guarda.chaves.isEmpty())

        b.avisos.verificar(viagem("400"), hoje)
        advanceUntilIdle()

        assertEquals("pela tela, o próximo aviso pede a permissão", 1, permissao.pedidos)
        assertTrue(b.guarda.permissaoPedida)
        val (enviada, conteudo) = b.notificador.enviadas.single()
        assertEquals(chave("80", cicloA, "2025-07-21"), enviada)
        assertEquals("Ainda dá para gastar R$ 50,00 em Cuiabá.", conteudo.corpo)
        assertEquals(setOf(chave("80", cicloA, "2025-07-21")), b.guarda.chaves)
    }

    @Test fun registroRapidoAcimaDaDiariaNaoDeixaNenhumaDasChaves() = runTest {
        val permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 33, resposta = true)
        val b = bancada(permissao)
        b.avisos.verificar(viagem("488"), hoje, podePedirPermissao = false)
        advanceUntilIdle()

        assertTrue(b.notificador.enviadas.isEmpty())
        assertTrue(b.guarda.chaves.isEmpty())
    }

    // endregion
}
