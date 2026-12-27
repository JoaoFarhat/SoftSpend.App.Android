package br.com.softspend.app.models

import br.com.softspend.app.services.LimiteValor
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `LancamentoGastoTests` do iOS (a parte sem foto) e os casos do §9.5 de
 * `docs/telas-android.md` que são lógica pura: `podeSalvar`, teto do valor,
 * `diasValidos` com duplicata, `diaDeHoje` e a faixa da diária.
 */
class LancamentoGastoTest {

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun dec(s: String) = BigDecimal(s)

    private fun assertValor(esperado: String, obtido: BigDecimal) =
        assertEquals("esperado $esperado, veio $obtido", 0, dec(esperado).compareTo(obtido))

    private fun valor(texto: String) = RascunhoGasto(valorTexto = texto).valor

    /** Rascunho que já pode salvar: descrição, valor e dia. */
    private fun valido() = RascunhoGasto(titulo = "Almoço", valorTexto = "10,00", diaId = UUID.randomUUID())

    // region iOS: LancamentoGastoTests

    /** O teclado decimal digita "." em aparelhos em inglês e "," em pt-BR. */
    @Test fun valorAceitaPontoEVirgula() {
        assertValor("43.10", valor("43.10"))
        assertValor("43.10", valor("43,10"))
        assertValor("43.1", valor("43.1"))
        assertValor("1234.56", valor("1.234,56"))
        assertValor("1183", valor("R$ 1.183"))
    }

    @Test fun valorColadoNoFormatoAmericanoEntraInteiro() {
        assertValor("1234.56", RascunhoGasto().comValor("1,234.56").valorDigitado)
    }

    @Test fun valorArredondaEInvalidoVale0() {
        assertValor("12.35", valor("12,345"))
        assertValor("0", valor(""))
        assertValor("0", valor("abc"))
    }

    /** Título só com espaços ou quebra de linha não libera o Salvar (o servidor devolveria 422). */
    @Test fun tituloSoComEspacosOuQuebraDeLinhaNaoLiberaSalvar() {
        val r = valido()
        assertFalse(r.copy(titulo = "\n").podeSalvar)
        assertFalse(r.copy(titulo = "  ").podeSalvar)
        assertFalse(r.copy(titulo = " \n ").podeSalvar)
        assertTrue(r.copy(titulo = "Almoço").podeSalvar)
    }

    @Test fun valorNoTetoDoServidorLiberaSalvar() {
        val r = valido().copy(valorTexto = "99.999.999,99")
        assertTrue(r.podeSalvar)
        assertNull(r.erroValor)
    }

    @Test fun valorAcimaDoTetoDoServidorBloqueiaEAvisa() {
        val r = valido().copy(valorTexto = "100.000.000,00")
        assertFalse(r.podeSalvar)
        assertEquals("O valor máximo é R$ 99.999.999,99", r.erroValor)
    }

    @Test fun valorEmReaisAcimaDoTetoOriginalAvisaOTetoEmReais() {
        val r = valido().copy(valorTexto = "99.999.999.999,99")
        assertTrue(r.valorDigitado > LimiteValor.MAXIMO_ORIGINAL)
        assertFalse(r.podeSalvar)
        assertEquals(LimiteValor.MENSAGEM, r.erroValor)
    }

    @Test fun valorOriginalAcimaDoTetoDoServidorBloqueiaEAvisa() {
        val r = RascunhoGasto(
            moeda = "COP",
            valorTexto = "12.000.000.000",
            cotacaoTexto = "0,0014",
            titulo = "x",
            diaId = UUID.randomUUID(),
        )
        assertTrue("o valor em reais segue abaixo do teto", r.valor <= LimiteValor.MAXIMO)
        assertFalse(r.podeSalvar)
        assertEquals("O valor máximo é 9.999.999.999,99", r.erroValor)
    }

    @Test fun valorOriginalNoTetoDoServidorLiberaSalvar() {
        val r = valido().copy(
            moeda = "COP",
            valorTexto = "9.999.999.999,99",
            cotacaoTexto = "0,0001",
        )
        assertTrue(r.podeSalvar)
        assertNull(r.erroValor)
    }

    @Test fun valorDe16CaracteresAcimaDoTetoAvisa() {
        val r = RascunhoGasto().comValor("1.000.000.000,00")
        assertEquals(LimiteValor.MENSAGEM, r.erroValor)
    }

