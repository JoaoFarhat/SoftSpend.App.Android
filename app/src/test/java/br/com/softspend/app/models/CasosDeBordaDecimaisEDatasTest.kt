package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.network.jsonDaAPI
import br.com.softspend.app.network.lerDataDaAPI
import br.com.softspend.app.tema.formatarBRL
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * Casos de borda das regras que não podem variar entre Android e iOS:
 * arredondamento de dinheiro no `.plain`/HALF_UP, decimais exatos (sem
 * `Double` nem notação científica) e datas de calendário/UTC que não dependem
 * do fuso do celular. Testes de integração mais amplos ficam em
 * `SoftSpendSchemaTest`, `DiaSoftexDTOTest` e `DatasDaAPITest`; aqui ficam os
 * limites que costumam quebrar em conversões silenciosas.
 */
class CasosDeBordaDecimaisEDatasTest {
    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val idiomaOriginal: Locale = Locale.getDefault()
    private val conversores = Conversores()
    private val fusos = listOf("America/Sao_Paulo", "Europe/Paris", "Pacific/Auckland", "Pacific/Honolulu")

    @After fun restaurarFusoEIdioma() {
        TimeZone.setDefault(fusoOriginal)
        Locale.setDefault(idiomaOriginal)
    }

    private fun assertValor(esperado: String, atual: BigDecimal?) {
        assertNotNull("esperava $esperado, veio null", atual)
        assertEquals(esperado, atual!!.toPlainString())
    }

    private inline fun esperarSerializationException(json: String, bloco: () -> Unit) {
        try {
            bloco()
            fail("$json deveria ser recusado")
        } catch (e: SerializationException) {
            // o DecodingError do iOS
        }
    }

    // MARK: - Arredondamento monetário

    /** Meio centavo sobe, como o `.plain` do iOS; a diária sai sempre com duas casas. */
    @Test fun diariaArredondaMeioCentavoParaCimaComoOPlainDoIos() {
        assertEquals("0.01", ValoresViagem.diaria(BigDecimal("1"), 200).toPlainString())
        assertEquals("0.00", ValoresViagem.diaria(BigDecimal("1"), 201).toPlainString())
        assertEquals("66.67", ValoresViagem.diaria(BigDecimal("200"), 3).toPlainString())
        assertEquals("25.00", ValoresViagem.diaria(BigDecimal("100"), 4).toPlainString())
    }

    /** Não é arredondamento bancário: 10,545 vira 10,55 e 10,535 vira 10,54. */
    @Test fun leituraDoFormularioArredondaMeioCentavoParaCima() {
        assertValor("10.55", lerValorDigitado("10,545"))
        assertValor("10.54", lerValorDigitado("10,535"))
        assertValor("0.01", lerValorDigitado("0,005"))
        assertValor("0.00", lerValorDigitado("0,004"))
    }

    /** Os mesmos vetores do `FormatacaoTests` do iOS. */
    @Test fun formatarBRLEmPortuguesComSemCentavosENegativo() {
        assertEquals("R$ 1.183,00", formatarBRL(BigDecimal("1183")))
        assertEquals("R$ 1.517", formatarBRL(BigDecimal("1517.4"), centavos = false))
        assertEquals("-R$ 38,00", formatarBRL(BigDecimal("-38")))
        assertEquals("R$ 302,30", formatarBRL(BigDecimal("302.3")))
    }

    /** Também do `FormatacaoTests`: o aparelho em inglês ou alemão não muda o pt-BR do valor. */
    @Test fun formatarBRLIgnoraIdiomaDoAparelho() {
        for (idioma in listOf(Locale.US, Locale.GERMANY)) {
            Locale.setDefault(idioma)
            assertEquals(idioma.toString(), "R$ 1.234,56", formatarBRL(BigDecimal("1234.56")))
        }
    }

    // MARK: - Conversão de BigDecimal

    /** O número JSON é lido pelo texto cru: casas finais e precisão grande não passam por `Double`. */
    @Test fun decimalDaApiLeNumeroSemPassarPorPontoFlutuante() {
        val grande = "12345678901234567890.123456789"
        assertEquals(BigDecimal(grande), jsonDaAPI.decodeFromString(DecimalDaAPI, grande))
        assertEquals(BigDecimal("1.10"), jsonDaAPI.decodeFromString(DecimalDaAPI, "1.10"))
        assertEquals(BigDecimal("0.1"), jsonDaAPI.decodeFromString(DecimalDaAPI, "0.1"))
    }

