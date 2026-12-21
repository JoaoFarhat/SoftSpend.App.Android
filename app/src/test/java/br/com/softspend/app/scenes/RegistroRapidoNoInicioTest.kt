package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.services.CenarioDeSync
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.RegistroRapido
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.ResultadoRegistro
import br.com.softspend.app.services.assertValor
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu
import java.io.File
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Teste novo da fase 6b (docs/open-finance-e-atalhos-android.md §4.7): a
 * compra registrada pelo atalho **sem viagem aberta** aparece no aviso do
 * Início e na folha "Compras sem viagem" da 5e, e "Lançar em …" a leva para o
 * dia da compra, tirando-a da fila antes de gravar. Tudo de verdade: o
 * `RegistroRapido`, a fila num arquivo, o Room em memória e o `InicioViewModel`.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class RegistroRapidoNoInicioTest {
    @get:Rule val regra = createComposeRule()
    @get:Rule val pasta = TemporaryFolder()

    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")

    private val userId = "u1"
    private val s = CenarioDeSync(userId)
    private val usuario = GuardaUsuarioEmMemoria().apply { salvo = UserDTO(userId, "Ana", "ana", "ana@exemplo.com") }
    private val repo = RepositorioViagens(
        banco = s.banco,
        api = FakeListasAPI(),
        usuarioAtual = { userId },
        estaConectado = { false },
        semEspaco = { false },
        relogio = s.relogio,
    )
    private val fila by lazy { ComprasAguardandoViagem(File(pasta.root, ComprasAguardandoViagem.NOME_ARQUIVO)) }

    // O relógio do cenário está em 01/09/2026 15:00 UTC (12:00 em Brasília).
    @Before fun fixarFuso() = TimeZone.setDefault(TimeZone.getTimeZone(fuso))

    @After fun fechar() {
        TimeZone.setDefault(fusoOriginal)
        s.close()
    }

    /** O atalho, sem viagem nenhuma: a compra vai para a fila. */
    private fun registrarPeloAtalho() {
        val resultado = runBlocking {
            RegistroRapido.registrar(
                valor = "R$ 43,10",
                estabelecimento = "PIZZARIA SPOLETO",
                usuario = usuario,
                fila = fila,
                repositorio = repo,
                semEspaco = { false },
                agora = s.agora,
                fuso = fuso,
            )
        }
        assertTrue(resultado is ResultadoRegistro.GuardadoSemViagem)
    }

    private fun desenharInicio(semEspaco: Boolean = false) {
        val vm = InicioViewModel(
            repositorio = repo,
            relogio = RelogioDoDia(s.relogio) { fuso },
            fila = fila,
            usuarioId = { userId },
            semEspaco = { semEspaco },
            sincronizar = {},
        )
        regra.setContent {
            SoftSpendTema {
                InicioView(vm = vm, usuario = UsuarioMenu("Ana", "ana@exemplo.com"), sincronizando = false)
            }
        }
        esperarTexto("1 compra esperando uma viagem")
    }

    /** O Room emite fora da thread da tela: espera o texto aparecer (teto alto para o CI). */
    private fun esperarTexto(texto: String, substring: Boolean = false) {
        regra.waitUntil(30_000) {
            regra.onAllNodes(hasText(texto, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun semViagemACompraApareceNoAvisoDoInicioENaFolha() {
        registrarPeloAtalho()
        // Depois, a pessoa cria a viagem que cobre a data da compra.
        runBlocking { s.criarViagem(qtdDias = 3, titulo = "Cuiabá, MT") }

        desenharInicio()
        regra.onNodeWithText("1 compra esperando uma viagem").performScrollTo().assertIsDisplayed()

        regra.onNodeWithText("Ver").performScrollTo().performClick()
        esperarTexto("Compras sem viagem")
        regra.onNodeWithText("Pizzaria Spoleto").assertIsDisplayed()
        esperarTexto("Lançar em Cuiabá, MT", substring = true)

        regra.onNodeWithText("Lançar em Cuiabá, MT", substring = true).performScrollTo().performClick()
        // O Room responde fora da thread da tela e a volta para o ViewModel é
        // postada na fila principal: cada volta da espera a esvazia (`waitForIdle`).
        // Como a compra sai da fila antes de gravar, fila vazia sozinha não
        // prova que o gasto já existe — espera as duas coisas.
        regra.waitUntil(30_000) {
            regra.waitForIdle()
            fila.ler(userId).isEmpty() && runBlocking { s.gastos().size == 1 }
        }

        // Gravou no dia da compra (hoje, o primeiro dia da viagem), com o `criadoEm` da compra.
        val gasto = runBlocking { s.gastos() }.single()
        val diaDeHoje = runBlocking { s.dias() }.first()
        assertEquals(diaDeHoje.id, gasto.diaId)
        assertEquals("Pizzaria Spoleto", gasto.titulo)
        assertValor("43.10", gasto.valor)
        assertEquals(s.agora, gasto.criadoEm)
        assertValor("43.10", runBlocking { s.ciclo() }.gastoTotal)
    }

    /** A recusa por falta de espaço nem tira a compra da fila. */
    @Test fun lancarQueNaoGravaDeixaACompraNaFila() {
        registrarPeloAtalho()
        runBlocking { s.criarViagem(qtdDias = 3, titulo = "Cuiabá, MT") }

        desenharInicio(semEspaco = true)
        regra.onNodeWithText("Ver").performScrollTo().performClick()
        esperarTexto("Lançar em Cuiabá, MT", substring = true)
        regra.onNodeWithText("Lançar em Cuiabá, MT", substring = true).performScrollTo().performClick()
        regra.waitForIdle()

        assertEquals(1, fila.ler(userId).size)
        assertTrue(runBlocking { s.gastos() }.isEmpty())
    }
}