    @Test fun textoDeValorComMaisDe24CaracteresAvisaOTeto() {
        val r = RascunhoGasto().comValor("9".repeat(25))
        assertEquals(LimiteValor.MENSAGEM, r.erroValor)
    }

    // endregion

    // region §9.5: podeSalvar em cada combinação

    @Test fun podeSalvarExigeDescricaoValorDiaENaoSalvando() {
        assertTrue(valido().podeSalvar)
        assertFalse("descrição vazia", valido().copy(titulo = "").podeSalvar)
        assertFalse("valor 0", valido().copy(valorTexto = "0").podeSalvar)
        assertFalse("valor inválido", valido().copy(valorTexto = "abc").podeSalvar)
        assertFalse("acima do teto", valido().copy(valorTexto = "100000000").podeSalvar)
        assertFalse("sem dia", valido().copy(diaId = null).podeSalvar)
        assertFalse("salvando", valido().copy(salvando = true).podeSalvar)
    }

    @Test fun iniciarSalvamentoSoUmaVez() {
        val primeiro = valido().iniciarSalvamento()
        assertTrue(primeiro!!.salvando)
        assertNull("o segundo toque é ignorado", primeiro.iniciarSalvamento())
        assertNull("sem poder salvar não inicia", RascunhoGasto().iniciarSalvamento())
    }

    @Test fun tituloCortaEm100EMarcaEditado() {
        val r = RascunhoGasto().comTitulo("a".repeat(150))
        assertEquals(100, r.titulo.length)
        assertTrue(RascunhoGasto.Campo.TITULO in r.camposEditados)
        assertTrue(RascunhoGasto.Campo.VALOR in r.comValor("1").camposEditados)
        assertTrue(RascunhoGasto.Campo.CATEGORIA in r.comCategoria(Categoria.LAZER).camposEditados)
    }

    @Test fun editarComecaPeloGastoSalvo() {
        val diaId = UUID.randomUUID()
        val gasto = gastoDeTeste(titulo = "Táxi", valor = dec("1183.5"), diaId = diaId)
        val r = RascunhoGasto.editando(gasto, d(5))
        assertTrue(r.editando)
        assertEquals("Táxi", r.titulo)
        assertEquals("1.183,50", r.valorTexto)
        assertEquals(diaId, r.diaId)
        assertValor("1183.5", r.valorOriginal)
        assertEquals(d(5), r.dataOriginal)
    }

    @Test fun copiarComecaComoGastoNovoSemCamposEditados() {
        val gasto = gastoDeTeste(
            titulo = "Táxi", valor = dec("1183.5"), diaId = UUID.randomUUID(), categoria = Categoria.TRANSPORTE,
        )
        val r = RascunhoGasto.copiando(gasto)
        assertFalse(r.editando)
        assertNull(r.gastoId)
        assertNull(r.diaId)
        assertTrue(r.camposEditados.isEmpty())
        assertEquals("Táxi", r.titulo)
        assertEquals("1.183,50", r.valorTexto)
        assertEquals(Categoria.TRANSPORTE, r.categoria)
    }

    @Test fun copiarDeOutraMoedaCopiaMoedaEValorOriginalSemCotacao() {
        val gasto = gastoDeTeste(
            titulo = "Jantar", valor = dec("77.63"), diaId = UUID.randomUUID(),
        ).copy(moedaOriginal = "EUR", valorOriginal = dec("12.50"), cotacao = dec("6.21"))

        val r = RascunhoGasto.copiando(gasto)

        assertEquals("EUR", r.moeda)
        assertEquals("12,50", r.valorTexto)
        assertEquals("", r.cotacaoTexto)
        assertFalse(r.cotacaoFixada)
    }

    // endregion

    // region diasValidos / diaDeHoje

    @Test fun diasValidosComDuplicataAntigaFicaODoServidor() {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val dia2 = base.dias[1]
        val copiaLocal = dia2.copy(id = UUID.randomUUID(), backendId = null)
        val doServidor = dia2.copy(backendId = 22L)
        val viagem = base.copy(dias = listOf(base.dias[0], copiaLocal, doServidor, base.dias[2]))

        val dias = diasValidos(viagem)
        assertEquals(listOf(d(1), d(2), d(3)), dias.map { it.data })
        assertEquals(doServidor.id, dias[1].id)
    }

