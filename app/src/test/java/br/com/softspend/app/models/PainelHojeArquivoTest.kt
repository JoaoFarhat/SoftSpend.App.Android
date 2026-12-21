package br.com.softspend.app.models

import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * O arquivo do resumo do widget (§7.2 de docs/paridade-android.md): conteúdo
 * ilegível vira `null` sem lançar (o app regrava no próximo ciclo), a
 * gravação não deixa `.tmp` para trás e o `apagar` diz se havia algo.
 */
class PainelHojeArquivoTest {

    @get:Rule val pasta = TemporaryFolder()

    private val arquivo: File get() = File(pasta.root, PainelHoje.NOME_ARQUIVO)

    private fun painel(gastoHoje: String = "96", total: String? = null, proxima: ViagemDoPainel? = null) = PainelHoje(
        userId = "u1",
        cicloId = UUID.fromString("3f7c0e1a-0000-4000-8000-000000000001"),
        cidade = "Cuiabá, MT",
        diaria = BigDecimal("180"),
        total = total?.let { BigDecimal(it) },
        dias = listOf(
            DiaPainel(LocalDate.of(2026, 7, 10), BigDecimal.ZERO),
            DiaPainel(LocalDate.of(2026, 7, 11), BigDecimal(gastoHoje)),
        ),
        proxima = proxima,
    )

    @Test fun semArquivoLeNull() {
        assertNull(PainelHoje.ler(arquivo))
    }

    @Test fun arquivoCorrompidoLeNull() {
        arquivo.writeText("{\"versao\":1,\"userId\":")
        assertNull(PainelHoje.ler(arquivo))
    }

    @Test fun campoMalformadoLeNull() {
        PainelHoje.gravar(painel(), arquivo)
        arquivo.writeText(arquivo.readText().replace("\"180\"", "\"cento e oitenta\""))
        assertNull(PainelHoje.ler(arquivo))
    }

    @Test fun arquivoDeVersao2LeNull() {
        PainelHoje.gravar(painel(), arquivo)
        arquivo.writeText(arquivo.readText().replace("\"versao\":1", "\"versao\":2"))
        assertNull(PainelHoje.ler(arquivo))
    }

    @Test fun arquivoAntigoSemTotalEhLidoSemPrevisao() {
        arquivo.writeText(
            "{\"versao\":1,\"userId\":\"u1\",\"cicloId\":\"3f7c0e1a-0000-4000-8000-000000000001\"," +
                "\"cidade\":\"Cuiabá, MT\",\"diaria\":\"180\",\"dias\":[" +
                "{\"data\":\"2026-07-10\",\"gasto\":\"0\"}," +
                "{\"data\":\"2026-07-11\",\"gasto\":\"96\"}]}",
        )

        val lido = PainelHoje.ler(arquivo)!!
        assertNull(lido.total)
        val fuso = ZoneId.of("America/Sao_Paulo")
        val situacao = lido.situacao(LocalDate.of(2026, 7, 11).atStartOfDay(fuso).toInstant(), fuso)
        assertTrue(situacao is SituacaoHoje.Durante)
        assertNull((situacao as SituacaoHoje.Durante).saldoPrevisto)
    }

    @Test fun idaEVoltaDoJsonComTotal() {
        val painel = painel(total = "540.50")
        PainelHoje.gravar(painel, arquivo)

        assertEquals(painel, PainelHoje.ler(arquivo))
        assertTrue(arquivo.readText(), arquivo.readText().contains("\"total\":\"540.50\""))
    }

    @Test fun idaEVoltaDoJsonComProxima() {
        val proxima = ViagemDoPainel(
            cicloId = UUID.fromString("3f7c0e1a-0000-4000-8000-000000000002"),
            cidade = "Campo Grande, MS",
            diaria = BigDecimal("200"),
            total = BigDecimal("600"),
            dias = listOf(DiaPainel(LocalDate.of(2026, 7, 12), BigDecimal.ZERO)),
        )
        val painel = painel(proxima = proxima)

        PainelHoje.gravar(painel, arquivo)

        assertEquals(painel, PainelHoje.ler(arquivo))
        assertTrue(arquivo.readText(), arquivo.readText().contains("\"proxima\""))
    }

    @Test fun totalEntraNaIgualdadePorValor() {
        assertEquals(painel(total = "540"), painel(total = "540.00"))
        assertFalse(painel(total = "540") == painel(total = null))
        assertFalse(painel(total = "540") == painel(total = "541"))
    }

    @Test fun arquivoAcimaDe256KBLeNull() {
        PainelHoje.gravar(painel(), arquivo)
        // JSON válido, só que grande demais: um campo a mais, ignorado na leitura.
        val grande = arquivo.readText().dropLast(1) + ",\"sobra\":\"" + "x".repeat(256 * 1024) + "\"}"
        arquivo.writeText(grande)
        assertTrue(arquivo.length() > PainelHoje.TAMANHO_MAXIMO)
        assertNull(PainelHoje.ler(arquivo))
    }

    @Test fun gravacaoNaoDeixaTmp() {
        assertTrue(PainelHoje.gravar(painel(), arquivo))
        assertTrue(PainelHoje.gravar(painel(gastoHoje = "120"), arquivo))
        assertEquals(listOf(PainelHoje.NOME_ARQUIVO), pasta.root.list()!!.toList())
    }

    /** O mesmo valor com outra escala (`96` e `96.00`) não conta como mudança. */
    @Test fun mesmaQuantiaComOutraEscalaNaoMuda() {
        assertTrue(PainelHoje.gravar(painel(gastoHoje = "96"), arquivo))
        assertFalse(PainelHoje.gravar(painel(gastoHoje = "96.00"), arquivo))
    }

    /** Por cima de um arquivo ilegível, a gravação vale como mudança e conserta o arquivo. */
    @Test fun gravarPorCimaDeArquivoIlegivel() {
        arquivo.writeText("lixo")
        assertTrue(PainelHoje.gravar(painel(), arquivo))
        assertEquals(painel(), PainelHoje.ler(arquivo))
    }

    @Test fun apagarDizSeHaviaAlgo() {
        assertFalse(PainelHoje.apagar(arquivo))
        PainelHoje.gravar(painel(), arquivo)
        assertTrue(PainelHoje.apagar(arquivo))
        assertFalse(arquivo.exists())
        assertNull(PainelHoje.ler(arquivo))
    }

    /** Quem saiu da conta enquanto o resumo era montado não tem o resumo gravado. */
    @Test fun gravarNaoEscreveQuandoJaNaoVale() {
        assertFalse(PainelHoje.gravar(painel(), arquivo, aindaVale = { false }))
        assertFalse(arquivo.exists())
    }

    /** O `toString` não leva valor nem cidade para um log por engano. */
    @Test fun toStringSemValorNemCidade() {
        val texto = painel(total = "540").toString()
        assertFalse(texto, texto.contains("96"))
        assertFalse(texto, texto.contains("540"))
        assertFalse(texto, texto.contains("Cuiabá"))
    }
}
