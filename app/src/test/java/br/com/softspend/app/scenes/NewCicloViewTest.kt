package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para Nova viagem / Editar viagem:
 * os textos do §7.3 (inclui o "Encurtar a viagem?"), a fonte em 200% e os
 * rótulos e cabeçalhos do TalkBack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewCicloViewTest {
    @get:Rule val regra = createComposeRule()

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun nova(repo: FakeRepositorioViagens = FakeRepositorioViagens()) =
        NovaViagemViewModel(repo, relogio, SavedStateHandle())

    private fun editar(repo: FakeRepositorioViagens, viagem: Viagem) =
        NovaViagemViewModel(repo, relogio, SavedStateHandle(mapOf(NovaViagemViewModel.ARG_CICLO_ID to viagem.id.toString())))

    private fun viagemComGastosNoFim(): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(10)).copy(backendId = 10L)
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data.dayOfMonth >= 9) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id))) else dia
            },
        )
    }

    private fun desenhar(vm: NovaViagemViewModel, fontScale: Float = 1f, aoVoltar: () -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                if (fontScale == 1f) {
                    NewCicloView(vm = vm, aoVoltar = aoVoltar)
                } else {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        NewCicloView(vm = vm, aoVoltar = aoVoltar)
                    }
                }
            }
        }
        regra.waitForIdle()
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }

    @Test fun novaViagemMostraOsTextosDoIos() {
        desenhar(nova())
        regra.onNode(hasText("Nova viagem") and ehCabecalho).assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        regra.onNode(hasContentDescription("Destino")).assertIsDisplayed()
        // O campo mostra "05/07"; o TalkBack ouve a data por extenso.
        regra.onNode(hasContentDescription("Ida, 5 de julho")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Volta, 12 de julho")).assertIsDisplayed()
        regra.onNodeWithText("8 dias, contando ida e volta").performScrollTo().assertIsDisplayed()
        regra.onNode(hasContentDescription("Total da viagem, em reais")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasContentDescription("Total e diária ligados: um calcula o outro")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasContentDescription("Diária, em reais")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Criar viagem").assertIsDisplayed()
    }

    @Test fun criarSemDestinoMostraOErroPertoDoBotao() {
        desenhar(nova())
        regra.onNodeWithText("Criar viagem").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Informe o destino").performScrollTo().assertIsDisplayed()
    }

    /** Erro de data: o foco vai ao campo da data, pelo enum — não pela frase (§8). */
    @Test fun erroDeDataPoeOFocoNaData() {
        val vm = nova()
        desenhar(vm)
        vm.mudarDestino("Recife, PE")
        vm.mudarVolta(d(4)) // volta antes da ida (5)
        regra.onNodeWithText("Criar viagem").performClick()
        regra.waitForIdle()

        assertEquals(FormularioViagem.CampoErro.VOLTA, vm.estado.value.campoErro)
        assertEquals("A volta precisa ser no dia da ida ou depois", vm.estado.value.erroSalvar)
        regra.onNode(hasContentDescription("Volta, 4 de julho")).assertIsFocused()
    }

    @Test fun digitarADiariaCalculaOTotal() {
        val vm = nova()
        desenhar(vm)
        regra.onNode(hasContentDescription("Diária, em reais")).performScrollTo().performTextInput("450")
        regra.waitForIdle()
        assertEquals("3.600,00", vm.estado.value.formulario!!.totalTexto)
    }

    @Test fun cancelarFechaSemPerguntar() {
        var voltou = false
        desenhar(nova()) { voltou = true }
        regra.onNodeWithText("Cancelar").performClick()
        regra.waitForIdle()
        assertTrue(voltou)
    }

    @Test fun criarComSucessoFecha() {
        val repo = FakeRepositorioViagens()
        val vm = nova(repo)
        var voltou = false
        desenhar(vm) { voltou = true }
        vm.mudarDestino("Cuiabá, MT")
        vm.editarTotal("2700")
        regra.onNodeWithText("Criar viagem").performClick()
        regra.waitUntil(30_000) { voltou }
        assertEquals(1, repo.viagensGravadas.size)
    }

    @Test fun editarMostraTituloEBotaoDeEditar() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemComGastosNoFim()
        repo.viagens.value = listOf(viagem)
        desenhar(editar(repo, viagem))
        regra.onNode(hasText("Editar viagem") and ehCabecalho).assertIsDisplayed()
        regra.onNode(hasContentDescription("Ida, 1 de julho")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Volta, 10 de julho")).assertIsDisplayed()
        regra.onNodeWithText("Salvar alterações").assertIsDisplayed()
    }

    @Test fun encurtarComGastosMostraOAviso() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemComGastosNoFim()
        repo.viagens.value = listOf(viagem)
        val vm = editar(repo, viagem)
        desenhar(vm)
        vm.mudarVolta(d(8))
        regra.onNodeWithText("Salvar alterações").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Encurtar a viagem?").assertIsDisplayed()
        regra.onNodeWithText("2 gastos de dias fora das novas datas serão excluídos.").assertIsDisplayed()
        regra.onNodeWithText("Salvar e excluir").assertIsDisplayed()
        assertTrue(repo.viagensGravadas.isEmpty())

        regra.onNodeWithText("Salvar e excluir").performClick()
        regra.waitUntil(30_000) { repo.viagensGravadas.isNotEmpty() }
        assertEquals(d(8), repo.viagensGravadas.single().volta)
    }

    @Test fun travaDeSincronizacaoApareceNoFormulario() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = d(1), volta = d(10)) // sem backendId
        repo.viagens.value = listOf(viagem)
        desenhar(editar(repo, viagem))
        regra.onNodeWithText("Salvar alterações").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("A viagem ainda está sincronizando. Tente editar daqui a pouco.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun fonte200PorCentoNaoQuebraNemEncolheToque() {
        desenhar(nova(), fontScale = 2f)
        regra.onNodeWithText("Criar viagem").assertIsDisplayed()
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }

    @Test fun simbolosDecorativosNaoAparecemNaArvore() {
        desenhar(nova())
        // O rótulo visível do campo e o "R$" ficam fora; quem fala é o campo.
        assertTrue(regra.onAllNodes(hasText("Total da viagem")).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodes(hasText("R$")).fetchSemanticsNodes().isEmpty())
    }
}
