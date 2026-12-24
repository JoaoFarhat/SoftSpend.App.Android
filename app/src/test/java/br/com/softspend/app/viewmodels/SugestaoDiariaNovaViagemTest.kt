package br.com.softspend.app.viewmodels

import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SugestaoDiariaNovaViagemTests.swift` do iOS sobre o estado puro da linha:
 * texto, regras de visibilidade e o "Usar" passando pela `editarDiaria`.
 */
class SugestaoDiariaNovaViagemTest {

    private val hoje: LocalDate = LocalDate.of(2026, 7, 20)

    private fun d(n: Int): LocalDate = LocalDate.of(2026, 7, n)
    private fun dec(s: String) = BigDecimal(s)

    private fun assertValor(esperado: String, atual: BigDecimal?) {
        assertTrue("esperava $esperado, veio $atual", atual != null && dec(esperado).compareTo(atual) == 0)
    }

    /**
     * Viagem encerrada com [totalGasto] gravado. [gastoNoAparelho] é a soma
     * viva local; menor que [totalGasto] monta a leitura incompleta.
     */
    private fun viagem(
        titulo: String = "V",
        ida: LocalDate,
        volta: LocalDate,
        totalGasto: BigDecimal,
        gastoNoAparelho: BigDecimal = totalGasto,
    ): Viagem {
        val base = viagemDeTeste(titulo = titulo, ida = ida, volta = volta, diaria = dec("100"))
            .copy(gastoTotal = totalGasto)
        return base.copy(
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice == 0) dia.copy(gastos = listOf(gastoDeTeste(valor = gastoNoAparelho, diaId = dia.id))) else dia
            },
        )
    }

    /** Dois dias, R$ 300 somados: R$ 200 da dona e R$ 100 de outra convidada. */
    private fun viagemDeConvidadoComGastosDeOutrasContas(ida: LocalDate, volta: LocalDate): Viagem {
        val base = viagemDeTeste(titulo = "Convidada", ida = ida, volta = volta, diaria = dec("100")).copy(
            gastoTotal = dec("300"),
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
                MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO),
            ),
        )
        return base.copy(
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice != 0) return@mapIndexed dia
                dia.copy(
                    gastos = listOf(
                        gastoDeTeste(valor = dec("200"), diaId = dia.id).copy(lancadoPor = "dono-1"),
                        gastoDeTeste(valor = dec("100"), diaId = dia.id).copy(lancadoPor = "conv-2"),
                    ),
                )
            },
        )
    }

    private fun formulario(): FormularioViagem =
        FormularioViagem.novo(ida = d(20), volta = d(25), hoje = d(20))

    private fun carregada(vararg viagens: Viagem): SugestaoDiariaNovaViagem =
        SugestaoDiariaNovaViagem().also { it.carregar(viagens.toList(), hoje) }

    @Test fun textoDaLinhaComDuasViagens() {
        val v150 = viagem(ida = d(1), volta = d(2), totalGasto = dec("300"))
        val v200 = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        val sugestao = carregada(v150, v200)

        assertValor("175", sugestao.diaria)
        assertEquals(
            "Nas suas últimas viagens: R$ 175 por dia",
            sugestao.texto(criando = true, diariaTexto = ""),
        )
    }

    @Test fun viagemDeConvidadoFicaForaDaSugestaoMesmoComGastosDeOutrasContas() {
        val convidada = viagemDeConvidadoComGastosDeOutrasContas(ida = d(1), volta = d(2))
        val outra = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        assertEquals(PapelNaViagem.CONVIDADO, convidada.papel)
        assertEquals(
            setOf("dono-1", "conv-2"),
            convidada.dias.flatMap { it.gastos }.mapNotNull { it.lancadoPor }.toSet(),
        )

        // Com uma viagem sua e uma de convidado sobra só uma da conta: menos de 2, sem sugestão.
        assertNull(carregada(convidada, outra).diaria)

        // Médias 200 e 300 das suas; a de convidado (150) não vira a mediana 200.
        val terceira = viagem(ida = d(7), volta = d(8), totalGasto = dec("600"))
        assertValor("250", carregada(convidada, outra, terceira).diaria)
    }

    @Test fun arredondaParaCimaAoMultiploDeCinco() {
        val v100 = viagem(ida = d(1), volta = d(2), totalGasto = dec("200"))
        val v102 = viagem(ida = d(4), volta = d(5), totalGasto = dec("204"))

        // Mediana 101; a sugestão sobe para o múltiplo de R$ 5 seguinte.
        assertValor("105", carregada(v100, v102).diaria)
    }

    @Test fun viagemComGastosFaltandoNaoRebaixaASugestao() {
        val completa100 = viagem(ida = d(1), volta = d(2), totalGasto = dec("200"))
        val completa110 = viagem(ida = d(4), volta = d(5), totalGasto = dec("220"))
        // Soma local 10 contra 500 gravados: média 5/dia, que derrubaria a mediana.
        val faltando = viagem(
            ida = d(8), volta = d(9), totalGasto = dec("500"), gastoNoAparelho = dec("10"),
        )

        assertValor("105", carregada(completa100, completa110, faltando).diaria)
    }

    @Test fun someComMenosDeDuasViagens() {
        val unica = viagem(ida = d(1), volta = d(2), totalGasto = dec("200"))

        assertNull(carregada().diaria)
        assertNull(carregada(unica).diaria)
        assertNull(carregada(unica).texto(criando = true, diariaTexto = ""))
    }

    @Test fun erroDeLeituraEscondeASugestao() = runTest {
        val sugestao = SugestaoDiariaNovaViagem()
        var leituras = 0

        sugestao.carregar(hoje) {
            leituras++
            throw IllegalStateException("banco")
        }

        assertEquals(1, leituras)
        assertNull(sugestao.diaria)
        assertNull(sugestao.texto(criando = true, diariaTexto = ""))
    }

    @Test fun cancelamentoDaLeituraERelancado() = runTest {
        val sugestao = SugestaoDiariaNovaViagem()
        var relancou = false

        try {
            sugestao.carregar(hoje) { throw CancellationException() }
        } catch (e: CancellationException) {
            relancou = true
        }

        assertTrue(relancou)
    }

    @Test fun someNaEdicaoEComADiariaJaPreenchida() {
        val v150 = viagem(ida = d(1), volta = d(2), totalGasto = dec("300"))
        val v200 = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        val sugestao = carregada(v150, v200)

        assertTrue(sugestao.visivel(criando = true, diariaTexto = ""))
        assertNull(sugestao.texto(criando = false, diariaTexto = ""))
        assertNull(sugestao.texto(criando = true, diariaTexto = "200"))
    }

    @Test fun usarPreenchePelaEditarDiariaEOTotalAcompanhaAsDatas() {
        val v150 = viagem(ida = d(1), volta = d(2), totalGasto = dec("300"))
        val v200 = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        val sugestao = carregada(v150, v200)
        var form = formulario()

        form = sugestao.usar(form)

        assertEquals(FormularioViagem.Campo.DIARIA, form.ultimoEditado)
        assertValor("175", form.diaria)
        assertValor("1050", form.total) // 20 a 25/07: 6 dias
        assertTrue(sugestao.usada)
        assertNull(sugestao.texto(criando = true, diariaTexto = form.diariaTexto))

        form = form.mudarVolta(d(28))
        assertValor("175", form.diaria)
        assertValor("1575", form.total) // 9 dias

        // Depois do "Usar" a linha não volta, mesmo apagando o campo.
        form = form.editarDiaria("")
        assertFalse(sugestao.visivel(criando = true, diariaTexto = form.diariaTexto))
        assertNull(sugestao.texto(criando = true, diariaTexto = form.diariaTexto))
    }

    @Test fun usarNaoSobrescreveDiariaDigitada() {
        val v150 = viagem(ida = d(1), volta = d(2), totalGasto = dec("300"))
        val v200 = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        val sugestao = carregada(v150, v200)
        val form = formulario().editarDiaria("200")

        val depois = sugestao.usar(form)

        assertValor("200", depois.diaria)
        assertEquals("200", depois.diariaTexto)
        assertFalse(sugestao.usada)
    }

    @Test fun nadaEPreenchidoSemToque() {
        val v150 = viagem(ida = d(1), volta = d(2), totalGasto = dec("300"))
        val v200 = viagem(ida = d(4), volta = d(5), totalGasto = dec("400"))
        val sugestao = carregada(v150, v200)
        val form = formulario()

        assertEquals(
            "Nas suas últimas viagens: R$ 175 por dia",
            sugestao.texto(criando = true, diariaTexto = form.diariaTexto),
        )
        assertEquals("", form.diariaTexto)
        assertEquals("", form.totalTexto)
        assertNull(form.ultimoEditado)
    }
}
