package br.com.softspend.app.models

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lógica pura do Fechar viagem (docs/telas-android.md §4.1 e §9.4):
 * `fraseFechamento` nos 3 saldos e nos 3 casos de dias, e os testes puros de
 * `NomeArquivoExportacaoTests` do iOS (mesmos nomes).
 */
class FechamentoTest {

    // MARK: fraseFechamento

    @Test fun sobrouENenhumDiaPassou() {
        assertEquals(
            "Sobrou R$ 315,40. Nenhum dia passou da diária.",
            fraseFechamento(BigDecimal("2384.60"), BigDecimal("2700"), 0),
        )
    }

    @Test fun passouDoTotalEUmDiaPassou() {
        assertEquals(
            "Passou R$ 100 do total. Um dia passou da diária.",
            fraseFechamento(BigDecimal("2800"), BigDecimal("2700"), 1),
        )
    }

    @Test fun gastouOTotalCertinhoEVariosDiasPassaram() {
        assertEquals(
            "Gastou o total certinho. 3 dias passaram da diária.",
            fraseFechamento(BigDecimal("2700.00"), BigDecimal("2700"), 3),
        )
    }

    /** Escalas diferentes (2700 × 2700.00) não podem cair no "Sobrou R$ 0". */
    @Test fun saldoZeroComEscalasDiferentes() {
        assertTrue(fraseFechamento(BigDecimal("450.0"), BigDecimal("450"), 0).startsWith("Gastou o total certinho."))
    }

    // MARK: nomeArquivoExportacao (NomeArquivoExportacaoTests do iOS)

    @Test fun barraNoTituloNaoViraSubpasta() {
        val nome = nomeArquivoExportacao("SP 10/11", FormatoExportacao.PDF)
        assertFalse(nome.contains("/"))
        assertEquals("relatorio_SP-10-11.pdf", nome)
    }

    @Test fun tituloSoComInvalidosViraViagem() {
        assertEquals("relatorio_viagem.pdf", nomeArquivoExportacao("///", FormatoExportacao.PDF))
        assertEquals("relatorio_viagem.csv", nomeArquivoExportacao("", FormatoExportacao.CSV))
    }

    @Test fun acentosFicamNoNome() {
        // "ã" precomposto (U+00E3), como o teclado digita.
        assertEquals("relatorio_São-Paulo.csv", nomeArquivoExportacao("São Paulo", FormatoExportacao.CSV))
        // "a" + til combinante: o mesmo nome (normalizado), sem "-" no lugar do til.
        assertEquals("relatorio_São-Paulo.csv", nomeArquivoExportacao("São Paulo", FormatoExportacao.CSV))
    }

    @Test fun tracosRepetidosEDasPontasSomem() {
        assertEquals("relatorio_Praia.pdf", nomeArquivoExportacao(" --Praia-- ", FormatoExportacao.PDF))
        assertEquals("relatorio_ferias_2026.csv", nomeArquivoExportacao("ferias_2026", FormatoExportacao.CSV))
    }

    @Test fun tituloLongoComEmojiFicaCurto() {
        // 100 caracteres: 49 letras + espaço + 50 emoji.
        val titulo = "a".repeat(49) + " " + "🎉".repeat(50)
        assertEquals(100, titulo.codePointCount(0, titulo.length))

        val nome = nomeArquivoExportacao(titulo, FormatoExportacao.PDF)

        assertTrue(nome.length <= 70)
        assertFalse(nome.contains("/"))
        assertTrue(nome.startsWith("relatorio_"))
        assertTrue(nome.endsWith(".pdf"))
    }

    @Test fun cortaEm60SemPartirEmoji() {
        // 59 letras + um ideograma fora do BMP (letra, 2 chars) + mais letras: o corte não parte o par.
        val titulo = "b".repeat(59) + "𠀋" + "c".repeat(10)
        val nome = nomeArquivoExportacao(titulo, FormatoExportacao.CSV)
        val miolo = nome.removePrefix("relatorio_").removeSuffix(".csv")
        assertEquals(60, miolo.codePointCount(0, miolo.length))
        assertTrue(miolo.endsWith("𠀋"))
    }

    // MARK: Textos

    @Test fun textoDasPendencias() {
        assertEquals("1 alteração ainda não foi enviada e fica fora do relatório", textoPendenciasExportacao(1))
        assertEquals("3 alterações ainda não foram enviadas e ficam fora do relatório", textoPendenciasExportacao(3))
    }

    @Test fun textoDosGastosComComprovante() {
        assertEquals("1 gasto com comprovante", textoGastosComComprovante(1))
        assertEquals("4 gastos com comprovante", textoGastosComComprovante(4))
    }
}
