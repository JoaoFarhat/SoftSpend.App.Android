package br.com.softspend.app.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.scenes.BloqueioView
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.SyncManager
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A nota recebida pelo "Compartilhar" na navegação (regras 4 a 8 do plano):
 * sem conta, sem viagem, com viagem, com formulário aberto, com o app trancado
 * e na segunda abertura.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ReceberNotaNavegacaoTest {

    @get:Rule val regra = createComposeRule()

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun auth(logado: Boolean) = AuthService(
        usuario = GuardaUsuarioEmMemoria().apply {
            if (logado) salvo = UserDTO("u1", "Teste", "u1", "u1@x.com")
        },
        tokens = if (logado) {
            CofreDeTokensFalso(access = "access-velho", refresh = "refresh-velho")
        } else {
            CofreDeTokensFalso(access = null, refresh = null)
        },
        apiDeSessao = FakeRedefinicaoSenhaAPI(),
        apiDeListas = FakeListasAPI(),
        entrarNoServidor = { respostaAuth },
        registrarNoServidor = { respostaAuth },
        deletarContaNoServidor = {},
        apagarDadosLocais = {},
        lerRefreshTokenParaRevogar = { null },
        descartarTokensEmMemoria = {},
        revogarSessaoNoServidor = {},
        exclusoes = br.com.softspend.app.services.ExclusoesPendentesEmMemoria(),
        registrar = {},
    )

    /** Banco em memória e a leitura automática já respondida ("não"): a nota anexa sem a folha. */
    private fun container(auth: AuthService): ContainerDoApp {
        val contexto = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sync = SyncManager(
            escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            estaConectado = { true },
            usuarioAtual = { auth.usuarioAtual?.id },
            registrar = {},
        )
        val banco = bancoEmMemoria(contexto)
        return ContainerDoApp(
            authService = auth,
            syncManager = sync,
            relogio = RelogioDoDia(fuso = ::fusoDoCelular),
            estaConectado = { true },
            contexto = contexto,
            consentimento = ConsentimentoEmMemoria(leituraAutomatica = false),
        ).also {
            it.usarBanco(banco)
            it.prepararRepositorio(banco)
        }
    }

    private fun pdf() = NotaFiscal.Arquivo.Pdf(byteArrayOf(0x25, 0x50, 0x44, 0x46))

    /** Uma viagem de ontem a amanhã: em andamento, com o "+" no Início. */
    private fun criarViagemEmAndamento(container: ContainerDoApp): UUID = runBlocking {
        val repo = container.repositorio.value!!
        val hoje = container.relogio.hoje.value
        repo.criarViagem("Recife, PE", hoje.minusDays(1), hoje.plusDays(1), BigDecimal("900"))
        repo.observarViagens().first().single().id
    }

    private var nav: NavHostController? = null
    private var trancado by mutableStateOf(false)
    private var aberto by mutableStateOf(true)

    /** As abas por baixo da cortina de verdade (`BloqueioView`), como na `MainActivity`. */
    private fun abrirAbas(container: ContainerDoApp, repositorio: RepositorioViagens = container.repositorio.value!!) {
        regra.setContent {
            SoftSpendTema {
                BloqueioView(trancado = trancado, aoDesbloquear = {}, aoVoltar = {}, aoSair = {}) {
                    if (aberto) {
                        val controlador = rememberNavController()
                        nav = controlador
                        AbasApp(container = container, repositorio = repositorio, navAbas = controlador)
                    }
                }
            }
        }
    }

    private fun esperarTexto(texto: String) {
        regra.waitUntil(30_000) { regra.onAllNodesWithText(texto).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun rotaAtual(): String? = nav?.currentDestination?.route

    // Regra 6: sem conta.
    @Test fun semSessaoAvisaNoEntrarENaoGuarda() {
        val auth = auth(logado = false)
        val container = container(auth)
        container.notaRecebida.guardar(pdf())

        regra.setContent { SoftSpendTema { NavegacaoApp(authService = auth, container = container) } }

        esperarTexto(TextosNotaRecebida.SEM_CONTA)
        assertFalse(container.notaRecebida.aguardando)
        regra.onNodeWithText("OK").performClick()
        regra.waitForIdle()
        assertTrue(regra.onAllNodesWithText(TextosNotaRecebida.SEM_CONTA).fetchSemanticsNodes().isEmpty())
        regra.onNodeWithText("Os gastos da viagem a trabalho, no controle.").assertIsDisplayed()
    }

    // Regra 6: sem viagem aberta.
    @Test fun semViagemVaiAoInicioComOAvisoENaoGuarda() {
        val container = container(auth(logado = true))
        container.notaRecebida.guardar(pdf())

        abrirAbas(container)

        esperarTexto(TextosNotaRecebida.SEM_VIAGEM)
        assertFalse(container.notaRecebida.aguardando)
        assertEquals(Rotas.INICIO, rotaAtual())
        regra.onNodeWithText("OK").performClick()
        esperarTexto("Nenhuma viagem agora")
    }

    // Regra 4: abre o "Confirmar gasto" da viagem do "+" com a nota anexada.
    @Test fun comViagemAbreOConfirmarComANota() {
        val container = container(auth(logado = true))
        val cicloId = criarViagemEmAndamento(container)
        container.notaRecebida.guardar(pdf())

        abrirAbas(container)

        esperarTexto("Comprovante anexado")
        assertEquals(Rotas.LANCAR, rotaAtual())
        assertEquals(cicloId.toString(), nav!!.currentBackStackEntry!!.arguments!!.getString(LancarGastoViewModel.ARG_CICLO_ID))
        assertFalse(container.notaRecebida.aguardando)
    }

    // Regra 7: com formulário aberto, pergunta antes; "Descartar" troca o formulário pelo da nota.
    @Test fun formularioAbertoPerguntaAntesEDescartarAbreAnota() {
        val container = container(auth(logado = true))
        val cicloId = criarViagemEmAndamento(container)
        abrirAbas(container)
        esperarTexto("Fotografar comprovante")
        regra.runOnIdle { nav!!.navigate("lancar/$cicloId") }
        esperarTexto("Novo gasto")
        regra.onNode(hasContentDescription("Descrição")).performTextInput("Padaria")

        regra.runOnIdle { container.notaRecebida.guardar(pdf()) }

        esperarTexto(TextosNotaRecebida.DESCARTAR)
        // Ainda não mexeu no formulário.
        assertEquals(Rotas.LANCAR, rotaAtual())
        regra.onNodeWithText("Descartar").performClick()

        esperarTexto("Comprovante anexado")
        assertTrue(regra.onAllNodesWithText("Padaria").fetchSemanticsNodes().isEmpty())
        // O formulário de antes saiu da pilha: voltar leva ao Início.
        assertEquals(Rotas.INICIO, nav!!.previousBackStackEntry?.destination?.route)
    }

    // Regra 7 + 8: "Cancelar" mantém o que estava sendo preenchido e a nota não volta.
    @Test fun formularioAbertoCancelarMantemOFormularioEDescartaANota() {
        val container = container(auth(logado = true))
        val cicloId = criarViagemEmAndamento(container)
        abrirAbas(container)
        esperarTexto("Fotografar comprovante")
        regra.runOnIdle { nav!!.navigate("lancar/$cicloId") }
        esperarTexto("Novo gasto")
        regra.onNode(hasContentDescription("Descrição")).performTextInput("Padaria")

        regra.runOnIdle { container.notaRecebida.guardar(pdf()) }
        esperarTexto(TextosNotaRecebida.DESCARTAR)
        // O formulário também tem um "Cancelar": este é o da pergunta.
        regra.onAllNodesWithText("Cancelar").filterToOne(hasAnyAncestor(isDialog())).performClick()
        regra.waitForIdle()

        assertTrue(regra.onAllNodesWithText(TextosNotaRecebida.DESCARTAR).fetchSemanticsNodes().isEmpty())
        regra.onNodeWithText("Padaria").assertIsDisplayed()
        regra.onNodeWithText("Novo gasto").assertIsDisplayed()
        assertFalse(container.notaRecebida.aguardando)
    }

    // Regra 5: com o app trancado a nota espera e só aparece depois do desbloqueio.
    @Test fun bloqueioLigadoSoEntregaDepoisDeDestrancar() {
        val container = container(auth(logado = true))
        criarViagemEmAndamento(container)
        trancado = true
        container.notaRecebida.guardar(pdf())

        abrirAbas(container)
        regra.waitUntil(30_000) { rotaAtual() == Rotas.INICIO }
        regra.waitForIdle()
        // Trancado: nada foi tomado nem aberto por baixo da cortina.
        assertTrue(container.notaRecebida.aguardando)
        assertEquals(Rotas.INICIO, rotaAtual())

        trancado = false

        esperarTexto("Comprovante anexado")
        assertEquals(Rotas.LANCAR, rotaAtual())
        assertFalse(container.notaRecebida.aguardando)
    }

    // Regra 7 com o app trancado: a pergunta só aparece depois do desbloqueio, com o formulário intacto.
    @Test fun bloqueioLigadoComFormularioPerguntaSoDepoisDeDestrancar() {
        val container = container(auth(logado = true))
        val cicloId = criarViagemEmAndamento(container)
        abrirAbas(container)
        esperarTexto("Fotografar comprovante")
        regra.runOnIdle { nav!!.navigate("lancar/$cicloId") }
        esperarTexto("Novo gasto")
        regra.onNode(hasContentDescription("Descrição")).performTextInput("Padaria")

        trancado = true
        regra.waitForIdle()
        regra.runOnIdle { container.notaRecebida.guardar(pdf()) }
        regra.waitForIdle()
        assertTrue(container.notaRecebida.aguardando)
        assertTrue(regra.onAllNodesWithText(TextosNotaRecebida.DESCARTAR).fetchSemanticsNodes().isEmpty())

        trancado = false

        esperarTexto(TextosNotaRecebida.DESCARTAR)
        regra.onNodeWithText("Padaria").assertIsDisplayed()
    }

    // Regra 8: reabrir (recentes, tela recriada) não anexa de novo.
    @Test fun segundaAberturaNaoAnexaDeNovo() {
        val container = container(auth(logado = true))
        criarViagemEmAndamento(container)
        container.notaRecebida.guardar(pdf())
        abrirAbas(container)
        esperarTexto("Comprovante anexado")
        val primeira = nav

        // A tela some e volta (como a `MainActivity` recriada pelos recentes).
        aberto = false
        regra.waitForIdle()
        aberto = true
        regra.waitForIdle()
        regra.waitUntil(30_000) { nav !== primeira && rotaAtual() == Rotas.INICIO }
        esperarTexto("Fotografar comprovante")

        assertEquals(Rotas.INICIO, rotaAtual())
        assertNotEquals(Rotas.LANCAR, rotaAtual())
        assertTrue(regra.onAllNodesWithText("Comprovante anexado").fetchSemanticsNodes().isEmpty())
    }

    // Uma nota nova (o mesmo compartilhamento só vale uma vez, mas outro vale).
    @Test fun outroCompartilhamentoComOAppAbertoAbreDeNovo() {
        val container = container(auth(logado = true))
        criarViagemEmAndamento(container)
        abrirAbas(container)
        esperarTexto("Fotografar comprovante")

        regra.runOnIdle { container.notaRecebida.guardar(pdf()) }

        esperarTexto("Comprovante anexado")
        assertEquals(Rotas.LANCAR, rotaAtual())
    }
}
