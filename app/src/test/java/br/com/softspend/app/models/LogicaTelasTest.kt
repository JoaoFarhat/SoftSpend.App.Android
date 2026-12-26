package br.com.softspend.app.models

import br.com.softspend.app.services.SyncEngine
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.tema.formatarValorSemSimbolo
import br.com.softspend.app.tema.horaCurta
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A lógica pura do §4.1 de `docs/telas-android.md` (os testes do iOS portados
 * com o mesmo comportamento): resumo da viagem, valores, código/nome de
 * cidade, agrupamento de viagens, estado de envio e formatadores.
 */
class LogicaTelasTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private fun d(dia: Int, mes: Int = 7): LocalDate = LocalDate.of(2026, mes, dia)

    // ValoresViagem
    @Test fun diaria450EmSeisDiasDaTotal2700() {
        assertEquals(0, BigDecimal("450").compareTo(ValoresViagem.diaria(BigDecimal("2700"), 6)))
    }
    @Test fun diariaArredondaDuasCasasHalfUp() {
        assertEquals(0, BigDecimal("33.33").compareTo(ValoresViagem.diaria(BigDecimal("100"), 3)))
    }
    @Test fun diariaZeroDiasDaZero() {
        assertEquals(BigDecimal.ZERO, ValoresViagem.diaria(BigDecimal("100"), 0))
    }

    // codigoCidade / nomeCidade
    @Test fun codigoCidadeSemAcento() {
        assertEquals("CUI", codigoCidade("Cuiabá, MT"))
        assertEquals("SAO", codigoCidade("São Paulo"))
        assertEquals("---", codigoCidade(""))
    }
    @Test fun codigoCidadeComTituloEmNfd() {
        assertEquals("SAO", codigoCidade("Sa\u0303o Paulo"))
    }
    @Test fun nomeCidadeSemUF() {
        assertEquals("Cuiabá", nomeCidade("Cuiabá, MT"))
    }

    // Formatadores
    @Test fun formatarBRLCurtoInteiroSemCentavos() {
        assertEquals("R$ 450", formatarBRLCurto(BigDecimal("450")))
        assertEquals("R$ 147,70", formatarBRLCurto(BigDecimal("147.70")))
    }
    @Test fun formatarSemSimbolo() {
        assertEquals("104,60", formatarValorSemSimbolo(BigDecimal("104.60")))
    }
    @Test fun diaPorExtensoEmPortugues() {
        assertEquals("21 de julho", diaPorExtenso(d(21)))
    }

    /** `diaDaSemanaEmPortugues` do iOS (`AvisoDiariaTests`): sem "-feira", com maiúscula. */
    @Test fun diaDaSemanaEmPortugues() {
        assertEquals("Sexta", diaDaSemana(d(24)))
        assertEquals("Domingo", diaDaSemana(d(26)))
        assertEquals("Quinta", diaDaSemana(d(23)))
        assertEquals("Sábado", diaDaSemana(d(25)))
    }
    @Test fun dataEHoraCurtas() {
        assertEquals("21/07", dataCurta(d(21)))
        assertEquals("13:42", horaCurta(Instant.parse("2026-07-21T16:42:00Z"), fuso))
    }
    @Test fun periodoPorExtensoDentroEForaDoMes() {
        assertEquals("20 a 25 de julho", periodoPorExtenso(d(20), d(25)))
        assertEquals("28 de julho a 2 de agosto", periodoPorExtenso(d(28), d(2, 8)))
        assertEquals("20 de julho", periodoPorExtenso(d(20), d(20)))
    }

    // cicloDoInicio / comecouAntes
    @Test fun inicioPrefereAViagemQueContemHoje() {
        val durante = viagemDeTeste(titulo = "A", ida = d(1), volta = d(10))
        val futura = viagemDeTeste(titulo = "B", ida = d(20), volta = d(25))
        assertEquals(durante.id, cicloDoInicio(listOf(futura, durante), d(5), fuso)?.id)
    }
    @Test fun inicioSemViagemDeHojePegaAProxima() {
        val passada = viagemDeTeste(titulo = "A", ida = d(1), volta = d(5))
        val futura = viagemDeTeste(titulo = "B", ida = d(20), volta = d(25))
        assertEquals(futura.id, cicloDoInicio(listOf(passada, futura), d(10), fuso)?.id)
    }
    @Test fun inicioSemNenhumaAposHojePegaAUltimaEncerrada() {
        val uma = viagemDeTeste(titulo = "A", ida = d(1), volta = d(5))
        val outra = viagemDeTeste(titulo = "B", ida = d(10), volta = d(12))
        assertEquals(outra.id, cicloDoInicio(listOf(uma, outra), d(20), fuso)?.id)
    }
    @Test fun sobreposicaoGanhaAQueComecouAntes() {
        val antes = viagemDeTeste(titulo = "A", ida = d(1), volta = d(10))
        val depois = viagemDeTeste(titulo = "B", ida = d(3), volta = d(12))
        assertEquals(antes.id, cicloDoInicio(listOf(depois, antes), d(5), fuso)?.id)
    }
    @Test fun cicloIdDoInicioPrefereJaneiroCriadoEmDezembroAUmaEncerrada() {
        val criadoEm = Instant.parse("2026-12-15T12:00:00Z")
        val janeiro = IntervaloDeViagem(
            id = UUID.randomUUID(),
            criadoEm = criadoEm,
            intervalo = intervaloDoPeriodo("10/01 - 20/01", criadoEm, fuso),
        )
        val encerrada = IntervaloDeViagem(
            id = UUID.randomUUID(),
            criadoEm = Instant.parse("2026-11-01T12:00:00Z"),
            intervalo = LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 5),
        )
        assertEquals(janeiro.id, cicloIdDoInicio(listOf(encerrada, janeiro), LocalDate.of(2026, 12, 20)))
    }

    // cicloIdProximoDoPainel
    private fun intervaloDe(ida: LocalDate, volta: LocalDate, criadoEm: Instant = Instant.parse("2026-07-01T12:00:00Z")) =
        IntervaloDeViagem(id = UUID.randomUUID(), criadoEm = criadoEm, intervalo = ida to volta)

    @Test fun proximaDoPainelEhAQuePassaDoFimDaAtualComecandoAteDoisDiasDepois() {
        val atual = intervaloDe(d(10), d(12))
        val valida = intervaloDe(d(13), d(15))
        val longe = intervaloDe(d(16), d(18))
        assertEquals(valida.id, cicloIdProximoDoPainel(listOf(atual, valida), atual.id))
        assertEquals(valida.id, cicloIdProximoDoPainel(listOf(atual, valida, longe), atual.id))
        assertNull(cicloIdProximoDoPainel(listOf(atual, longe), atual.id))
    }
    @Test fun proximaDoPainelAceitaSobrepostaQueTerminaDepois() {
        val atual = intervaloDe(d(10), d(12))
        val sobreposta = intervaloDe(d(11), d(14))
        assertEquals(sobreposta.id, cicloIdProximoDoPainel(listOf(atual, sobreposta), atual.id))
    }
    @Test fun proximaDoPainelPrefereAQueComecaPrimeiro() {
        val atual = intervaloDe(d(10), d(12))
        val depois = intervaloDe(d(14), d(16))
        val antes = intervaloDe(d(13), d(17))
        assertEquals(antes.id, cicloIdProximoDoPainel(listOf(atual, depois, antes), atual.id))
    }
    @Test fun proximaDoPainelIgnoraContidaNaAtualESemAtual() {
        val atual = intervaloDe(d(10), d(15))
        val contida = intervaloDe(d(11), d(13))
        assertNull(cicloIdProximoDoPainel(listOf(atual, contida), atual.id))
        assertNull(cicloIdProximoDoPainel(listOf(atual, contida), null))
    }

    // ResumoViagem / DiaResumo
    @Test fun resumoDuranteCalculaDiaEGasto() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(6))
        val resumo = ResumoViagem(viagem, d(4))
        assertTrue(resumo.estado is EstadoViagem.Durante)
        assertEquals(EstadoViagem.Durante(dia = 4, de = 6), resumo.estado)
        assertEquals(6, resumo.dias.size)
        assertEquals(BigDecimal.ZERO, resumo.gastoHoje)
    }
    @Test fun resumoAntesEEncerrada() {
        val viagem = viagemDeTeste(ida = d(10), volta = d(12))
        assertEquals(EstadoViagem.Antes(5), ResumoViagem(viagem, d(5)).estado)
        assertEquals(EstadoViagem.Encerrada, ResumoViagem(viagem, d(20)).estado)
        assertEquals(EstadoViagem.SemViagem, ResumoViagem(null, d(5)).estado)
    }
    @Test fun proporcaoTemTetoDe125() {
        val dia = DiaResumo(data = d(1), gasto = BigDecimal("300"), diaria = BigDecimal("100"), ehHoje = false, futuro = false)
        assertEquals(1.25, dia.proporcao, 0.0001)
        assertTrue(dia.estourou)
        assertEquals(0, BigDecimal("200").compareTo(dia.passou))
    }

    // gruposViagens
    @Test fun gruposSeparaEOrdena() {
        val agora = viagemDeTeste(titulo = "A", ida = d(1), volta = d(10))
        val proxima1 = viagemDeTeste(titulo = "B", ida = d(20), volta = d(22))
        val proxima2 = viagemDeTeste(titulo = "C", ida = d(15), volta = d(16))
        val anterior = viagemDeTeste(titulo = "D", ida = d(1), volta = d(2))
        val grupos = gruposViagens(listOf(agora, proxima1, proxima2, anterior), agora, d(5), fuso)
        assertEquals(listOf(proxima2.id, proxima1.id), grupos.proximas.map { it.id })
        assertEquals(listOf(anterior.id), grupos.anteriores.map { it.id })
    }
    @Test fun anterioresSemDatasVaoParaOFim() {
        val agora = viagemDeTeste(titulo = "A", ida = d(1), volta = d(10))
        val comDatas = viagemDeTeste(titulo = "B", ida = d(1), volta = d(2))
        val semDatas = comDatas.copy(id = UUID.randomUUID(), dias = emptyList(), periodo = "")
        val grupos = gruposViagens(listOf(agora, semDatas, comDatas), agora, d(5), fuso)
        assertEquals(listOf(comDatas.id, semDatas.id), grupos.anteriores.map { it.id })
    }

    // EstadoEnvio.de (precedência)
    @Test fun estadoEnvioApagadoGanhaDeTudo() {
        assertEquals(
            EstadoEnvio.ApagadoEmOutroAparelho,
            EstadoEnvio.de(SyncStatus.FAILED, SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO, null),
        )
    }
    @Test fun estadoEnvioAssinaturaGanhaDoStatus() {
        assertEquals(
            EstadoEnvio.AguardandoAssinatura,
            EstadoEnvio.de(SyncStatus.PENDING, null, SyncEngine.ERRO_ASSINATURA_NECESSARIA),
        )
    }
    @Test fun estadoEnvioPeloStatus() {
        assertEquals(EstadoEnvio.Enviado, EstadoEnvio.de(SyncStatus.SYNCED, null, null))
        assertEquals(EstadoEnvio.Aguardando, EstadoEnvio.de(SyncStatus.PENDING, null, null))
        assertEquals(EstadoEnvio.Falhou("x"), EstadoEnvio.de(SyncStatus.FAILED, "x", null))
    }
    @Test fun estadoEnvioDo404DoPutMostraAFraseSimples() {
        val estado = EstadoEnvio.de(SyncStatus.FAILED, SyncEngine.ERRO_GASTO_NAO_ENCONTRADO, null)

        assertEquals(EstadoEnvio.Falhou("Não foi possível enviar o gasto. Vamos tentar de novo."), estado)
        assertEquals("Não foi possível enviar o gasto. Vamos tentar de novo.", estado.detalhe)
    }

    /** P4: "parou de enviar" fica entre a assinatura e o `syncStatus`, com alerta, a frase e sem detalhe. */
    @Test fun estadoEnvioParouDeEnviar() {
        val estado = EstadoEnvio.de(SyncStatus.FAILED, SyncEngine.ERRO_PAROU_DE_ENVIAR, null)
        assertEquals(EstadoEnvio.ParouDeEnviar, estado)
        assertEquals(EstadoEnvio.SimboloEnvio.ALERTA, estado.simbolo)
        assertEquals("Não foi possível enviar este gasto", estado.rotulo)
        assertEquals("Não foi possível enviar este gasto", estado.rotuloAcessivel)
        assertEquals(null, estado.detalhe)
        // Só com `failed`: o marcador com outro status não para.
        assertEquals(EstadoEnvio.Aguardando, EstadoEnvio.de(SyncStatus.PENDING, SyncEngine.ERRO_PAROU_DE_ENVIAR, null))
        // A assinatura e o "apagado em outro aparelho" vêm antes.
        assertEquals(
            EstadoEnvio.AguardandoAssinatura,
            EstadoEnvio.de(SyncStatus.FAILED, SyncEngine.ERRO_PAROU_DE_ENVIAR, SyncEngine.ERRO_ASSINATURA_NECESSARIA),
        )
    }

    // Textos de contagem
    @Test fun textosDePendencias() {
        assertEquals("1 alteração aguardando envio", textoAlteracoesAguardando(1))
        assertEquals("3 alterações aguardando envio", textoAlteracoesAguardando(3))
        assertEquals("1 gasto sem foto", textoGastosSemFoto(1))
        assertEquals("2 gastos sem foto", textoGastosSemFoto(2))
    }

    // semComprovante do resumo (§7.1.2)
    @Test fun resumoContaSemComprovante() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(2))
        val dia = viagem.dias.first()
        val comGasto = viagem.copy(
            dias = listOf(
                dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id, comComprovante = false))),
            ),
        )
        assertEquals(1, ResumoViagem(comGasto, d(1)).semComprovante.size)
    }
}
