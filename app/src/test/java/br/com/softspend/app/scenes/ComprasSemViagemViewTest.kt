package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.comoLocalDate
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ViagemDoDia
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A folha "Compras sem viagem" do §12.7 de `docs/comprovante-android.md`
 * (`ComprasSemViagemView.swift`): cartão por compra com e sem destino,
 * "Lançar em …", "Descartar" com confirmação e "Fechar".
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ComprasSemViagemViewTest {
    @get:Rule val regra = createComposeRule()

    // `dataCurta`/`horaCurta` usam o fuso do aparelho; fixa o de Brasília para o teste não depender da máquina.
    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")

    @Before fun fixarFuso() = TimeZone.setDefault(TimeZone.getTimeZone(fuso))

    @After fun restaurarFuso() = TimeZone.setDefault(fusoOriginal)

    private fun compra(
        valor: BigDecimal = BigDecimal("43.10"),
        estabelecimento: String = "Spoleto",
        cartao: String? = "Nubank",
        recebidaEm: Instant = Instant.parse("2026-11-14T14:32:00Z"),
    ) = CompraAguardandoViagem(
        id = UUID.randomUUID(), userId = "u1", valor = valor, estabelecimento = estabelecimento,
        cartao = cartao, categoria = Categoria.ALIMENTACAO, recebidaEm = recebidaEm,
    )

    /** Destino da compra na viagem 13–15/11 (como o `abrirFila` do Início resolve). */
    private fun destino(compra: CompraAguardandoViagem, titulo: String = "Cuiabá, MT"): ViagemDoDia.Destino {
        val viagem = viagemDeTeste(
            titulo = titulo,
            ida = LocalDate.of(2026, 11, 13),
            volta = LocalDate.of(2026, 11, 15),
        )
        return ViagemDoDia.viagemEDia(compra.recebidaEm.comoLocalDate(fuso), listOf(viagem), fuso)!!
    }

    private fun destinoRecife(): ViagemDoDia.Destino {
        val viagem = viagemDeTeste(
            titulo = "Recife",
            ida = LocalDate.of(2026, 7, 21),
            volta = LocalDate.of(2026, 7, 23),
        )
        return ViagemDoDia.Destino(viagem, viagem.dias.first { it.data == LocalDate.of(2026, 7, 21) })
    }

    private fun desenhar(
        compras: List<CompraAguardandoViagem>,
        destinos: Map<UUID, ViagemDoDia.Destino> = emptyMap(),
        aoFechar: () -> Unit = {},
        aoLancar: (CompraAguardandoViagem) -> Unit = {},
        aoDescartar: (CompraAguardandoViagem) -> Unit = {},
        fontScale: Float = 1f,
    ) {
        regra.setContent {
            SoftSpendTema {
                if (fontScale == 1f) {
                    ComprasSemViagemView(
                        compras = compras,
                        destinos = destinos,
                        aoFechar = aoFechar,
                        aoLancar = aoLancar,
                        aoDescartar = aoDescartar,
                        fuso = fuso,
                    )
                } else {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        ComprasSemViagemView(
                            compras = compras,
                            destinos = destinos,
                            aoFechar = aoFechar,
                            aoLancar = aoLancar,
                            aoDescartar = aoDescartar,
                            fuso = fuso,
                        )
                    }
                }
            }
        }
        regra.waitForIdle()
    }

    private fun assertBotao(matcher: SemanticsMatcher) {
        val interacao = regra.onNode(matcher and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertEquals(Role.Button, interacao.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
    }

    private fun layoutDe(no: SemanticsNode): TextLayoutResult {
        val acao = no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertNotNull("nó sem GetTextLayoutResult: $no", acao)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue("GetTextLayoutResult recusado", acao!!(layouts))
        return layouts.single()
    }

    private fun textoVisivel(no: SemanticsNode, texto: String): String {
        val layout = layoutDe(no)
        assertTrue("texto sem linhas medidas", layout.lineCount > 0)
        return texto.take(layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Test fun rotulosComCartaoDizemCompraViagemEDia() {
        val compra = compra(cartao = "Nubank")
        val destino = destinoRecife()

        assertEquals("Descartar Spoleto, R$ 43,10", rotuloDescartar(compra))
        assertEquals("Lançar Spoleto, R$ 43,10 em Recife, 21/07", rotuloLancar(compra, destino))
    }

    @Test fun rotulosSemCartaoFormatamMilhar() {
        val compra = compra(valor = BigDecimal("1234.56"), cartao = null)
        val destino = destinoRecife()

        assertEquals("Descartar Spoleto, R$ 1.234,56", rotuloDescartar(compra))
        assertEquals("Lançar Spoleto, R$ 1.234,56 em Recife, 21/07", rotuloLancar(compra, destino))
    }

    @Test fun empilhamentoDasAcoesComecaEm150PorCento() {
        assertFalse(empilharAcoesDaCompra(1.0f))
        assertFalse(empilharAcoesDaCompra(1.3f))
        assertTrue(empilharAcoesDaCompra(1.5f))
        assertTrue(empilharAcoesDaCompra(2.0f))
    }

    @Test fun botoesTemPapelDeBotaoERotuloDaCompraCerta() {
        val primeira = compra()
        val segunda = compra(
            valor = BigDecimal("104.60"),
            estabelecimento = "Taxi Aeroporto",
            cartao = null,
        )
        desenhar(
            listOf(primeira, segunda),
            mapOf(primeira.id to destino(primeira), segunda.id to destino(segunda)),
        )

        assertBotao(hasText("Fechar"))
        for (rotulo in listOf(
            "Lançar Spoleto, R$ 43,10 em Cuiabá, MT, 14/11",
            "Descartar Spoleto, R$ 43,10",
            "Lançar Taxi Aeroporto, R$ 104,60 em Cuiabá, MT, 14/11",
            "Descartar Taxi Aeroporto, R$ 104,60",
        )) {
            assertBotao(hasContentDescription(rotulo))
        }
    }

    @Test fun fonte200MostraADataDoLancar() {
        val compra = compra()
        val texto = "Lançar em São José dos Campos · 14/11"
        desenhar(
            listOf(compra),
            mapOf(compra.id to destino(compra, titulo = "São José dos Campos")),
            fontScale = 2f,
        )

        val no = regra.onNodeWithText(texto).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        assertTrue(
            "data fora da parte visível: ${textoVisivel(no, texto)}",
            textoVisivel(no, texto).contains("14/11"),
        )
    }

    @Test fun comViagemMostraCartaoELancarEm() {
        val compra = compra()
        desenhar(listOf(compra), mapOf(compra.id to destino(compra)))

        regra.onNodeWithText("Compras sem viagem").assertIsDisplayed()
        regra.onNodeWithText("Fechar").assertIsDisplayed()
        regra.onNodeWithText("Spoleto").assertIsDisplayed()
        // "Nubank · 14/11, 11:32" (14:32 UTC = 11:32 em São Paulo).
        regra.onNodeWithText("Nubank · 14/11, 11:32").assertIsDisplayed()
        regra.onNodeWithText("43,10").assertIsDisplayed()
        // A linha de ações fica abaixo da dobra na tela pequena do teste; rola até ela.
        regra.onNodeWithText("Lançar em Cuiabá, MT · 14/11").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Descartar").assertIsDisplayed()
    }

    @Test fun semCartaoMostraSoAData() {
        val compra = compra(cartao = null)
        desenhar(listOf(compra), mapOf(compra.id to destino(compra)))
        regra.onNodeWithText("14/11, 11:32").assertIsDisplayed()
    }

    @Test fun semViagemMostraCrieAViagemESoDescartar() {
        val compra = compra()
        desenhar(listOf(compra))

        regra.onNodeWithText("Crie a viagem desta data para lançar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Descartar").assertIsDisplayed()
        regra.onNodeWithText("Lançar em Cuiabá, MT · 14/11").assertDoesNotExist()
    }

    @Test fun lancarChamaAoLancarComACompra() {
        val compra = compra()
        var lancada: CompraAguardandoViagem? = null
        desenhar(listOf(compra), mapOf(compra.id to destino(compra)), aoLancar = { lancada = it })

        regra.onNodeWithText("Lançar em Cuiabá, MT · 14/11").performClick()
        assertEquals(compra, lancada)
    }

    @Test fun descartarPedeConfirmacao() {
        val compra = compra()
        var descartada: CompraAguardandoViagem? = null
        desenhar(listOf(compra), aoDescartar = { descartada = it })

        regra.onNodeWithText("Descartar").performClick()
        regra.onNodeWithText("Descartar esta compra?").assertIsDisplayed()
        regra.onNodeWithText("Spoleto, R$ 43,10. A compra sai da fila e não tem desfazer.").assertIsDisplayed()

        // "Descartar" de novo (o do diálogo, que vem depois do da ficha) chama a ação de verdade.
        regra.onAllNodesWithText("Descartar")[1].performClick()
        assertEquals(compra, descartada)
    }

    @Test fun cancelarNaoDescarta() {
        val compra = compra()
        var descartada: CompraAguardandoViagem? = null
        desenhar(listOf(compra), aoDescartar = { descartada = it })

        regra.onNodeWithText("Descartar").performClick()
        regra.onNodeWithText("Cancelar").performClick()
        assertTrue(descartada == null)
        regra.onNodeWithText("Descartar esta compra?").assertDoesNotExist()
    }

    @Test fun fecharChamaAoFechar() {
        var fechou = false
        desenhar(listOf(compra()), aoFechar = { fechou = true })
        regra.onNodeWithText("Fechar").performClick()
        assertTrue(fechou)
    }
}