    /** No fio é número JSON (sem aspas) e em notação comum, mesmo quando o `BigDecimal` nasceu com expoente. */
    @Test fun decimalDaApiEscreveNumeroSemNotacaoCientifica() {
        val grande = BigDecimal("12345678901234567890.123456789")
        assertEquals("1000", jsonDaAPI.encodeToString(DecimalDaAPI, BigDecimal("1E+3")))
        assertEquals("0.00000001", jsonDaAPI.encodeToString(DecimalDaAPI, BigDecimal("1E-8")))

        val texto = jsonDaAPI.encodeToString(DecimalDaAPI, grande)
        assertEquals("12345678901234567890.123456789", texto)
        assertFalse(jsonDaAPI.parseToJsonElement(texto).jsonPrimitive.isString)
    }

    @Test fun decimalDaApiRecusaJsonQueNaoEUmDecimal() {
        for (json in listOf("null", "true", "\"abc\"", "{}", "[]")) {
            esperarSerializationException(json) {
                jsonDaAPI.decodeFromString(DecimalDaAPI, json)
            }
        }
    }

    /** O conversor do Room preserva a escala (`1.10` não vira `1.1`) e nunca grava expoente. */
    @Test fun conversorDeDecimalFazIdaEVoltaComEscalaETextoExatos() {
        for (texto in listOf("0.00", "1.10", "0.00000001", "-42.3700", "12345678901234567890.123456789")) {
            val decimal = conversores.paraDecimal(texto)
            assertEquals(BigDecimal(texto), decimal)
            assertEquals(texto, conversores.deDecimal(decimal))
        }
        assertEquals("1000", conversores.deDecimal(BigDecimal("1E+3")))
        assertNull(conversores.deDecimal(null))
        assertNull(conversores.paraDecimal(null))
    }

    // MARK: - Datas sem fuso

    /** `"yyyy-MM-dd'T'HH:mm:ss"` é UTC no servidor; trocar o fuso do celular não muda a leitura. */
    @Test fun dataSemFusoEhUtcQualquerQueSejaOFusoDoCelular() {
        val esperado = Instant.parse("2026-11-25T10:30:00Z")
        for (fuso in fusos) {
            TimeZone.setDefault(TimeZone.getTimeZone(fuso))
            assertEquals(fuso, esperado, lerDataDaAPI("2026-11-25T10:30:00"))
        }
    }

    /** A escrita também fixa UTC (e corta a fração), sem olhar o fuso do aparelho. */
    @Test fun escritaDaDataSaiEmUtcSemFracaoQualquerQueSejaOFuso() {
        val instante = Instant.parse("2026-11-25T10:30:00Z").plusNanos(123_456_789)
        for (fuso in fusos) {
            TimeZone.setDefault(TimeZone.getTimeZone(fuso))
            assertEquals(
                fuso,
                "\"2026-11-25T10:30:00Z\"",
                jsonDaAPI.encodeToString(DataDaAPI, instante),
            )
        }
    }

    /** Os três formatos do iOS não incluem fração sem fuso nem separadores diferentes. */
    @Test fun formatosParecidosNaoViramDataSemFuso() {
        assertNull(lerDataDaAPI("2026-11-25T10:30:00.123"))
        assertNull(lerDataDaAPI("2026-11-25 10:30:00"))
        assertNull(lerDataDaAPI("2026-11-25T10:30:00UTC"))
    }

    /** `LocalDate` da fatura é dia de calendário mesmo: data inexistente não é normalizada. */
    @Test fun diaDaFaturaRecusaDataDeCalendarioInexistente() {
        for (json in listOf("\"2026-02-30\"", "\"2026-7-21\"")) {
            esperarSerializationException(json) {
                jsonDaAPI.decodeFromString(DiaDaFatura, json)
            }
        }
    }

    /** O texto do Room é exatamente `"yyyy-MM-dd"` e o mesmo em qualquer fuso. */
    @Test fun conversorDoDiaMantemDataSemFusoEmQualquerFuso() {
        val bissexto = LocalDate.of(2024, 2, 29)
        for (fuso in fusos) {
            TimeZone.setDefault(TimeZone.getTimeZone(fuso))
            assertEquals(fuso, "2024-02-29", conversores.deDiaDoCalendario(bissexto))
            assertEquals(fuso, bissexto, conversores.paraDiaDoCalendario("2024-02-29"))
        }
    }

    /** Texto fora do formato falha alto no conversor (comentário do schema), nunca vira outra data. */
    @Test fun conversorDoDiaFalhaAltoComTextoForaDoFormato() {
        for (texto in listOf("2024-02-30", "2024-2-29", "29/02/2024", "2024-02-29T00:00:00Z")) {
            try {
                conversores.paraDiaDoCalendario(texto)
                fail("$texto deveria ser recusado")
            } catch (e: IllegalArgumentException) {
                // esperado: só o app e a migração gravam a coluna; um valor assim é defeito do app
            }
        }
    }
}