    @Test fun diasValidosSemBackendIdFicaOQueTemMaisGastos() {
        val base = viagemDeTeste(ida = d(1), volta = d(1))
        val vazio = base.dias[0]
        val comGastos = vazio.copy(id = UUID.randomUUID(), gastos = listOf(gastoDeTeste(diaId = vazio.id)))
        val dias = diasValidos(base.copy(dias = listOf(vazio, comGastos)))
        assertEquals(comGastos.id, dias.single().id)
    }

    @Test fun diaDeHojeSenaoOPrimeiro() {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10))
        assertEquals(d(5), diaDeHoje(viagem, d(5))?.data)
        assertEquals(d(1), diaDeHoje(viagem, d(20))?.data)
        assertNull(diaDeHoje(null, d(5)))
    }

    @Test fun diaComSemanaSemFeira() {
        assertEquals("Quinta, 23/07", diaComSemana(d(23)))
        assertEquals("Domingo, 26/07", diaComSemana(d(26)))
    }

    // endregion

    // region Faixa da diária (§7.5)

    /** Viagem de 1 a 10/07, diária 450, com R$ 100 já gastos no dia 5. */
    private fun viagemComGastoNoDia5(): Pair<Viagem, Gasto> {
        val base = viagemDeTeste(ida = d(1), volta = d(10))
        val dia5 = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(valor = dec("100"), diaId = dia5.id)
        return base.copy(dias = base.dias.map { if (it.id == dia5.id) it.copy(gastos = listOf(gasto)) else it }) to gasto
    }

    @Test fun faixaSobraDepoisDesteHoje() {
        val (viagem, _) = viagemComGastoNoDia5()
        val faixa = faixaDaDiaria(viagem, d(5), RascunhoGasto(valorTexto = "50"), d(5))
        assertTrue(faixa is FaixaDiaria.Sobra)
        assertValor("300", (faixa as FaixaDiaria.Sobra).valor)
    }

    @Test fun faixaPassaDaDiaria() {
        val (viagem, _) = viagemComGastoNoDia5()
        val faixa = faixaDaDiaria(viagem, d(5), RascunhoGasto(valorTexto = "400"), d(5))
        assertTrue(faixa is FaixaDiaria.Passa)
        assertValor("50", (faixa as FaixaDiaria.Passa).valor)
    }

    /** Na edição, o valor antigo já está no total de hoje: desconta `valorOriginal`. */
    @Test fun faixaNaEdicaoDescontaOValorOriginalDeHoje() {
        val (viagem, gasto) = viagemComGastoNoDia5()
        val r = RascunhoGasto.editando(gasto, d(5)).comValor("120")
        val faixa = faixaDaDiaria(viagem, d(5), r, d(5)) as FaixaDiaria.Sobra
        // 450 − 100 já gastos − (120 − 100) = 330.
        assertValor("330", faixa.valor)
    }

    /** Gasto de outro dia trazido para hoje: nada a descontar. */
    @Test fun faixaNaEdicaoDeOutroDiaNaoDesconta() {
        val (viagem, _) = viagemComGastoNoDia5()
        val deOutroDia = gastoDeTeste(valor = dec("100"), diaId = viagem.dias[3].id)
        val r = RascunhoGasto.editando(deOutroDia, d(4)).comValor("120")
        val faixa = faixaDaDiaria(viagem, d(5), r, d(5)) as FaixaDiaria.Sobra
        assertValor("230", faixa.valor)
    }

    @Test fun faixaSoDuranteASViagemESoNoDiaDeHoje() {
        val (viagem, _) = viagemComGastoNoDia5()
        val r = RascunhoGasto(valorTexto = "50")
        assertNull("outro dia", faixaDaDiaria(viagem, d(5), r, d(6)))
        assertNull("sem dia", faixaDaDiaria(viagem, d(5), r, null))
        assertNull("antes da viagem", faixaDaDiaria(viagem, LocalDate.of(2026, 6, 30), r, LocalDate.of(2026, 6, 30)))
        assertNull("depois da viagem", faixaDaDiaria(viagem, d(20), r, d(20)))
    }

    @Test fun sobraDepoisELivreHojeMenosOValor() {
        val (viagem, _) = viagemComGastoNoDia5()
        assertValor("-10", sobraDepois(dec("360"), ResumoViagem(viagem, d(5))))
    }

    // endregion
}
