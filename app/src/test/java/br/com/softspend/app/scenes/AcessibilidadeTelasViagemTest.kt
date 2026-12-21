package br.com.softspend.app.scenes

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.FormatoExportacao
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.ExportarAPI
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.FilaDeComprasAguardandoViagem
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.ResultadoLeitura
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.viewmodels.DetalheGastoViewModel
import br.com.softspend.app.viewmodels.DetalheViagemViewModel
import br.com.softspend.app.viewmodels.FecharViagemViewModel
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A mesma varredura do [AcessibilidadeTelasTest], agora nas telas em que a
 * pessoa passa a viagem: Início, Lançar gasto, Detalhe do gasto, Detalhe da
 * viagem e Fechar viagem.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcessibilidadeTelasViagemTest {
    @get:Rule val regra = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val varredura = VarreduraDeAcessibilidade(regra)

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    /** Cuiabá, 1 a 10/07, com dois gastos no dia 5 (o "hoje" do relógio). */
    private fun viagemEmAndamento(): Viagem {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(10))
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(5)) {
                    dia.copy(
                        gastos = listOf(
                            gastoDeTeste(
                                titulo = "Padaria",
                                valor = BigDecimal("30"),
                                diaId = dia.id,
                                criadoEm = Instant.parse("2026-07-05T13:20:00Z"),
                            ),
                            gastoDeTeste(
                                titulo = "Almoço",
                                valor = BigDecimal("80"),
                                diaId = dia.id,
                                criadoEm = Instant.parse("2026-07-05T16:42:00Z"),
                            ),
                        ),
                    )
                } else {
                    dia
                }
            },
        )
    }

    /** Viagem curta já sincronizada, com um gasto com foto e um sem foto. */
    private fun viagemParaFechar(): Viagem {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(3)).copy(backendId = 42)
        val dia = base.dias.first { it.data == d(1) }
        return base.copy(
            dias = base.dias.map {
                if (it.id == dia.id) {
                    it.copy(
                        gastos = listOf(
                            gastoDeTeste(titulo = "Hotel", valor = BigDecimal("500"), diaId = dia.id),
                            gastoDeTeste(titulo = "Táxi", valor = BigDecimal("40"), diaId = dia.id, comComprovante = false),
                        ),
                    )
                } else {
                    it
                }
            },
        )
    }

    private class FilaSemViagemFalsa(compras: List<CompraAguardandoViagem>) : FilaDeComprasAguardandoViagem {
        private val itens = compras.toMutableList()
        override fun ler(userId: String): List<CompraAguardandoViagem> = itens.filter { it.userId == userId }
        override fun contem(id: UUID): Boolean = itens.any { it.id == id }
        override fun adicionar(compra: CompraAguardandoViagem) { itens += compra }
        override fun remover(id: UUID): Boolean = itens.removeAll { it.id == id }
    }

    private fun compraDaFila() = CompraAguardandoViagem(
        id = UUID.randomUUID(),
        userId = "u1",
        valor = BigDecimal("43.10"),
        estabelecimento = "Spoleto",
        cartao = "Nubank",
        categoria = Categoria.ALIMENTACAO,
        recebidaEm = Instant.parse("2026-11-14T14:32:00Z"),
    )

    private class ExportarSemUso : ExportarAPI {
        override suspend fun exportarCiclo(
            cicloId: Long,
            formato: FormatoExportacao,
            gravar: suspend (InputStream, Long) -> File,
        ): File = throw UnsupportedOperationException("a varredura não exporta")
    }

    private fun esperarTexto(texto: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodes(hasText(texto)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun esperarDescricao(descricao: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodes(hasContentDescription(descricao)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Início durante a viagem, com dois gastos hoje e uma compra esperando na fila "sem viagem". */
    private fun desenharInicio(fontScale: Float = 1f) {
        val viagem = viagemEmAndamento()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = InicioViewModel(
            repo,
            relogio,
            fila = FilaSemViagemFalsa(listOf(compraDaFila())),
            usuarioId = { "u1" },
            despachanteIO = Dispatchers.Unconfined,
            sincronizar = {},
        )
        varredura.desenhar(fontScale) {
            InicioView(vm = vm, usuario = UsuarioMenu("João Farhat", "joao@x.com"), sincronizando = false)
        }
        esperarTexto("1 compra esperando uma viagem")
    }

    /** O confirmar do Lançar sem foto (sem passar pela câmera). */
    private fun desenharLancar(fontScale: Float = 1f) {
        val viagem = viagemEmAndamento()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = LancarGastoViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        varredura.desenhar(fontScale) { LancarGastoView(vm = vm, aoVoltar = {}) }
    }

    /** Detalhe de um gasto cuja nota cifrada do aparelho abre como foto. */
    private fun desenharDetalheGasto(fontScale: Float = 1f) {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(3))
        val dia = base.dias.first { it.data == d(2) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("80"), diaId = dia.id)
        val viagem = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val repo = FakeRepositorioViagens().apply {
            viagens.value = listOf(viagem)
            leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        }
        val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        val vm = DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gasto.id.toString())),
            lerNotaSalva = { repo.lerComprovante(it) },
            decodificar = { bitmap },
            trabalho = Dispatchers.Unconfined,
        )
        varredura.desenhar(fontScale) { DetalheGastoView(vm = vm, aoVoltar = {}) }
        esperarDescricao("Foto do comprovante. Ampliar")
    }

    /** Detalhe da viagem: a lista de Todos os gastos com o menu "Ações da viagem". */
    private fun desenharDetalheViagem(fontScale: Float = 1f) {
        val viagem = viagemEmAndamento()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = DetalheViagemViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        val lista = TodosGastosViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(TodosGastosViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        varredura.desenhar(fontScale) { DetalheViagemView(vm = vm, lista = lista, aoVoltar = {}) }
    }

    private fun desenharFecharViagem(fontScale: Float = 1f) {
        val viagem = viagemParaFechar()
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = FecharViagemViewModel(
            repositorio = repo,
            hoje = MutableStateFlow(d(5)),
            api = ExportarSemUso(),
            sincronizar = { Job().apply { complete() } },
            pastaCache = tmp.root,
            salvo = SavedStateHandle(mapOf(FecharViagemViewModel.ARG_CICLO_ID to viagem.id.toString())),
            despachoDeArquivo = Dispatchers.Unconfined,
        )
        varredura.desenhar(fontScale) {
            FecharViagemView(vm = vm, aoVoltar = {}, compartilhar = { _, _ -> })
        }
    }

    @Test fun inicioViewRotulosEToque() {
        desenharInicio()
        varredura.conferirClicaveis("InicioView")
    }

    @Test fun inicioViewFonte200() {
        desenharInicio(fontScale = 2f)
        varredura.conferirClicaveis("InicioView @200%")
        varredura.conferirFonteGrande("InicioView")
        regra.onNode(hasText("Fotografar comprovante") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun lancarGastoViewRotulosEToque() {
        desenharLancar()
        varredura.conferirClicaveis("LancarGastoView sem foto")
    }

    @Test fun lancarGastoViewFonte200() {
        desenharLancar(fontScale = 2f)
        varredura.conferirClicaveis("LancarGastoView sem foto @200%")
        varredura.conferirFonteGrande("LancarGastoView sem foto")
        regra.onNode(hasText("Salvar gasto")).assertIsDisplayed()
    }

    @Test fun detalheGastoViewRotulosEToque() {
        desenharDetalheGasto()
        varredura.conferirClicaveis("DetalheGastoView")
    }

    @Test fun detalheGastoViewFonte200() {
        desenharDetalheGasto(fontScale = 2f)
        varredura.conferirClicaveis("DetalheGastoView @200%")
        varredura.conferirFonteGrande("DetalheGastoView")
        regra.onNode(hasText("Apagar gasto") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun detalheViagemViewRotulosEToque() {
        desenharDetalheViagem()
        varredura.conferirClicaveis("DetalheViagemView")
    }

    @Test fun detalheViagemViewFonte200() {
        desenharDetalheViagem(fontScale = 2f)
        varredura.conferirClicaveis("DetalheViagemView @200%")
        varredura.conferirFonteGrande("DetalheViagemView")
        regra.onNode(hasContentDescription("Ações da viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun fecharViagemViewRotulosEToque() {
        desenharFecharViagem()
        varredura.conferirClicaveis("FecharViagemView")
    }

    @Test fun fecharViagemViewFonte200() {
        desenharFecharViagem(fontScale = 2f)
        varredura.conferirClicaveis("FecharViagemView @200%")
        varredura.conferirFonteGrande("FecharViagemView")
        regra.onNode(hasText("Gerar e compartilhar") and hasClickAction()).assertIsDisplayed()
    }
}
