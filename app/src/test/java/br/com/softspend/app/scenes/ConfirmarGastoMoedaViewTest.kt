package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.network.CotacaoApi
import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.io.IOException
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tela de lançar em outra moeda: seletor, linha "Cotação 6,21 · = R$ 77,63" e o Salvar sem cotação. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfirmarGastoMoedaViewTest {
    @get:Rule val regra = createComposeRule()

    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private class Cotacao(private val falhar: Boolean) : CotacaoApi {
        override suspend fun cotacao(moeda: String): CotacaoSugerida {
            if (falhar) throw IOException("sem internet")
            return CotacaoSugerida(moeda, BigDecimal("6.21"))
        }
    }

    private fun desenhar(moedaDaViagem: String, falhar: Boolean = false): LancarGastoViewModel {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)).copy(moeda = moedaDaViagem)
        repo.viagens.value = listOf(viagem)
        val vm = LancarGastoViewModel(
            repositorio = repo,
            relogio = relogio,
            salvo = SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())),
            cotacaoApi = Cotacao(falhar),
        )
        regra.setContent { SoftSpendTema { LancarGastoView(vm = vm, aoVoltar = {}) } }
        regra.waitForIdle()
        return vm
    }

    @Test fun gastoEmEuroMostraACotacaoEOValorEmReais() {
        desenhar("EUR")
        regra.onNode(hasContentDescription("Moeda, Euro") and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasContentDescription("Valor em euro")).performTextInput("12,50")
        regra.onNode(hasContentDescription("Descrição")).performScrollTo().performTextInput("Jantar")
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Cotação, reais por 1 euro")).assertIsDisplayed()
        regra.onNodeWithText("6,21").assertIsDisplayed()
        regra.onNodeWithText("· = R$ 77,63").assertIsDisplayed()
        regra.onNodeWithText("Cotação do Banco Central, sem IOF; ajuste se quiser.").assertIsDisplayed()
        regra.onNodeWithText("Salvar gasto").assertIsEnabled()
    }

    @Test fun semCotacaoOSalvarFicaDesligadoSemErro() {
        desenhar("USD", falhar = true)
        regra.onNode(hasContentDescription("Valor em dólar americano")).performTextInput("10")
        regra.onNode(hasContentDescription("Descrição")).performScrollTo().performTextInput("Táxi")
        regra.waitForIdle()
        regra.onNodeWithText("Digite a cotação (reais por 1 US$) para salvar.").assertIsDisplayed()
        regra.onNodeWithText("Salvar gasto").assertIsNotEnabled()
    }

    @Test fun viagemEmReaisNaoMostraACotacao() {
        desenhar("BRL")
        regra.onNode(hasContentDescription("Moeda, Real")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Cotação, reais por 1 real")).assertDoesNotExist()
    }

    @Test fun seletorTrocaParaOutraMoeda() {
        desenhar("BRL")
        regra.onNode(hasContentDescription("Moeda, Real") and hasClickAction()).performClick()
        regra.onNodeWithText("Libra esterlina (£)").performClick()
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Moeda, Libra esterlina")).assertIsDisplayed()
        regra.onNodeWithText("6,21").assertIsDisplayed()
    }
}
