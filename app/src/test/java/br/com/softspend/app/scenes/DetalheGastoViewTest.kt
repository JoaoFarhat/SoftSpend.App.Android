package br.com.softspend.app.scenes

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.ResultadoLeitura
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` e §12.7 de `docs/comprovante-android.md`
 * para o Detalhe do gasto: os textos do §7.6, a fonte em 200%, a semântica e o
 * bloco da nota nos quatro casos (foto que abre, PDF, nota que não abre com
 * "Descartar nota", sem comprovante com "Adicionar comprovante").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetalheGastoViewTest {
    @get:Rule val regra = createComposeRule()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)

    private fun viagem(
        comFoto: Boolean = true,
        comprovantePdf: Boolean = false,
        comprovanteUrl: String? = null,
        status: SyncStatus = SyncStatus.SYNCED,
        moedaOriginal: String? = null,
    ): Viagem {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val gasto = gastoDeTeste(
            titulo = "Almoço", valor = BigDecimal("80"), diaId = base.dias[1].id,
            comComprovante = comFoto, comprovantePdf = comprovantePdf, comprovanteUrl = comprovanteUrl,
            syncStatus = status, moedaOriginal = moedaOriginal,
        )
        return base.copy(dias = base.dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it })
    }

    private fun Viagem.gasto() = dias[1].gastos.single()

    private fun relogioDeTeste() = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-02T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private class RepositorioComGastoQuebrado(
        private val base: Repositorio,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> {
            chamadas++
            if (chamadas > 1) return base.observarGasto(gastoId)
            return flow { throw SQLiteException("página corrompida") }
        }
    }

    private fun desenhar(
        repo: Repositorio,
        gastoId: String,
        fontScale: Float = 1f,
        relogio: RelogioDoDia = relogioDeTeste(),
        lerNotaSalva: suspend (UUID) -> ResultadoLeitura? = { repo.lerComprovante(it) },
        decodificar: (ByteArray) -> Bitmap? = { bitmap },
        baixarFoto: suspend (String) -> ByteArray? = { null },
        aoVoltar: () -> Unit = {},
        irPara: (String) -> Unit = {},
    ): DetalheGastoViewModel {
        val vm = DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId)),
            lerNotaSalva = lerNotaSalva,
            decodificar = decodificar,
            baixarFoto = baixarFoto,
            trabalho = Dispatchers.Unconfined,
            relogio = relogio,
        )
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    DetalheGastoView(vm = vm, aoVoltar = aoVoltar, irPara = irPara)
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }

    @Test fun mostraNomeValorEAsQuatroLinhas() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())

        regra.onNode(hasText("Almoço") and ehCabecalho).assertIsDisplayed()
        regra.onNode(hasContentDescription("R$ 80,00")).assertIsDisplayed()
        // Cada linha é um nó só, "rótulo valor".
        regra.onNode(hasText("Data") and hasText("02/07", substring = true)).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Categoria") and hasText("Alimentação")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Comprovante") and hasText("anexado")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Envio") and hasText("Enviado")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Lançar de novo").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Apagar gasto").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Editar").assertIsDisplayed()
    }

    // MARK: §12.7 — os quatro casos do bloco da nota

    @Test fun notaQueAbreMostraFotoComAmpliar() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        desenhar(repo, v.gasto().id.toString())

        regra.onNode(hasContentDescription("Foto do comprovante. Ampliar")).assertIsDisplayed()
        regra.onNode(hasText("Comprovante") and hasText("anexado")).performScrollTo().assertIsDisplayed()

        // "Ampliar" abre a foto em tela cheia, o "Fechar" a sai.
        regra.onNode(hasContentDescription("Foto do comprovante. Ampliar")).performClick()
        regra.onNodeWithText("Fechar").assertDoesNotExist()
        regra.onNode(hasContentDescription("Fechar")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Fechar")).performClick()
        regra.onNode(hasContentDescription("Fechar")).assertDoesNotExist()
    }

    @Test fun notaPdfMostraPdfAnexado() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comprovantePdf = true)
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        desenhar(repo, v.gasto().id.toString())

        regra.onNode(hasContentDescription("Comprovante em PDF")).assertIsDisplayed()
        regra.onNode(hasText("PDF anexado")).assertIsDisplayed()
        // A caixa PDF não amplia nem oferece "Descartar".
        assertTrue(regra.onAllNodesWithText("Ampliar").fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodesWithText("Descartar nota").fetchSemanticsNodes().isEmpty())
    }

    @Test fun notaQueNaoAbreMostraAvisoEDescartar() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = ResultadoLeitura.NaoAbre
        desenhar(repo, v.gasto().id.toString())

        regra.onNodeWithText("A nota não abre neste aparelho").assertIsDisplayed()
        regra.onNode(hasText("Comprovante") and hasText("não abre")).performScrollTo().assertIsDisplayed()

        regra.onNodeWithText("Descartar nota").performClick()
        regra.onNodeWithText("Descartar a nota?").assertIsDisplayed()
        regra.onNodeWithText("A nota guardada não abre neste aparelho e sai do gasto. Não tem desfazer.").assertIsDisplayed()

        // O botão do diálogo é o último "Descartar nota" da árvore.
        regra.onAllNodesWithText("Descartar nota").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        regra.waitUntil(5_000) { repo.comprovantesRemovidos.isNotEmpty() }
        assertEquals(listOf(v.gasto().id), repo.comprovantesRemovidos)
    }

    @Test fun semComprovanteMostraAdicionarNaCaixaENaLinha() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comFoto = false, status = SyncStatus.PENDING)
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())

        // A caixa tracejada e o botão da linha.
        regra.onAllNodesWithText("Adicionar comprovante").assertCountEquals(2)
        regra.onNode(hasText("Envio") and hasText("Aguardando envio")).performScrollTo().assertIsDisplayed()

        regra.onAllNodesWithText("Adicionar comprovante").onFirst().performClick()
        regra.onNodeWithText("Tirar foto").assertIsDisplayed()
        regra.onNodeWithText("Escolher das fotos").assertIsDisplayed()
        regra.onNodeWithText("Escolher arquivo").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").performClick()
        regra.onNodeWithText("Tirar foto").assertDoesNotExist()
    }

    @Test fun fotoSoNoServidorBaixaSemNotaLocal() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comprovanteUrl = "https://x/comprovantes/1.jpg")
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = null // a nota saiu do aparelho; só resta a foto do servidor
        desenhar(repo, v.gasto().id.toString(), baixarFoto = { byteArrayOf(4, 5, 6) })

        regra.onNode(hasContentDescription("Foto do comprovante. Ampliar")).assertIsDisplayed()
    }

    @Test fun notaCarregandoNaoTemAmpliarNemAbreTelaCheia() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val trava = CompletableDeferred<ResultadoLeitura?>()
        desenhar(repo, v.gasto().id.toString(), lerNotaSalva = { trava.await() })

        regra.onNode(hasContentDescription("Carregando comprovante")).assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Foto do comprovante. Ampliar") and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodesWithText("Ampliar").fetchSemanticsNodes().isEmpty())

        regra.onNode(hasContentDescription("Carregando comprovante")).performTouchInput {
            down(center)
            up()
        }
        regra.onNode(hasContentDescription("Fechar")).assertDoesNotExist()
        trava.complete(null)
    }

    @Test fun fotoDoServidorBaixandoNaoTemAmpliarNemAbreTelaCheia() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comprovanteUrl = "https://x/comprovantes/1.jpg")
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = null
        val trava = CompletableDeferred<ByteArray?>()
        desenhar(repo, v.gasto().id.toString(), baixarFoto = { trava.await() })

        regra.onNode(hasContentDescription("Carregando comprovante")).assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Foto do comprovante. Ampliar") and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodesWithText("Ampliar").fetchSemanticsNodes().isEmpty())

        regra.onNode(hasContentDescription("Carregando comprovante")).performTouchInput {
            down(center)
            up()
        }
        regra.onNode(hasContentDescription("Fechar")).assertDoesNotExist()
        trava.complete(null)
    }

    @Test fun fotoDoServidorQueFalhouNaoTemAmpliarNemAbreTelaCheia() {
        val repo = FakeRepositorioViagens()
        val v = viagem(comprovanteUrl = "https://x/comprovantes/1.jpg")
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = null
        desenhar(repo, v.gasto().id.toString(), baixarFoto = { null })

        regra.onNode(hasContentDescription("Comprovante sem imagem")).assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Foto do comprovante. Ampliar") and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodesWithText("Ampliar").fetchSemanticsNodes().isEmpty())

        regra.onNode(hasContentDescription("Comprovante sem imagem")).performTouchInput {
            down(center)
            up()
        }
        regra.onNode(hasContentDescription("Fechar")).assertDoesNotExist()
    }

    @Test fun notaSemImagemNaoTemAmpliarNemAbreTelaCheia() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1))
        desenhar(repo, v.gasto().id.toString(), decodificar = { null })

        regra.onNode(hasContentDescription("Comprovante sem imagem")).assertIsDisplayed()
        assertTrue(regra.onAllNodes(hasContentDescription("Foto do comprovante. Ampliar") and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(regra.onAllNodesWithText("Ampliar").fetchSemanticsNodes().isEmpty())

        regra.onNode(hasContentDescription("Comprovante sem imagem")).performTouchInput {
            down(center)
            up()
        }
        regra.onNode(hasContentDescription("Fechar")).assertDoesNotExist()
    }

    @Test fun linhaComprovanteAbreTrocarRemover() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        desenhar(repo, v.gasto().id.toString())

        regra.onNode(hasText("Comprovante") and hasText("anexado") and hasClickAction())
            .performScrollTo().performClick()
        regra.onNodeWithText("Trocar comprovante").assertIsDisplayed()
        regra.onNodeWithText("Remover comprovante").performClick()
        regra.waitUntil(5_000) { repo.comprovantesRemovidos.isNotEmpty() }
        assertEquals(listOf(v.gasto().id), repo.comprovantesRemovidos)
    }

    // MARK: O resto da tela (§7.6 / §9.10–§9.12)

    @Test fun lancarDeNovoNavegaParaOLancarDeCopia() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val rotas = mutableListOf<String>()
        desenhar(repo, v.gasto().id.toString(), irPara = { rotas += it })

        regra.onNodeWithText("Lançar de novo").performScrollTo().performClick()
        regra.waitUntil(5_000) { rotas.isNotEmpty() }
        assertEquals(listOf("lancar/${v.id}?comFoto=false&copiarDe=${v.gasto().id}"), rotas)
    }

    @Test fun botaoLancarDeNovoApareceEmGastoDeOutraMoeda() {
        val repo = FakeRepositorioViagens()
        val v = viagem(moedaOriginal = "EUR")
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())

        regra.onNodeWithText("Lançar de novo").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Apagar gasto").performScrollTo().assertIsDisplayed()
    }

    @Test fun editarAbreOLancarDoGasto() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        var rota = ""
        desenhar(repo, v.gasto().id.toString(), irPara = { rota = it })
        regra.onNodeWithText("Editar").performClick()
        assertEquals("lancar/${v.id}/${v.gasto().id}", rota)
    }

    @Test fun apagarPedeConfirmacaoEVolta() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        var voltou = false
        desenhar(repo, v.gasto().id.toString(), aoVoltar = { voltou = true })

        regra.onNodeWithText("Apagar gasto").performScrollTo().performClick()
        regra.onNodeWithText("Apagar este gasto?").assertIsDisplayed()
        regra.onNodeWithText("Almoço, R$ 80,00. O gasto sai da viagem.").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()

        // O botão do diálogo é o último "Apagar gasto" da árvore.
        regra.onAllNodesWithText("Apagar gasto").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        regra.waitUntil(30_000) { voltou }
        assertEquals(listOf(v.gasto().id), repo.gastosApagados)
    }

    @Test fun apagarComFalhaMostraNaoDeuCerto() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val vm = desenhar(repo, v.gasto().id.toString())
        repo.erroNaProximaEscrita = IllegalStateException("x")
        vm.pedirApagar()
        vm.confirmarApagar()
        regra.waitForIdle()
        regra.onNodeWithText("Não deu certo").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível apagar o gasto. Tente novamente.").assertIsDisplayed()
        regra.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test fun gastoApagadoMostraNaoEncontrado() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString())
        repo.viagens.value = listOf(v.copy(dias = v.dias.map { it.copy(gastos = emptyList()) }))
        regra.waitForIdle()
        regra.onNodeWithText("Gasto não encontrado").assertIsDisplayed()
        assertTrue("sem gasto não há Editar", regra.onAllNodesWithText("Editar").fetchSemanticsNodes().isEmpty())
    }

    @Test fun falhaDeLeituraMostraTentarDeNovoSemNaoEncontrado() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val vm = desenhar(RepositorioComGastoQuebrado(repo), v.gasto().id.toString())

        assertTrue(vm.estado.value.leituraFalhou)
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Gasto não encontrado").assertDoesNotExist()
        assertTrue(regra.onAllNodesWithText("Editar").fetchSemanticsNodes().isEmpty())

        regra.onNodeWithText("OK").performClick()
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()

        regra.onNode(hasText("Almoço") and ehCabecalho).assertExists()
        regra.onNodeWithText("Tentar de novo").assertDoesNotExist()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        desenhar(repo, v.gasto().id.toString(), fontScale = 2f)
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }
}
