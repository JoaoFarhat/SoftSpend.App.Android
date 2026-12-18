package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.CotacaoApi
import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.viewmodels.ComparacaoViagensViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import br.com.softspend.app.viewmodels.NovaViagemViewModel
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
import org.robolectric.annotation.GraphicsMode

/**
 * A mesma varredura do [AcessibilidadeTelasTest], agora nas telas que entraram
 * depois das três primeiras levas: Comparar viagens (com dados e vazia), o
 * Confirmar gasto em euro com a cotação, a sugestão da Nova viagem, o
 * consentimento da leitura e a ajuda do atalho.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcessibilidadeTelasNovasTest {
    @get:Rule val regra = createComposeRule()

    private val varredura = VarreduraDeAcessibilidade(regra)

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun d(n: Int, mes: Int = 7) = LocalDate.of(2026, mes, n)

    // region Comparar viagens

    /** Viagem encerrada com os [gastos] no primeiro dia e o total batendo com a soma. */
    private fun viagemComparavel(
        titulo: String,
        ida: LocalDate,
        volta: LocalDate = ida,
        gastos: List<Pair<Categoria, String>> = listOf(Categoria.ALIMENTACAO to "100"),
    ): Viagem {
        val base = viagemDeTeste(titulo = titulo, ida = ida, volta = volta, diaria = BigDecimal("100"))
        val soma = gastos.fold(BigDecimal.ZERO) { acc, (_, valor) -> acc.add(BigDecimal(valor)) }
        return base.copy(
            gastoTotal = soma,
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice != 0) {
                    dia
                } else {
                    dia.copy(
                        gastos = gastos.map { (categoria, valor) ->
                            gastoDeTeste(valor = BigDecimal(valor), diaId = dia.id).copy(categoria = categoria)
                        },
                    )
                }
            },
        )
    }

    /** Fortaleza dividida em três categorias e Recife só com alimentação. */
    private fun duasViagens(): List<Viagem> = listOf(
        viagemComparavel(
            titulo = "Fortaleza, CE",
            ida = d(10, 6),
            volta = d(16, 6),
            gastos = listOf(
                Categoria.ALIMENTACAO to "588",
                Categoria.TRANSPORTE to "420",
                Categoria.LAZER to "392",
            ),
        ),
        viagemComparavel(titulo = "Recife, PE", ida = d(1, 6), volta = d(2, 6)),
    )

    private fun esperarTexto(texto: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodes(hasText(texto)).fetchSemanticsNodes().isNotEmpty()
        }
        regra.waitForIdle()
    }

    private fun esperarDescricao(descricao: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodes(hasContentDescription(descricao, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        regra.waitForIdle()
    }

    private fun desenharComparacao(viagens: List<Viagem>, fontScale: Float = 1f) {
        val repo = FakeRepositorioViagens().apply { this.viagens.value = viagens }
        val vm = ComparacaoViagensViewModel(repo, relogio)
        varredura.desenhar(fontScale) { CompararViagensView(vm = vm, aoVoltar = {}) }
        if (viagens.size >= 2) esperarDescricao("Fortaleza") else esperarTexto("Compare suas viagens")
    }

    // endregion

    // region Confirmar gasto em euro

    private class CotacaoFalsa : CotacaoApi {
        override suspend fun cotacao(moeda: String): CotacaoSugerida =
            CotacaoSugerida(moeda, BigDecimal("6.21"))
    }

    /** Novo gasto numa viagem em euro, já com valor e descrição para o Salvar habilitar. */
    private fun desenharConfirmarEmEuro(fontScale: Float = 1f) {
        val viagem = viagemDeTeste(ida = d(1), volta = d(10)).copy(moeda = "EUR")
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = LancarGastoViewModel(
            repositorio = repo,
            relogio = relogio,
            salvo = SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())),
            cotacaoApi = CotacaoFalsa(),
        )
        varredura.desenhar(fontScale) {
            ConfirmarGastoView(vm = vm, rotuloVoltar = "Cancelar", aoVoltar = {})
        }
        regra.waitUntil(30_000) {
            vm.estado.value.rascunho.moeda == "EUR" && vm.estado.value.rascunho.cotacao != null
        }
        vm.mudarValor("12,50")
        vm.mudarTitulo("Jantar")
        regra.waitForIdle()
        esperarTexto("· = R$ 77,63")
    }

    // endregion

    // region Nova viagem com sugestão

    /** Viagem encerrada completa no aparelho (soma local = `gasto_total`). */
    private fun viagemEncerradaCompleta(ida: LocalDate, volta: LocalDate, gastoTotal: BigDecimal): Viagem {
        val base = viagemDeTeste(ida = ida, volta = volta).copy(gastoTotal = gastoTotal)
        return base.copy(
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice == 0) dia.copy(gastos = listOf(gastoDeTeste(valor = gastoTotal, diaId = dia.id))) else dia
            },
        )
    }

    /** Médias 150 e 200/dia, encerradas antes do "hoje" fixo (5/7): sugestão 175. */
    private fun repoComSugestao(): FakeRepositorioViagens = FakeRepositorioViagens().also { repo ->
        repo.viagens.value = listOf(
            viagemEncerradaCompleta(d(1), d(2), BigDecimal("300")),
            viagemEncerradaCompleta(d(3), d(4), BigDecimal("400")),
        )
    }

    private fun desenharNewCicloComSugestao(fontScale: Float = 1f) {
        val vm = NovaViagemViewModel(repoComSugestao(), relogio, SavedStateHandle())
        varredura.desenhar(fontScale) { NewCicloView(vm = vm, aoVoltar = {}) }
        regra.waitUntil(30_000) { vm.estado.value.textoSugestao != null }
        regra.waitForIdle()
        regra.onNodeWithText("Nas suas últimas viagens: R$ 175 por dia").assertExists()
        regra.onNodeWithText("Usar").assertExists()
    }

    // endregion

    // region Telas (um setContent por teste)

    @Test fun compararViagensComDuasRotulosEToque() {
        desenharComparacao(duasViagens())
        varredura.conferirClicaveis("CompararViagensView com 2 viagens")
    }

    @Test fun compararViagensComDuasFonte200() {
        desenharComparacao(duasViagens(), fontScale = 2f)
        varredura.conferirClicaveis("CompararViagensView com 2 viagens @200%")
        varredura.conferirFonteGrande("CompararViagensView com 2 viagens")
        regra.onNodeWithTag(TAG_GRAFICO_COMPARACAO).assertExists()
    }

    @Test fun compararViagensVaziaRotulosEToque() {
        desenharComparacao(emptyList())
        varredura.conferirClicaveis("CompararViagensView vazia")
    }

    @Test fun compararViagensVaziaFonte200() {
        desenharComparacao(emptyList(), fontScale = 2f)
        varredura.conferirClicaveis("CompararViagensView vazia @200%")
        varredura.conferirFonteGrande("CompararViagensView vazia")
        regra.onNode(hasText("Ver viagens") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun confirmarGastoEmEuroRotulosEToque() {
        desenharConfirmarEmEuro()
        varredura.conferirClicaveis("ConfirmarGastoView em euro")
    }

    @Test fun confirmarGastoEmEuroFonte200() {
        desenharConfirmarEmEuro(fontScale = 2f)
        varredura.conferirClicaveis("ConfirmarGastoView em euro @200%")
        varredura.conferirFonteGrande("ConfirmarGastoView em euro")
        regra.onNode(hasContentDescription("Moeda, Euro") and hasClickAction()).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Salvar gasto").assertIsDisplayed()
    }

    @Test fun newCicloComSugestaoRotulosEToque() {
        desenharNewCicloComSugestao()
        varredura.conferirClicaveis("NewCicloView com sugestão")
        regra.onNodeWithText("Nas suas últimas viagens: R$ 175 por dia").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Usar").performScrollTo().assertIsDisplayed()
    }

    @Test fun newCicloComSugestaoFonte200() {
        desenharNewCicloComSugestao(fontScale = 2f)
        varredura.conferirClicaveis("NewCicloView com sugestão @200%")
        varredura.conferirFonteGrande("NewCicloView com sugestão")
        regra.onNodeWithText("Nas suas últimas viagens: R$ 175 por dia").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Usar").performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Criar viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun consentimentoLeituraRotulosEToque() {
        varredura.desenhar { ConsentimentoLeituraView(aoResponder = {}) }
        varredura.conferirClicaveis("ConsentimentoLeituraView")
    }

    @Test fun consentimentoLeituraFonte200() {
        varredura.desenhar(fontScale = 2f) { ConsentimentoLeituraView(aoResponder = {}) }
        varredura.conferirClicaveis("ConsentimentoLeituraView @200%")
        varredura.conferirFonteGrande("ConsentimentoLeituraView")
        regra.onNode(hasText(TextosConsentimento.PERMITIR) and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasText(TextosConsentimento.RECUSAR) and hasClickAction()).assertIsDisplayed()
    }

    @Test fun comoUsarAtalhoRotulosEToque() {
        varredura.desenhar { ComoUsarAtalhoView(aoVoltar = {}, versaoSdk = 34) }
        varredura.conferirClicaveis("ComoUsarAtalhoView")
    }

    @Test fun comoUsarAtalhoFonte200() {
        varredura.desenhar(fontScale = 2f) { ComoUsarAtalhoView(aoVoltar = {}, versaoSdk = 34) }
        varredura.conferirClicaveis("ComoUsarAtalhoView @200%")
        varredura.conferirFonteGrande("ComoUsarAtalhoView")
        regra.onNode(hasText("Adicionar às Configurações rápidas") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
    }

    // endregion
}
