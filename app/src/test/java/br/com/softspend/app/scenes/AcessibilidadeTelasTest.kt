package br.com.softspend.app.scenes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.viewmodels.NovaViagemViewModel
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import br.com.softspend.app.viewmodels.TodosGastosViewModel
import br.com.softspend.app.viewmodels.ViagensViewModel
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * §8 de `docs/telas-android.md`, varrido em cima das 6 telas do "pré-lançamento"
 * da Play: LoginView, RegisterView, RedefinirSenhaView, ViagensView,
 * NewCicloView e TodosGastosView.
 *
 * Por tela, com dados falsos:
 * 1. Todo nó clicável tem rótulo para o TalkBack (texto ou contentDescription,
 *    dele ou de um descendente não clicável) e área de toque ≥ 48 × 48 dp —
 *    conferido na fonte normal e na de 200%. A área é medida por `size` (o
 *    tamanho de layout): `boundsInRoot` encolhe com o recorte da janela de
 *    rolagem e não diz a área de toque.
 * 2. Com fonte em 200% (`Density(fontScale = 2f)`), nenhum texto de botão ou de
 *    valor fica cortado (a correção de preferência é soltar o `maxLines` — os
 *    textos seguem o iOS e não mudam). Títulos de linha com elipse de
 *    propósito ficam fora porque moram em subárvore `clearAndSetSemantics`; a
 *    frase inteira vai no contentDescription da linha. Textos de campo de
 *    edição (`BasicTextField`/`TextField`, inclusive placeholder) também ficam
 *    fora: o campo fala o contentDescription e o texto interno é de uma linha
 *    por natureza.
 * 3. O botão principal continua alcançável: `performScrollTo` + `assertIsDisplayed`
 *    quando mora no fim de um conteúdo rolável, `assertIsDisplayed` direto no
 *    rodapé fixo.
 *
 * `enableAccessibilityChecks()` do Compose ainda não existe no ui-test 1.8.2
 * (o hook público `setComposeAccessibilityValidator` precisa do validador do
 * Espresso/ATF, que não é dependência de teste): as checagens equivalentes —
 * rótulo, alvo de toque e corte de texto — são feitas aqui na mão.
 *
 * Sobre o corte de texto: `TextLayoutResult.hasVisualOverflow` não dá para
 * usar sob Robolectric. Sem `@GraphicsMode(NATIVE)` a medição de fonte é falsa
 * (~1 px por caractere); com NATIVE as métricas são reais, mas
 * `multiParagraph.width` volta sendo a constraint — aí
 * `didOverflowWidth = size < paragraph.width` acusa qualquer texto em
 * wrap-content. O teste monta o equivalente a partir das peças públicas do
 * `TextLayoutResult` (`cortado()`): quebra por `maxLines`
 * (`didExceedMaxLines`), altura limitada (`size.height < paragraph.height`) e
 * largura que não cabe quando não dá para quebrar linha
 * (`!softWrap && size.width < maxIntrinsicWidth`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcessibilidadeTelasTest {
    @get:Rule val regra = createComposeRule()

    private val varredura = VarreduraDeAcessibilidade(regra)

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val relogio = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    // Escopos vivos dos ViewModels (o cronômetro de reenvio da redefinição roda
    // em Dispatchers.Default de verdade): cancelados no fim de cada teste.
    private val escopos = mutableListOf<CoroutineScope>()

    @After fun cancelarEscopos() = escopos.forEach(CoroutineScope::cancel)

    private fun escopoDeTeste() = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { escopos += it }

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authDeTeste() = AuthService(
        usuario = GuardaUsuarioEmMemoria(),
        tokens = CofreDeTokensFalso(access = null, refresh = null),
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

    /** Repo com "Agora, MT" em andamento, "Foz do Iguaçu" futura e "Recife" passada. */
    private fun repoComViagens() = FakeRepositorioViagens().apply {
        viagens.value = listOf(
            viagemDeTeste(titulo = "Agora, MT", ida = d(1), volta = d(10)),
            viagemDeTeste(titulo = "Foz do Iguaçu, PR", ida = d(20), volta = d(22), total = BigDecimal("1200")),
            viagemDeTeste(titulo = "Recife, PE", ida = d(1), volta = d(2)),
        )
    }

    /** Cuiabá, 1 a 10/07, com "Almoço" R$ 80 sem foto no dia 3 (mesmo do TodosGastosViewTest). */
    private fun repoComGastos() = FakeRepositorioViagens().apply {
        val base = viagemDeTeste(titulo = "Cuiabá, MT", ida = d(1), volta = d(10))
        viagens.value = listOf(
            base.copy(
                dias = base.dias.map { dia ->
                    if (dia.data == d(3)) {
                        dia.copy(
                            gastos = listOf(
                                gastoDeTeste(titulo = "Almoço", valor = BigDecimal("80"), diaId = dia.id, comComprovante = false),
                            ),
                        )
                    } else {
                        dia
                    }
                },
            ),
        )
    }

    private fun vmRedefinicao(email: String = "joao@empresa.com") = RedefinirSenhaViewModel(
        email = email,
        api = FakeRedefinicaoSenhaAPI(),
        entrar = { _, _ -> true },
        escopo = escopoDeTeste(),
    )

    // region Telas (um setContent por teste)

    @Test fun loginViewRotulosEToque() {
        varredura.desenhar { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }
        varredura.conferirClicaveis("LoginView")
    }

    @Test fun loginViewFonte200() {
        varredura.desenhar(fontScale = 2f) { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }
        varredura.conferirClicaveis("LoginView @200%")
        varredura.conferirFonteGrande("LoginView")
        regra.onNode(hasText("Entrar") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun registerViewRotulosEToque() {
        varredura.desenhar { RegisterView(authService = authDeTeste(), aoVoltar = {}, aoEntrarComEmail = {}, aoEsqueciSenha = {}) }
        varredura.conferirClicaveis("RegisterView")
    }

    @Test fun registerViewFonte200() {
        varredura.desenhar(fontScale = 2f) {
            RegisterView(authService = authDeTeste(), aoVoltar = {}, aoEntrarComEmail = {}, aoEsqueciSenha = {})
        }
        varredura.conferirClicaveis("RegisterView @200%")
        varredura.conferirFonteGrande("RegisterView")
        // O botão principal fica no rodapé fixo: tem de continuar visível sem rolar.
        regra.onNode(hasText("Criar conta") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun redefinirSenhaViewEmailRotulosEToque() {
        varredura.desenhar { RedefinirSenhaView(vm = vmRedefinicao(), aoVoltar = {}) }
        varredura.conferirClicaveis("RedefinirSenhaView e-mail")
    }

    @Test fun redefinirSenhaViewEmailFonte200() {
        varredura.desenhar(fontScale = 2f) { RedefinirSenhaView(vm = vmRedefinicao(), aoVoltar = {}) }
        varredura.conferirClicaveis("RedefinirSenhaView e-mail @200%")
        varredura.conferirFonteGrande("RedefinirSenhaView e-mail")
        regra.onNode(hasText("Enviar código") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun redefinirSenhaViewCodigoRotulosEToque() {
        val vm = vmRedefinicao()
        runBlocking { vm.enviarCodigo() }
        varredura.desenhar { RedefinirSenhaView(vm = vm, aoVoltar = {}) }
        varredura.conferirClicaveis("RedefinirSenhaView código")
    }

    @Test fun redefinirSenhaViewCodigoFonte200() {
        // Etapa do código: "Redefinir senha", "Reenviar código" e "Usar outro e-mail".
        val vm = vmRedefinicao()
        runBlocking { vm.enviarCodigo() }
        varredura.desenhar(fontScale = 2f) { RedefinirSenhaView(vm = vm, aoVoltar = {}) }
        varredura.conferirClicaveis("RedefinirSenhaView código @200%")
        varredura.conferirFonteGrande("RedefinirSenhaView código")
        regra.onNode(hasText("Redefinir senha") and hasClickAction()).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Usar outro e-mail") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun viagensViewRotulosEToque() {
        val vm = ViagensViewModel(repoComViagens(), relogio)
        varredura.desenhar { ViagensView(vm = vm) }
        varredura.conferirClicaveis("ViagensView")
    }

    @Test fun viagensViewFonte200() {
        val vm = ViagensViewModel(repoComViagens(), relogio)
        varredura.desenhar(fontScale = 2f) { ViagensView(vm = vm) }
        varredura.conferirClicaveis("ViagensView @200%")
        varredura.conferirFonteGrande("ViagensView")
        regra.onNode(hasContentDescription("Nova viagem")).assertIsDisplayed()
    }

    @Test fun viagensViewVaziaFonte200() {
        // "Nenhuma viagem ainda" + o botão principal, com a fonte grande.
        val vm = ViagensViewModel(FakeRepositorioViagens(), relogio)
        varredura.desenhar(fontScale = 2f) { ViagensView(vm = vm) }
        varredura.conferirClicaveis("ViagensView vazia @200%")
        varredura.conferirFonteGrande("ViagensView vazia")
        regra.onNode(hasText("Nova viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun newCicloViewRotulosEToque() {
        val vm = NovaViagemViewModel(FakeRepositorioViagens(), relogio, SavedStateHandle())
        varredura.desenhar { NewCicloView(vm = vm, aoVoltar = {}) }
        varredura.conferirClicaveis("NewCicloView")
    }

    @Test fun newCicloViewFonte200() {
        val vm = NovaViagemViewModel(FakeRepositorioViagens(), relogio, SavedStateHandle())
        varredura.desenhar(fontScale = 2f) { NewCicloView(vm = vm, aoVoltar = {}) }
        varredura.conferirClicaveis("NewCicloView @200%")
        varredura.conferirFonteGrande("NewCicloView")
        regra.onNode(hasText("Criar viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun todosGastosViewRotulosEToque() {
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        varredura.desenhar { TodosGastosView(vm = vm, raiz = true) }
        // "Limpar busca" só existe com texto na busca.
        vm.mudarBusca("hotel")
        regra.waitForIdle()
        varredura.conferirClicaveis("TodosGastosView")
    }

    @Test fun todosGastosViewFonte200() {
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        varredura.desenhar(fontScale = 2f) { TodosGastosView(vm = vm, raiz = true) }
        varredura.conferirClicaveis("TodosGastosView @200%")
        varredura.conferirFonteGrande("TodosGastosView")
        regra.onNode(
            hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto") and hasClickAction(),
        ).performScrollTo().assertIsDisplayed()
    }

    @Test fun todosGastosViewEmpilhadaFonte200() {
        // Empilhada (raiz = false): a BarraDeNavegacao com "Voltar" entra na varredura.
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        varredura.desenhar(fontScale = 2f) { TodosGastosView(vm = vm, raiz = false, aoVoltar = {}) }
        varredura.conferirClicaveis("TodosGastosView empilhada @200%")
        varredura.conferirFonteGrande("TodosGastosView empilhada")
    }

    // endregion
}
