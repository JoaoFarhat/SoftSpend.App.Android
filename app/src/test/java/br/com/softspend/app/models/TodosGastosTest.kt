package br.com.softspend.app.models

import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §9.7 de `docs/telas-android.md` (a lógica pura de Todos os gastos):
 * `secoesTodosGastos`, `FiltroGastos`, `contagemSemComprovante`, os textos do
 * cabeçalho e a frase da linha compacta.
 */
class TodosGastosTest {

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun dec(s: String) = BigDecimal(s)

    /**
     * Viagem de 21 a 23/07 (diária 450): no dia 21 "Café" (sem foto) e
     * "Táxi"; no dia 23 "Almoço" 300 e "Jantar" 188 (passa 38); dia 22 vazio.
     */
    private fun viagem(): Viagem {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(21), volta = d(23))
        val (d21, d22, d23) = base.dias
        return base.copy(
            dias = listOf(
                d21.copy(
                    gastos = listOf(
                        gastoDeTeste(titulo = "Café", valor = dec("12"), diaId = d21.id, comComprovante = false,
                            criadoEm = Instant.parse("2026-07-21T11:00:00Z")),
                        gastoDeTeste(titulo = "Táxi", valor = dec("40"), diaId = d21.id,
                            criadoEm = Instant.parse("2026-07-21T15:00:00Z")).copy(categoria = Categoria.TRANSPORTE),
                    ),
                ),
                d22,
                d23.copy(
                    gastos = listOf(
                        gastoDeTeste(titulo = "Almoço", valor = dec("300"), diaId = d23.id,
                            criadoEm = Instant.parse("2026-07-23T15:00:00Z")),
                        gastoDeTeste(titulo = "Jantar", valor = dec("188"), diaId = d23.id, comComprovante = false,
                            criadoEm = Instant.parse("2026-07-23T23:00:00Z")),
                    ),
                ),
            ),
        )
    }

    private fun viagemComUmGasto(titulo: String): Viagem {
        val base = viagem()
        val dia = base.dias.first()
        return base.copy(dias = listOf(dia.copy(gastos = listOf(dia.gastos.first().copy(titulo = titulo)))))
    }

    private fun titulosDaBusca(viagem: Viagem, termo: String): List<String> =
        secoesTodosGastos(viagem, FiltroGastos.Todos, termo).flatMap { it.gastos }.map { it.titulo }

    @Test fun secoesDoMaisRecenteAoMaisAntigoSemDiaVazio() {
        val secoes = secoesTodosGastos(viagem(), FiltroGastos.Todos, "")
        assertEquals(listOf(d(23), d(21)), secoes.map { it.data })
        // Dentro do dia, do gasto mais recente ao mais antigo.
        assertEquals(listOf("Jantar", "Almoço"), secoes[0].gastos.map { it.titulo })
        assertEquals(listOf("Táxi", "Café"), secoes[1].gastos.map { it.titulo })
    }

    /** O total do cabeçalho é do dia inteiro, não só do que passou no filtro. */
    @Test fun totalDoDiaEDoDiaInteiroNaoSoDoFiltrado() {
        val secoes = secoesTodosGastos(viagem(), FiltroGastos.SemComprovante, "")
        assertEquals(listOf("Jantar"), secoes[0].gastos.map { it.titulo })
        assertEquals(0, dec("488").compareTo(secoes[0].total))
        assertEquals(0, dec("52").compareTo(secoes[1].total))
    }

    @Test fun secaoSemGastoFiltradoSome() {
        val secoes = secoesTodosGastos(viagem(), FiltroGastos.PorCategoria(Categoria.TRANSPORTE), "")
        assertEquals(listOf(d(21)), secoes.map { it.data })
        assertEquals(listOf("Táxi"), secoes.single().gastos.map { it.titulo })
    }

    /** A remoção pendente do comprovante já chega como `comprovanteAnexado = false` e conta como sem foto. */
    @Test fun filtroSemComprovanteContaRemocaoPendente() {
        val semFoto = secoesTodosGastos(viagem(), FiltroGastos.SemComprovante, "").flatMap { it.gastos }
        assertEquals(setOf("Café", "Jantar"), semFoto.map { it.titulo }.toSet())
        assertEquals(2, contagemSemComprovante(viagem()))
        assertEquals(0, contagemSemComprovante(null))
    }

    @Test fun temComprovanteValidoDescontaARemocaoPendente() {
        val comUrl = GastosDia(diaId = java.util.UUID.randomUUID(), valor = dec("1"), titulo = "x", categoria = Categoria.OUTROS)
            .copy(comprovanteUrl = "https://x/y.jpg")
        assertTrue(comUrl.temComprovanteValido)
        assertFalse(comUrl.copy(comprovanteParaRemover = true).temComprovanteValido)
    }

    @Test fun buscaIgnoraAcentoMaiusculaEEspacosNasPontas() {
        assertEquals(listOf("Café"), secoesTodosGastos(viagem(), FiltroGastos.Todos, "  CAFE ").flatMap { it.gastos }.map { it.titulo })
        assertEquals(listOf("Táxi"), secoesTodosGastos(viagem(), FiltroGastos.Todos, "taxi").flatMap { it.gastos }.map { it.titulo })
        assertTrue(secoesTodosGastos(viagem(), FiltroGastos.Todos, "hotel").isEmpty())
        assertTrue(tituloContem("Pão de Açúcar", "acucar"))
    }

    @Test fun buscaCasaTituloEmNfd() {
        val titulo = "Cafe\u0301"
        val viagem = viagemComUmGasto(titulo)

        assertEquals(listOf(titulo), titulosDaBusca(viagem, "café"))
        assertEquals(listOf(titulo), titulosDaBusca(viagem, "CAFE"))
        assertTrue(tituloContem(titulo, "café"))
        assertTrue(tituloContem(titulo, "CAFE"))
    }

    @Test fun buscaComTermoSoDeEspacosMostraTodosOsGastos() {
        val v = viagem()
        assertEquals(4, titulosDaBusca(v, "").size)
        assertEquals(titulosDaBusca(v, ""), titulosDaBusca(v, "   "))
    }

    @Test fun buscaComAcentoCasaTituloSemAcentoEViceVersa() {
        val acentuado = "Açaí"

        assertEquals(listOf("acai"), titulosDaBusca(viagemComUmGasto("acai"), acentuado))
        assertEquals(listOf(acentuado), titulosDaBusca(viagemComUmGasto(acentuado), "acai"))
        assertTrue(tituloContem("acai", acentuado))
        assertTrue(tituloContem(acentuado, "acai"))
    }

    @Test fun cabecalhoComEstouro() {
        val secao = secoesTodosGastos(viagem(), FiltroGastos.Todos, "").first()
        assertEquals("Quinta, 23", secao.titulo)
        assertEquals("488,00 de 450", secao.textoGasto)
        assertEquals("+38", secao.textoPassou)
        assertEquals("Quinta, 23: R$ 488,00 de R$ 450, passou R$ 38", secao.rotuloAcessivel)
    }

    @Test fun cabecalhoSemEstouro() {
        val secao = secoesTodosGastos(viagem(), FiltroGastos.Todos, "")[1]
        assertNull(secao.textoPassou)
        assertEquals("Terça, 21: R$ 52,00 de R$ 450", secao.rotuloAcessivel)
    }

    @Test fun semDiariaNaoHaEstouro() {
        val secao = SecaoGastosDia(d(21), dec("10"), BigDecimal.ZERO, emptyList())
        assertFalse(secao.estourou)
    }

    @Test fun filtroIdaEVoltaPelaRota() {
        assertEquals(FiltroGastos.Todos, FiltroGastos.daRota("todos"))
        assertEquals(FiltroGastos.Todos, FiltroGastos.daRota(null))
        assertEquals(FiltroGastos.SemComprovante, FiltroGastos.daRota("sem_comprovante"))
        assertEquals(FiltroGastos.PorCategoria(Categoria.LAZER), FiltroGastos.daRota("categoria:LAZER"))
        assertEquals(FiltroGastos.Todos, FiltroGastos.daRota("categoria:NAO_EXISTE"))
        for (f in listOf(FiltroGastos.Todos, FiltroGastos.SemComprovante, FiltroGastos.PorCategoria(Categoria.COMPRAS))) {
            assertEquals(f, FiltroGastos.daRota(f.naRota))
        }
    }

    @Test fun subtituloComCidadeEPeriodo() {
        assertEquals("Cuiabá · 21 a 23 de julho", subtituloViagem(viagem(), java.time.ZoneId.of("America/Sao_Paulo")))
    }

    @Test fun linhaCompactaUmaFraseSo() {
        val jantar = viagem().dias[2].gastos[1]
        assertEquals("Jantar, Alimentação, R$ 188,00, falta a foto", rotuloAcessivelLinhaCompacta(jantar))
        val aguardando = jantar.copy(syncStatus = SyncStatus.PENDING, comprovanteAnexado = true)
        assertEquals("Jantar, Alimentação, R$ 188,00, Aguardando envio", rotuloAcessivelLinhaCompacta(aguardando))
    }

    @Test fun semViagemNaoHaSecoes() {
        assertTrue(secoesTodosGastos(null, FiltroGastos.Todos, "").isEmpty())
    }
}
