package br.com.softspend.app.scenes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para o Início: os textos do §7.1, a
 * fonte em 200% sem quebrar os alvos de toque e a semântica (cabeçalho, um nó
 * só na linha de gasto, rótulo do avatar).
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class InicioViewTest {
    @get:Rule val regra = createComposeRule()

    // `horaCurta` usa o fuso do aparelho; fixa o de Brasília para o teste não depender da máquina (o CI roda em UTC).
    private val fusoOriginal: TimeZone = TimeZone.getDefault()

    @Before fun fixarFuso() = TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))

    @After fun restaurarFuso() = TimeZone.setDefault(fusoOriginal)

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val usuario = UsuarioMenu("João Farhat", "joao@x.com")

    private fun relogio(dia: Int) = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-${"%02d".format(dia)}T12:00:00Z"), ZoneId.of("UTC")),
        fuso = fuso,
    )

    private fun vm(repo: FakeRepositorioViagens, dia: Int): InicioViewModel =
        InicioViewModel(repo, relogio(dia)) {}

    private fun desenhar(vm: InicioViewModel, fontScale: Float = 1f, irPara: (String) -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                if (fontScale == 1f) {
                    InicioView(vm = vm, usuario = usuario, sincronizando = false, irPara = irPara)
                } else {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        InicioView(vm = vm, usuario = usuario, sincronizando = false, irPara = irPara)
                    }
                }
            }
        }
        regra.waitForIdle()
    }

    @Test fun semViagemMostraVazioENovaViagem() {
        val repo = FakeRepositorioViagens()
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Nenhuma viagem agora").assertIsDisplayed()
        regra.onNodeWithText("Nova viagem").assertIsDisplayed()
    }

    @Test fun duranteMostraPassagemDiaEHoje() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Para Cuiabá").assertIsDisplayed()
        regra.onNodeWithText("Ainda dá para gastar hoje").assertIsDisplayed()
        regra.onNodeWithText("Hoje").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Nenhum gasto hoje").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Fotografar comprovante").performScrollTo().assertIsDisplayed()
        regra.onNode(lancarSemFoto).performScrollTo().assertIsDisplayed()
    }

    /** "Lançar sem foto": o "+" redondo (rótulo) lado a lado, ou a pílula com o texto em coluna. */
    private val lancarSemFoto =
        (hasText("Lançar sem foto") or hasContentDescription("Lançar sem foto")) and hasClickAction()

    /** Os dois botões do iOS (docs/comprovante-android.md §8.5): com foto abre a câmera, o "+" abre direto o confirmar. */
    @Test fun duranteOsDoisBotoesAbremOLancar() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        repo.viagens.value = listOf(viagem)
        val destinos = mutableListOf<String>()
        desenhar(vm(repo, 5)) { destinos += it }
        regra.onNodeWithText("Fotografar comprovante").performScrollTo().performClick()
        regra.onNode(lancarSemFoto).performScrollTo().performClick()
        assert(destinos == listOf("lancar/${viagem.id}?comFoto=true", "lancar/${viagem.id}")) { destinos.toString() }
    }

    /** Celular largo: o "+" redondo ao lado, só com o rótulo do TalkBack. */
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    @Test fun celularLargoPoeOMaisRedondoAoLado() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5))
        regra.onNode(hasContentDescription("Lançar sem foto") and hasClickAction()).performScrollTo().assertIsDisplayed()
        assert(regra.onAllNodes(hasText("Lançar sem foto")).fetchSemanticsNodes().isEmpty())
    }

    /** Fonte grande: os dois botões em coluna, e o "+" vira a pílula com o texto. */
    @Test fun fonteGrandePoeOsBotoesEmColuna() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5), fontScale = 1.5f)
        regra.onNodeWithText("Fotografar comprovante").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Lançar sem foto").performScrollTo().assertIsDisplayed()
    }

    @Test fun antesDaViagemMostraDicasEEditar() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 10), volta = LocalDate.of(2026, 7, 15)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Antes de viajar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Fotografe todo comprovante na hora, mesmo os pequenos.").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Editar viagem").performScrollTo().assertIsDisplayed()
    }

    @Test fun encerradaMostraFecharViagem() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 3)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Viagem encerrada").assertIsDisplayed()
        regra.onNodeWithText("Fechar viagem").performScrollTo().assertIsDisplayed()
    }

    @Test fun avatarAbreMenuDaConta() {
        val repo = FakeRepositorioViagens()
        var foiPerfil = false
        desenhar(vm(repo, 5)) { foiPerfil = it == "perfil" }
        regra.onNode(hasContentDescription("Menu da conta")).performClick()
        regra.onNodeWithText("Perfil e ajustes").assertIsDisplayed()
        regra.onNodeWithText("Sair").assertIsDisplayed()
        regra.onNodeWithText("Perfil e ajustes").performClick()
        assert(foiPerfil)
    }

    @Test fun gastoSemFotoMostraAlerta() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val hoje = viagem.dias.first { it.data == LocalDate.of(2026, 7, 5) }
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id, comComprovante = false))) else it
            }),
        )
        var destino: String? = null
        desenhar(vm(repo, 5)) { destino = it }
        regra.onNodeWithText("1 gasto sem foto").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Adicionar").performClick()
        assert(destino == "todos_gastos?filtro=sem_comprovante")
    }

    @Test fun fonte200PorCentoNaoQuebraNemEncolheToque() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5), fontScale = 2f)
        regra.onNodeWithText("Fotografar comprovante").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Lançar sem foto").performScrollTo().assertIsDisplayed()
        // Varre os alvos de toque: rola cada um para a área visível e confere os 48dp.
        val total = regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().size
        for (i in 0 until total) {
            val no = regra.onAllNodes(hasClickAction())[i]
            no.performScrollTo()
            val h = with(regra.density) { no.fetchSemanticsNode().boundsInRoot.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com ${h} de altura (< 48dp): ${no.fetchSemanticsNode()}" }
        }
    }

    @Test fun linhaDeGastoEUmNoSo() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val hoje = viagem.dias.first { it.data == LocalDate.of(2026, 7, 5) }
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id))) else it
            }),
        )
        desenhar(vm(repo, 5))
        // A linha inteira é um nó só com a frase completa.
        regra.onNode(hasContentDescription("Padaria, Alimentação, 13:42, R$ 30,00"))
            .performScrollTo().assertIsDisplayed()
    }
}
