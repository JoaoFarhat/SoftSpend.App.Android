package br.com.softspend.app.models

import br.com.softspend.app.network.jsonDaAPI
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Os DTOs da fatura (docs/comprovante-android.md §9.1 e §12.5): datas de dia
 * inteiro como `LocalDate` que voltam iguais, valores em `BigDecimal`, enum
 * desconhecido que não derruba a leitura e o corpo do `POST /api/faturas` com
 * os campos que o iOS sempre manda.
 */
class FaturaDTOTest {

    @Test fun datasDaFaturaDecodificamComoLocalDateEVoltamIguais() {
        val json = """{"vencimento":"2026-07-21","fechamento":"2026-07-14","compras":[{"indice":0,"data":"2026-07-21","descricao":"X","valor":"1.10"}]}"""

        val lida = jsonDaAPI.decodeFromString(FaturaLida.serializer(), json)

        assertEquals(LocalDate.of(2026, 7, 21), lida.vencimento)
        assertEquals(LocalDate.of(2026, 7, 14), lida.fechamento)
        assertEquals(LocalDate.of(2026, 7, 21), lida.compras.single().data)
        val ida = jsonDaAPI.encodeToString(FaturaLida.serializer(), lida)
        assertTrue(ida.contains(""""vencimento":"2026-07-21""""))
        assertTrue(ida.contains(""""data":"2026-07-21""""))
        assertEquals(lida, jsonDaAPI.decodeFromString(FaturaLida.serializer(), ida))
    }

    @Test fun dataComHoraNaoEDataDaFatura() {
        try {
            jsonDaAPI.decodeFromString(FaturaLida.serializer(), """{"vencimento":"2026-07-21T00:00:00Z"}""")
            fail("devia recusar a data com hora")
        } catch (e: SerializationException) {
            // o DecodingError do iOS
        }
    }

    @Test fun textosForaDoFormatoNaoSaoDatasDaFatura() {
        for (texto in listOf("", "hoje", "+026-07-21", "2026-02-29", " 2026-07-21")) {
            try {
                jsonDaAPI.decodeFromString(FaturaLida.serializer(), """{"vencimento":"$texto"}""")
                fail("devia recusar a data fora do formato: '$texto'")
            } catch (e: SerializationException) {
                // o DecodingError do iOS
            }
        }
    }

    @Test fun valoresSaoBigDecimalSemPerderCasas() {
        val json = """{"total_fatura":730.10,"diferenca":"0.1","compras":[{"indice":0,"data":"2026-07-21","descricao":"X","valor":0.1}]}"""
        val lida = jsonDaAPI.decodeFromString(FaturaLida.serializer(), json)
        assertEquals(BigDecimal("730.10"), lida.totalFatura)
        assertEquals(BigDecimal("0.1"), lida.diferenca)
        assertEquals(BigDecimal("0.1"), lida.compras.single().valor)
        assertTrue(jsonDaAPI.encodeToString(FaturaLida.serializer(), lida).contains(""""total_fatura":730.10"""))
    }

    @Test fun tipoECategoriaDesconhecidosNaoDerrubamALeitura() {
        val json = """{"compras":[
            {"indice":0,"data":"2026-07-21","descricao":"A","valor":1,"tipo":"CASHBACK","categoria":"HOSPEDAGEM"},
            {"indice":1,"data":"2026-07-21","descricao":"B","valor":1,"tipo":null,"categoria":null},
            {"indice":2,"data":"2026-07-21","descricao":"C","valor":1,"tipo":"ESTORNO","categoria":"TRANSPORTE","campo_novo":1}
        ],"campo_novo":true}"""

        val compras = jsonDaAPI.decodeFromString(FaturaLida.serializer(), json).compras

        assertEquals(TipoCompraFatura.COMPRA, compras[0].tipo)
        assertEquals(Categoria.OUTROS, compras[0].categoria)
        assertEquals(TipoCompraFatura.COMPRA, compras[1].tipo)
        assertEquals(Categoria.OUTROS, compras[1].categoria)
        assertEquals(TipoCompraFatura.ESTORNO, compras[2].tipo)
        assertEquals(Categoria.TRANSPORTE, compras[2].categoria)
        assertFalse(compras[0].dentroDaViagem)
        assertEquals("BRL", jsonDaAPI.decodeFromString(FaturaLida.serializer(), json).moeda)
    }

    @Test fun corpoDoGravarLevaOsCamposQueOIosSempreManda() {
        val lida = FaturaLida(
            vencimento = LocalDate.of(2026, 8, 5),
            compras = listOf(CompraLida(indice = 3, data = LocalDate.of(2026, 7, 22), descricao = "UBER", valor = BigDecimal("50.00"))),
        )

        val corpo = jsonDaAPI.encodeToString(FaturaLida.serializer(), lida)

        assertTrue(corpo.contains(""""moeda":"BRL""""))
        assertTrue(corpo.contains(""""avisos":[]"""))
        assertTrue(corpo.contains(""""tipo":"COMPRA""""))
        assertTrue(corpo.contains(""""categoria":"OUTROS""""))
        assertTrue(corpo.contains(""""dentro_da_viagem":false"""))
        assertTrue(corpo.contains(""""valor":50.00"""))
        // O `encodeIfPresent` do iOS: o que é nulo não vai.
        assertFalse(corpo.contains("emissor"))
        assertFalse(corpo.contains("match"))
        assertFalse(corpo.contains("parcela_atual"))
    }

    @Test fun detalheDaFaturaGravadaLeSoOQueATelaUsa() {
        val json = """{"id":42,"cartao_id":1,"bill_id":"fatura:1","due_date":"2026-08-05","closing_date":null,
            "total_amount":"730.00","transacoes":[
              {"id":1,"transaction_id":"t1","date":"2026-07-21","credit_card_metadata":{"x":1},
               "open_finance_match":{"id":99,"gasto_id":7,"cartao_transacao_id":1,"status":"AUTO_MATCHED","score":90,
               "method":"RULES","confirmed_by_user":false,"matched_at":"2026-07-25T12:00:00Z"}},
              {"id":2}
            ]}"""

        val detalhe = jsonDaAPI.decodeFromString(CreditCardBillDetailResponse.serializer(), json)

        assertEquals(42L, detalhe.id)
        assertEquals(99L, detalhe.transacoes[0].openFinanceMatch?.id)
        assertEquals(7L, detalhe.transacoes[0].openFinanceMatch?.gastoId)
        assertNull(detalhe.transacoes[1].openFinanceMatch)
    }

    @Test fun matchDaPreviaLeOStatusSemQuebrar() {
        assertEquals(OpenFinanceMatchStatus.REVIEW, MatchPreviaFatura(7, 55, "REVIEW").matchStatus)
        assertNull(MatchPreviaFatura(7, 55, "OUTRO").matchStatus)
        assertEquals("Revisar", OpenFinanceMatchStatus.REVIEW.titulo)
    }

    @Test fun textoParcelaSoComMaisDeUmaParcela() {
        val base = CompraLida(indice = 0, data = LocalDate.of(2026, 7, 21), descricao = "X", valor = BigDecimal.ONE)
        assertEquals("parcela 2 de 5", base.copy(parcelaAtual = 2, parcelaTotal = 5).textoParcela)
        assertNull(base.copy(parcelaAtual = 1, parcelaTotal = 1).textoParcela)
        assertNull(base.copy(parcelaAtual = 2).textoParcela)
    }

    @Test fun toStringNaoMostraDescricaoNemValor() {
        val compra = CompraLida(indice = 0, data = LocalDate.of(2026, 7, 21), descricao = "PADARIA SECRETA", valor = BigDecimal("123.45"))
        val lida = FaturaLida(emissor = "Banco Secreto", compras = listOf(compra))
        for (texto in listOf(compra.toString(), lida.toString())) {
            assertFalse(texto.contains("SECRET", ignoreCase = true))
            assertFalse(texto.contains("123"))
        }
    }
}
