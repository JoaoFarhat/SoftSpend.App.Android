package br.com.softspend.app.scenes

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.ArquivoRelatorio
import br.com.softspend.app.viewmodels.FecharViagemViewModel
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para o Fechar viagem: os textos do
 * §7.4 (resumo, checklist, formato, rodapé, diálogos), o "Resolver", o
 * formato escolhido com `selected`, a folha de compartilhar e a fonte em 200%.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FecharViagemViewTest {
    @get:Rule val regra = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private fun viagem(comGastos: Boolean = true): Viagem {
        val base = viagemDeTeste(
            titulo = "Cuiabá, MT", ida = d(1), volta = d(3),
            total = BigDecimal("1350"), diaria = BigDecimal("450"),
        ).copy(backendId = 42)
        if (!comGastos) return base
        val dia = base.dias[0]
        val gastos = listOf(
            gastoDeTeste(titulo = "Hotel", valor = BigDecimal("500"), diaId = dia.id, comComprovante = true),
            gastoDeTeste(titulo = "Táxi", valor = BigDecimal("40"), diaId = dia.id, comComprovante = false),
        )
        return base.copy(dias = listOf(dia.copy(gastos = gastos)) + base.dias.drop(1))
    }

    private class ExportarFalso : ExportarAPI {
        var chamadas = 0
        var resposta: () -> ByteArray = { byteArrayOf(1, 2, 3) }
        override suspend fun exportarCiclo(
            cicloId: Long,
            formato: FormatoExportacao,
            gravar: suspend (InputStream, Long) -> File,
        ): File {
            chamadas++
            val bytes = resposta()
            return gravar(ByteArrayInputStream(bytes), bytes.size.toLong())
        }
    }

    private val ehCabecalho = SemanticsMatcher("é cabeçalho") { it.config.getOrNull(SemanticsProperties.Heading) != null }
    private val ehRodinha = SemanticsMatcher("é indicador de progresso") {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null
    }

    /** Emite a viagem uma vez e quebra como o SQLite; a releitura volta ao repositório bom. */
    private class RepositorioComViagemQuebrada(
        private val base: Repositorio,
        private val viagem: Viagem,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarViagem(cicloId: UUID): Flow<Viagem?> {
            chamadas++
            if (chamadas > 1) return base.observarViagem(cicloId)
            return flow {
                emit(viagem)
                throw SQLiteException("página corrompida")
            }
        }
    }

    private fun desenhar(
        repo: Repositorio,
        v: Viagem,
        api: ExportarFalso = ExportarFalso(),
        fontScale: Float = 1f,
        irPara: (String) -> Unit = {},
        compartilhados: MutableList<ArquivoRelatorio> = mutableListOf(),
    ): FecharViagemViewModel {
        if (repo is FakeRepositorioViagens) repo.viagens.value = listOf(v)
        val vm = FecharViagemViewModel(
            repositorio = repo,
            hoje = MutableStateFlow(d(30)),
            api = api,
            // Sync que termina na hora (o envio de verdade é do SyncManager).
            sincronizar = { Job().apply { complete() } },
            pastaCache = tmp.root,
            salvo = SavedStateHandle(mapOf(FecharViagemViewModel.ARG_CICLO_ID to v.id.toString())),
            despachoDeArquivo = Dispatchers.Unconfined,
        )
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    FecharViagemView(
                        vm = vm,
                        aoVoltar = {},
                        irPara = irPara,
                        compartilhar = { _, arquivo -> compartilhados += arquivo },
                    )
                }
            }
        }
        regra.waitForIdle()
        return vm
    }

    @Test fun mostraResumoChecklistFormatoERodape() {
        desenhar(FakeRepositorioViagens(), viagem())

        regra.onNode(hasText("Fechar viagem") and ehCabecalho).assertIsDisplayed()
        regra.onNodeWithText("Cuiabá, 1 a 3 de julho").assertIsDisplayed()
        regra.onNode(hasContentDescription("Gasto R$ 540,00 de R$ 1.350")).assertIsDisplayed()
        regra.onNodeWithText("Sobrou R$ 810. Um dia passou da diária.").assertIsDisplayed()
        regra.onNode(hasText("Antes de gerar") and ehCabecalho).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("1 gasto com comprovante").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("1 sem foto").performScrollTo().assertIsDisplayed()
        regra.onNodeWithContentDescription("Resolver gastos sem foto").performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Formato") and ehCabecalho).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("PDF") and hasText("com as fotos")).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("CSV") and hasText("planilha")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Gerar e compartilhar").assertIsDisplayed().assertIsEnabled()
        regra.onNodeWithText("Dá para gerar mesmo com pendências; elas aparecem marcadas.").assertIsDisplayed()
    }

    @Test fun semGastosMostraNenhumGastoLancadoESemANota() {
        desenhar(FakeRepositorioViagens(), viagem(comGastos = false))

        regra.onNodeWithText("Nenhum gasto lançado").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Sobrou R$ 1.350. Nenhum dia passou da diária.").assertIsDisplayed()
        assertTrue(
            regra.onAllNodesWithText("Dá para gerar mesmo com pendências; elas aparecem marcadas.")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test fun falhaDeLeituraMostraTentarDeNovoSemRodinhaNemResumoZerado() {
        val repo = FakeRepositorioViagens()
        val v = viagem()
        repo.viagens.value = listOf(v)
        val vm = desenhar(RepositorioComViagemQuebrada(repo, v), v)

        assertTrue(vm.estado.value.leituraFalhou)
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Viagem").assertDoesNotExist()
        regra.onNodeWithText("R$ 0,00").assertDoesNotExist()
        regra.onNodeWithText("R$ 0").assertDoesNotExist()
        regra.onNodeWithText("0 gastos").assertDoesNotExist()
        regra.onNodeWithText("Nenhum gasto lançado").assertDoesNotExist()
        regra.onNodeWithText("1 gasto com comprovante").assertDoesNotExist()
        regra.onNodeWithText("Gerar e compartilhar").assertDoesNotExist()
        assertTrue(regra.onAllNodes(ehRodinha).fetchSemanticsNodes().isEmpty())

        regra.onNodeWithText("OK").performClick()
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Cuiabá, 1 a 3 de julho").assertIsDisplayed()
        regra.onNodeWithText("1 gasto com comprovante").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Gerar e compartilhar").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertDoesNotExist()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    @Test fun resolverAbreOsGastosSemFotoDaViagem() {
        val v = viagem()
        var rota = ""
        desenhar(FakeRepositorioViagens(), v, irPara = { rota = it })

        regra.onNodeWithContentDescription("Resolver gastos sem foto").performScrollTo().performClick()

        assertEquals("todos_gastos?filtro=sem_comprovante&cicloId=${v.id}", rota)
    }

    @Test fun formatoEscolhidoTemSelected() {
        desenhar(FakeRepositorioViagens(), viagem())

        regra.onNode(hasText("PDF") and hasText("com as fotos")).performScrollTo().assertIsSelected()
        regra.onNode(hasText("CSV") and hasText("planilha")).assertIsNotSelected().performClick()
        regra.waitForIdle()

        regra.onNode(hasText("CSV") and hasText("planilha")).assertIsSelected()
        regra.onNode(hasText("PDF") and hasText("com as fotos")).assertIsNotSelected()
    }

    @Test fun gerarAbreAFolhaDeCompartilharComOArquivo() {
        val compartilhados = mutableListOf<ArquivoRelatorio>()
        val vm = desenhar(FakeRepositorioViagens(), viagem(), compartilhados = compartilhados)

        regra.onNodeWithText("Gerar e compartilhar").performClick()
        regra.waitUntil(30_000) { compartilhados.isNotEmpty() }

        assertEquals("relatorio_Cuiabá-MT.pdf", compartilhados.single().arquivo.name)
        // A folha abriu uma vez; o estado já soltou o arquivo.
        regra.waitForIdle()
        assertEquals(null, vm.estado.value.arquivoPronto)
    }

    @Test fun pendenciasAbremODialogoDoIOS() {
        val repo = FakeRepositorioViagens()
        repo.alteracoesNaoEnviadas = { 1 }
        val api = ExportarFalso()
        desenhar(repo, viagem(), api = api)

        regra.onNodeWithText("Gerar e compartilhar").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("1 alteração ainda não foi enviada e fica fora do relatório").assertIsDisplayed()
        regra.onNodeWithText("Gerar assim mesmo").assertIsDisplayed()
        regra.onNodeWithText("Cancelar").assertIsDisplayed()
        assertEquals(0, api.chamadas)

        regra.onNodeWithText("Gerar assim mesmo").performClick()
        regra.waitUntil(30_000) { api.chamadas == 1 }
    }

    @Test fun semInternetMostraSemConexao() {
        val api = ExportarFalso().apply { resposta = { throw UnknownHostException("x") } }
        desenhar(FakeRepositorioViagens(), viagem(), api = api)

        regra.onNodeWithText("Gerar e compartilhar").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Sem conexão").assertIsDisplayed()
        regra.onNodeWithText("Você precisa estar online para exportar o relatório.").assertIsDisplayed()
        regra.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test fun fonte200PorCentoNaoEncolheToque() {
        desenhar(FakeRepositorioViagens(), viagem(), fontScale = 2f)
        regra.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val h = with(regra.density) { n.size.height.toDp() }
            assert(h >= 48.dp) { "Alvo de toque com $h de altura (< 48dp): $n" }
        }
    }
}
