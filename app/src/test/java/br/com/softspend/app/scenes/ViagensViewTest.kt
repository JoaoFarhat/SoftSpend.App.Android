package br.com.softspend.app.scenes

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.AcessoSemPlanos
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.ViagensViewModel
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para Viagens: os textos e seções do
 * §7.2, a fonte em 200% e os rótulos de acessibilidade ("Nova viagem", PDF).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViagensViewTest {
    @get:Rule val regra = createComposeRule()

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun vm(repo: Repositorio): ViagensViewModel = ViagensViewModel(repo, relogio)

    /** Emite a viagem uma vez e quebra como o SQLite; a releitura volta ao repositório bom. */
    private class RepositorioComViagensQuebradas(
        private val base: Repositorio,
        private val viagem: Viagem,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarViagens(): Flow<List<Viagem>> {
            chamadas++
            if (chamadas > 1) return base.observarViagens()
            return flow {
                emit(listOf(viagem))
                throw SQLiteException("página corrompida")
            }
        }
    }

    private fun desenhar(
        vm: ViagensViewModel,
        fontScale: Float = 1f,
        acesso: AcessoAssinatura = AcessoSemPlanos,
        irPara: (String) -> Unit = {},
    ) {
        regra.setContent {
            SoftSpendTema {
                if (fontScale == 1f) {
                    ViagensView(vm = vm, irPara = irPara, acesso = acesso)
                } else {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        ViagensView(vm = vm, irPara = irPara, acesso = acesso)
                    }
                }
            }
        }
        regra.waitForIdle()
    }

    /** "Comparar" fica sempre visível (como no iPhone) e abre `comparar_viagens`. */
    private fun compararApareceEAbre(viagens: List<br.com.softspend.app.models.Viagem>) {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = viagens
        var destino: String? = null
        desenhar(vm(repo)) { destino = it }
        regra.onNode(hasContentDescription("Comparar viagens")).assertIsDisplayed().performClick()
        assertEquals("comparar_viagens", destino)
    }

    @Test fun compararApareceSemViagem() = compararApareceEAbre(emptyList())

    @Test fun compararApareceComUmaViagem() =
        compararApareceEAbre(listOf(viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2))))

    @Test fun compararApareceComDuasViagens() = compararApareceEAbre(
        listOf(
            viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2)),
            viagemDeTeste(titulo = "Natal, RN", ida = d(3), volta = d(4)),
        ),
    )

    @Test fun compararSemAcessoNaoAbre() {
        var destino: String? = null
        val semAcesso = object : AcessoAssinatura {
            override fun exigirAcesso() = false
            override fun tratarErroDeAcesso(erro: Throwable) = false
        }
        desenhar(vm(FakeRepositorioViagens()), acesso = semAcesso) { destino = it }
        regra.onNode(hasContentDescription("Comparar viagens")).performClick()
        assertNull(destino)
    }

    private val indicadorDeProgresso = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    private fun afirmarSemRodinhaVisivel() {
        val visiveis = regra.onAllNodes(indicadorDeProgresso).fetchSemanticsNodes().filter {
            it.boundsInRoot.bottom >= 0f && it.boundsInRoot.right >= 0f
        }
        assertTrue("rodinha de carregamento visível: $visiveis", visiveis.isEmpty())
    }

    @Test fun vazioMostraTextoEBotao() {
        desenhar(vm(FakeRepositorioViagens()))
        regra.onNodeWithText("Nenhuma viagem ainda").assertIsDisplayed()
        regra.onNodeWithText("Nova viagem").assertIsDisplayed()
    }

    @Test fun falhaDeLeituraMostraTentarDeNovoSemVazioOuDadosVelhos() {
        val base = FakeRepositorioViagens()
        val viagem = viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10))
        base.viagens.value = listOf(viagem)
        desenhar(vm(RepositorioComViagensQuebradas(base, viagem)))

        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Nenhuma viagem ainda").assertDoesNotExist()
        regra.onNodeWithText("Agora").assertDoesNotExist()
        afirmarSemRodinhaVisivel()

        regra.onNodeWithText("OK").performClick()
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Agora").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    @Test fun secoesNaOrdemComEstados() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(
            viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10)),
            viagemDeTeste(titulo = "Foz do Iguaçu, PR", ida = d(20), volta = d(22)),
            viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2)),
        )
        desenhar(vm(repo))
        regra.onNodeWithText("Viagens").assertIsDisplayed()
        regra.onNodeWithText("Agora").assertIsDisplayed()
        regra.onNodeWithText("dia 5/10").assertIsDisplayed()
        regra.onNode(hasContentDescription("Nova viagem")).assertIsDisplayed()
        // A janela do teste é baixa (320x470): as seções de baixo pedem rolagem.
        regra.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Próximas"))
        regra.onNodeWithText("Próximas").assertIsDisplayed()
        regra.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Anteriores"))
        regra.onNodeWithText("Anteriores").assertIsDisplayed()
        regra.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasContentDescription("PDF de Recife"))
        regra.onNode(hasContentDescription("PDF de Recife")).assertIsDisplayed()
    }

    @Test fun proximaMostraTotalEAnteriorMostraGasto() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(
            // Sem uma viagem em andamento, a futura/encerrada vira o "Agora".
            viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10)),
            viagemDeTeste(titulo = "Foz do Iguaçu, PR", ida = d(20), volta = d(22), total = java.math.BigDecimal("1200")),
            viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2)),
        )
        desenhar(vm(repo))
        regra.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasContentDescription("Foz do Iguaçu, 20 a 22 de julho, total de R$ 1.200"))
        regra.onNode(hasContentDescription("Foz do Iguaçu, 20 a 22 de julho, total de R$ 1.200")).assertIsDisplayed()
        regra.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasContentDescription("Recife, 1 a 2 de julho, gastou R$ 0"))
        regra.onNode(hasContentDescription("Recife, 1 a 2 de julho, gastou R$ 0")).assertIsDisplayed()
    }

    @Test fun tocarNaViagemAbreDetalhe() {
        val repo = FakeRepositorioViagens()
        val ativa = viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10))
        val viagem = viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2))
        repo.viagens.value = listOf(ativa, viagem)
        var destino: String? = null
        desenhar(vm(repo)) { destino = it }
        regra.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasContentDescription("Recife, 1 a 2 de julho, gastou R$ 0"))
        regra.onNode(hasContentDescription("Recife, 1 a 2 de julho, gastou R$ 0")).performClick()
        assert(destino == "viagem/${viagem.id}")
    }

    @Test fun fonte200PorCentoNaoQuebraNemEncolheToque() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10)))
        desenhar(vm(repo), fontScale = 2f)
        regra.onNodeWithText("Agora").assertIsDisplayed()
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com ${h} de altura (< 48dp): $n" }
        }
    }
}
