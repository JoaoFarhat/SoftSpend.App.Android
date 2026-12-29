package br.com.softspend.app.scenes

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.models.MatchPreviaFatura
import br.com.softspend.app.models.TipoCompraFatura
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeFaturaApi
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.EtapaFatura
import br.com.softspend.app.viewmodels.ImportarFaturaViewModel
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tela "Importar fatura" (docs/comprovante-android.md §12.7): a conferência
 * nos três grupos com "Marcar todas", o "Fora desta viagem" recolhido, a tela
 * da senha e as telas de mensagem com os textos do iOS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportarFaturaViewTest {
    @get:Rule val regra = createComposeRule()

    private val api = FakeFaturaApi()
    private val consentimento = ConsentimentoEmMemoria(leituraAutomatica = true, avisoFatura = true)

    private fun d(n: Int, mes: Int = 7) = LocalDate.of(2026, mes, n)

    private fun faturaPadrao() = FaturaLida(
        emissor = "Banco Teste", finalCartao = "4321", vencimento = d(5, 8), totalFatura = BigDecimal("730"),
        compras = listOf(
            CompraLida(0, d(21), "PADARIA SAO JOAO", BigDecimal("150"), dentroDaViagem = true, match = MatchPreviaFatura(7, 90, "AUTO_MATCHED")),
            CompraLida(1, d(22), "UBER BRASIL", BigDecimal("50"), dentroDaViagem = true),
            CompraLida(2, d(23), "CAFE CENTRAL", BigDecimal("30"), dentroDaViagem = true, parcelaAtual = 2, parcelaTotal = 3),
            CompraLida(3, d(23), "ESTORNO LOJA", BigDecimal("20"), tipo = TipoCompraFatura.ESTORNO, dentroDaViagem = true),
            CompraLida(4, d(1, 8), "ELETRO STORE", BigDecimal("500")),
        ),
    )

    private fun viewModel(): ImportarFaturaViewModel {
        val base = viagemDeTeste(ida = d(20), volta = d(25)).copy(backendId = 100)
        val v = base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(21)) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id).copy(backendId = 7))) else dia
            },
        )
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(v) }
        return ImportarFaturaViewModel(
            repositorio = repo, api = api, sincronizar = { Job().apply { complete() } }, consentimento = consentimento,
            escopoDoApp = CoroutineScope(Dispatchers.Unconfined),
            salvo = SavedStateHandle(mapOf(ImportarFaturaViewModel.ARG_CICLO_ID to v.id.toString())),
            hoje = { d(30) },
        )
    }

    private fun desenhar(vm: ImportarFaturaViewModel, aoFechar: () -> Unit = {}) {
        regra.setContent { SoftSpendTema { ImportarFaturaView(vm = vm, aoFechar = aoFechar) } }
        regra.waitForIdle()
    }

    private fun rolarAte(matcher: SemanticsMatcher) {
        regra.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
        regra.waitForIdle()
    }

    private fun areaDaCompra(nome: String): SemanticsNodeInteraction {
        val matcher = hasText(nome, substring = true) and isToggleable()
        rolarAte(matcher)
        return regra.onNode(matcher)
    }

    private fun assertAreaDaCompra(nome: String, estado: ToggleableState) {
        val area = areaDaCompra(nome).assertIsDisplayed()
        area.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        area.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, estado))
    }

    private fun conferindo(fatura: FaturaLida? = null): ImportarFaturaViewModel {
        val vm = viewModel()
        api.lida = fatura ?: faturaPadrao()
        runBlocking {
            assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
            vm.ler()
        }
        assertEquals(EtapaFatura.Conferindo, vm.estado.value.etapa)
        return vm
    }

    @Test fun conferenciaMostraOsTresGrupos() {
        desenhar(conferindo())

        regra.onNodeWithText("Importar fatura").assertIsDisplayed()
        regra.onNodeWithText("Fechar").assertIsDisplayed()
        regra.onNodeWithText("Banco Teste ···4321").assertIsDisplayed()
        regra.onNodeWithText("vence 05/08 · total R$ 730,00").assertIsDisplayed()
        regra.onNodeWithText("Já lançadas").assertExists()
        regra.onNodeWithText("Padaria Sao Joao").assertExists()
        regra.onNodeWithText("Na fatura").assertExists()
        regra.onNodeWithText("Desvincular").assertExists()
        regra.onNode(hasContentDescription("Desvincular compra Padaria Sao Joao, R$ 150,00")).assertExists()
        rolarAte(hasText("Faltam na viagem"))
        regra.onNodeWithText("Faltam na viagem").assertExists()
        rolarAte(hasText("Uber Brasil"))
        regra.onNodeWithText("Uber Brasil").assertExists()
        regra.onNode(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00")).assertExists()
        rolarAte(hasContentDescription("Marcar compra Cafe Central, R$ 30,00"))
        regra.onNode(hasContentDescription("Marcar compra Cafe Central, R$ 30,00")).assertExists()
        regra.onNodeWithText("23/07 · parcela 2 de 3").assertExists()
        rolarAte(hasText("Estorno"))
        regra.onNodeWithText("Estorno").assertExists()
        rolarAte(hasContentDescription("1 compras fora da viagem, ignoradas"))
        regra.onNode(hasContentDescription("1 compras fora da viagem, ignoradas")).assertExists()
        // "Fora desta viagem" nasce recolhido.
        regra.onNodeWithText("Eletro Store").assertDoesNotExist()
        regra.onNodeWithText("Importar").assertIsDisplayed()
    }

    @Test fun conferenciaCom300ComprasCompoeSoAsLinhasVisiveis() {
        val compras = List(300) { i ->
            CompraLida(i, d(20 + i % 6), "COMPRA $i", BigDecimal("1"), dentroDaViagem = true)
        }
        desenhar(conferindo(faturaPadrao().copy(compras = compras)))

        val linhas = regra.onAllNodes(hasContentDescription("compra Compra", substring = true)).fetchSemanticsNodes()
        assertTrue("linhas compostas: ${linhas.size} (300 na fatura)", linhas.size in 1..49)
        regra.onNode(hasContentDescription("Marcar compra Compra 0, R$ 1,00")).assertExists()
        regra.onNode(hasContentDescription("Marcar compra Compra 299, R$ 1,00")).assertDoesNotExist()
    }

    @Test fun assinaturaNecessariaNoImportarApareceNaConferencia() {
        val vm = conferindo()
        api.erroAoGravar = APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "-", 403)
        runBlocking { vm.importar() }
        desenhar(vm)

        regra.onNodeWithText(LeituraComprovante.AVISO_ASSINATURA).assertIsDisplayed()
        regra.onNodeWithText("Importar").assertIsDisplayed()
    }

    @Test fun areaDaCompraQueFaltaDizSeEstaMarcada() {
        val vm = conferindo()
        desenhar(vm)

        assertAreaDaCompra("Uber Brasil", ToggleableState.Off)

        val area = areaDaCompra("Uber Brasil")
        area.performClick()
        regra.waitForIdle()

        assertTrue(vm.estado.value.faltam.first { it.id == 1 }.marcada)
        assertAreaDaCompra("Uber Brasil", ToggleableState.On)
        regra.onNode(hasContentDescription("Desmarcar compra Uber Brasil, R$ 50,00")).assertExists()

        area.performClick()
        regra.waitForIdle()

        assertTrue(!vm.estado.value.faltam.first { it.id == 1 }.marcada)
        assertAreaDaCompra("Uber Brasil", ToggleableState.Off)
        regra.onNode(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00")).assertExists()
    }

    @Test fun marcarTodasMarcaAsQueFaltamEViraDesmarcarTodas() {
        val vm = conferindo()
        desenhar(vm)
        rolarAte(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00"))
        regra.onNode(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00")).assertExists()
        rolarAte(hasContentDescription("Marcar compra Cafe Central, R$ 30,00"))
        regra.onNode(hasContentDescription("Marcar compra Cafe Central, R$ 30,00")).assertExists()

        rolarAte(hasText("Marcar todas"))
        regra.onNodeWithText("Marcar todas").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Desmarcar todas").assertExists()
        rolarAte(hasContentDescription("Desmarcar compra Uber Brasil, R$ 50,00"))
        regra.onNode(hasContentDescription("Desmarcar compra Uber Brasil, R$ 50,00")).assertExists()
        rolarAte(hasContentDescription("Desmarcar compra Cafe Central, R$ 30,00"))
        regra.onNode(hasContentDescription("Desmarcar compra Cafe Central, R$ 30,00")).assertExists()
        assertAreaDaCompra("Uber Brasil", ToggleableState.On)
        assertAreaDaCompra("Cafe Central", ToggleableState.On)
        assertTrue(vm.estado.value.faltam.all { it.marcada })

        rolarAte(hasText("Desmarcar todas"))
        regra.onNodeWithText("Desmarcar todas").performClick()
        regra.waitForIdle()
        assertAreaDaCompra("Uber Brasil", ToggleableState.Off)
        assertAreaDaCompra("Cafe Central", ToggleableState.Off)
        assertTrue(vm.estado.value.faltam.none { it.marcada })
    }

    @Test fun botaoDeMarcarEncontradoPeloNomeDaCompra() {
        val vm = conferindo()
        desenhar(vm)

        rolarAte(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00"))
        regra.onNode(hasContentDescription("Marcar compra Uber Brasil, R$ 50,00")).performClick()
        regra.waitForIdle()

        assertTrue(vm.estado.value.faltam.first { it.id == 1 }.marcada)
        regra.onNode(hasContentDescription("Desmarcar compra Uber Brasil, R$ 50,00")).assertExists()
    }

    @Test fun confirmarEncontradoPeloNomeDaCompra() {
        val fatura = faturaPadrao().let { fatura ->
            fatura.copy(
                compras = fatura.compras.map { compra ->
                    if (compra.indice == 0) compra.copy(match = compra.match?.copy(status = "REVIEW")) else compra
                },
            )
        }
        val vm = conferindo(fatura)
        desenhar(vm)

        rolarAte(hasContentDescription("Confirmar compra Padaria Sao Joao, R$ 150,00"))
        regra.onNode(hasContentDescription("Confirmar compra Padaria Sao Joao, R$ 150,00")).performClick()
        regra.waitForIdle()

        assertTrue(vm.estado.value.jaLancadas.first { it.id == 0 }.confirmada)
    }

    @Test fun foraDaViagemAbreAoTocar() {
        desenhar(conferindo())

        rolarAte(hasContentDescription("1 compras fora da viagem, ignoradas"))
        regra.onNode(hasContentDescription("1 compras fora da viagem, ignoradas")).performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Eletro Store").assertExists()
    }

    @Test fun desvincularDesceParaFaltamComVincularDeNovo() {
        val vm = conferindo()
        desenhar(vm)

        rolarAte(hasContentDescription("Desvincular compra Padaria Sao Joao, R$ 150,00"))
        regra.onNode(hasContentDescription("Desvincular compra Padaria Sao Joao, R$ 150,00")).performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Já lançadas").assertDoesNotExist()
        rolarAte(hasContentDescription("Vincular de novo compra Padaria Sao Joao, R$ 150,00"))
        regra.onNode(hasContentDescription("Vincular de novo compra Padaria Sao Joao, R$ 150,00")).assertExists()
        assertEquals(listOf(0, 1, 2), vm.estado.value.faltam.map { it.id })
    }

    @Test fun telaDeEscolhaTemOsTextosDoIos() {
        desenhar(viewModel())

        regra.onNodeWithText("Conferir a fatura do cartão").assertIsDisplayed()
        regra.onNode(hasText("nada é criado antes de você tocar em Importar", substring = true)).assertExists()
        regra.onNodeWithText("Escolher arquivo").assertIsDisplayed()
    }

    @Test fun avisoDaFaturaTemContinuarEAgoraNao() {
        consentimento.avisoFatura = false
        val vm = viewModel()
        vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
        desenhar(vm)

        regra.onNodeWithText("A fatura passa pela IA").assertIsDisplayed()
        regra.onNode(hasText("A fatura vai para o Claude (Anthropic)", substring = true)).assertExists()
        regra.onNodeWithText("Continuar").assertExists()
        regra.onNodeWithText("Agora não").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Conferir a fatura do cartão").assertIsDisplayed()
        assertEquals(false, consentimento.avisoFatura)
    }

    @Test fun senhaDoPdfSoLeComSenhaPreenchida() {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("PDF protegido por senha", "-", 422)
        runBlocking {
            vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
            vm.ler()
        }
        desenhar(vm)

        regra.onNodeWithText("Fatura protegida por senha").assertIsDisplayed()
        regra.onNodeWithText("Digite a senha do PDF. Ela vai só na requisição — o app não a guarda nem mostra de novo.").assertExists()
        regra.onNodeWithText("Ler fatura").assertIsNotEnabled()

        regra.onNode(hasContentDescription("Senha do PDF")).performTextInput("1234")
        regra.waitForIdle()

        regra.onNodeWithText("Ler fatura").assertIsEnabled()
        // O campo mostra pontos, não a senha. (O `InputText` da semântica guarda
        // o valor para o teclado; o que aparece na tela é o `EditableText`.)
        regra.onNode(hasContentDescription("Senha do PDF"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("••••")))
    }

    @Test fun erroTemEscolherOutroArquivoEFechar() {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("IA indisponível", "-", 503)
        runBlocking {
            vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx")
            vm.ler()
        }
        var fechou = false
        desenhar(vm) { fechou = true }

        regra.onNodeWithText("Não foi dessa vez").assertIsDisplayed()
        regra.onNodeWithText(ImportarFaturaViewModel.IA_INDISPONIVEL).assertExists()
        regra.onNodeWithText("Escolher outro arquivo").assertExists()
        regra.onAllNodes(hasText("Fechar")).fetchSemanticsNodes().let { assertEquals(2, it.size) }
        regra.onNodeWithText("Escolher outro arquivo").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Conferir a fatura do cartão").assertIsDisplayed()
        assertEquals(false, fechou)
    }
}
