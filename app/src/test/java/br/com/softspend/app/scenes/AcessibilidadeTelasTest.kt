package br.com.softspend.app.scenes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import br.com.softspend.app.tema.SoftSpendTema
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
import org.junit.Assert.assertTrue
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

    private fun desenhar(fontScale: Float = 1f, conteudo: @Composable () -> Unit) {
        regra.setContent {
            SoftSpendTema {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    conteudo()
                }
            }
        }
        regra.waitForIdle()
    }

    // region Varredura genérica

    /** Rolável na vertical ou na horizontal (LazyColumn, verticalScroll, horizontalScroll). */
    private val rolavel = SemanticsMatcher("rolável") {
        it.config.getOrNull(SemanticsActions.ScrollToIndex) != null ||
            it.config.getOrNull(SemanticsActions.ScrollBy) != null
    }

    /**
     * Rola cada contêiner rolável até o fim (nas duas direções) para compor os
     * itens de LazyColumn fora da janela e devolve os nós que casam com
     * [matcher]. Um `setContent` por teste: montagens diferentes viram testes
     * diferentes.
     */
    private fun varrer(matcher: SemanticsMatcher, unmerged: Boolean = false): List<SemanticsNode> {
        val vistos = linkedMapOf<Int, SemanticsNode>()
        repeat(8) {
            regra.onAllNodes(matcher, useUnmergedTree = unmerged).fetchSemanticsNodes()
                .forEach { vistos.putIfAbsent(it.id, it) }
            val rolaveis = regra.onAllNodes(rolavel, useUnmergedTree = unmerged).fetchSemanticsNodes()
            if (rolaveis.isEmpty()) return vistos.values.toList()
            rolaveis.indices.forEach { i ->
                runCatching {
                    regra.onAllNodes(rolavel, useUnmergedTree = unmerged)[i]
                        .performTouchInput { swipeUp(); swipeLeft() }
                }
                regra.waitForIdle()
            }
        }
        return vistos.values.toList()
    }

    /** Texto e descrição do próprio nó (já mesclados, quando o nó agrega filhos). */
    private fun SemanticsNode.rotuloProprio(): String {
        val partes = mutableListOf<String>()
        config.getOrNull(SemanticsProperties.ContentDescription)?.let { partes += it }
        config.getOrNull(SemanticsProperties.Text)?.let { textos -> partes += textos.map { it.text } }
        return partes.joinToString(" ").trim()
    }

    /**
     * O que o TalkBack tem para falar pelo clicável: o rótulo dele, ou o texto
     * de um descendente não clicável (botão com `Text` dentro sem mesclar).
     */
    private fun SemanticsNode.temRotuloParaTalkBack(prof: Int = 0): Boolean {
        if (rotuloProprio().isNotBlank()) return true
        if (prof >= 4) return false
        return children.any { filho ->
            filho.config.getOrNull(SemanticsActions.OnClick) == null && filho.temRotuloParaTalkBack(prof + 1)
        }
    }

    /**
     * `LinkAnnotation` dentro de um `Text` ("Termos de Uso" na frase de aceite):
     * alvo inline — a leitura sai do próprio texto do pai e o tamanho segue a
     * exceção do WCAG §2.5.8 para alvos em linha.
     */
    private fun SemanticsNode.ehLinkInline(): Boolean =
        config.getOrNull(SemanticsProperties.Text) == null &&
            config.getOrNull(SemanticsProperties.ContentDescription) == null &&
            parent?.config?.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true &&
            parent?.config?.getOrNull(SemanticsActions.OnClick) == null

    /** Clicável com rótulo falável e área ≥ 48 × 48 dp (§8). */
    private fun conferirClicaveis(tela: String) {
        val problemas = mutableListOf<String>()
        varrer(hasClickAction()).forEach { no ->
            if (!no.temRotuloParaTalkBack() && !no.ehLinkInline()) {
                problemas += "clicável sem rótulo para o TalkBack: $no"
            }
            if (!no.ehLinkInline()) {
                val w = with(regra.density) { no.size.width.toDp() }
                val h = with(regra.density) { no.size.height.toDp() }
                if (w < 48.dp || h < 48.dp) {
                    problemas += "alvo de toque com ${w.value.toInt()}x${h.value.toInt()}dp (< 48): ${no.rotuloProprio().ifBlank { "$no" }}"
                }
            }
        }
        assertTrue("[$tela]\n" + problemas.joinToString("\n"), problemas.isEmpty())
    }

    // endregion

    // region Texto cortado na fonte grande

    private val temLayoutDeTexto = SemanticsMatcher("tem layout de texto") {
        it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null
    }

    /**
     * O nó mora dentro de algo clicável ou de um `Role.Button`: o texto é o
     * rótulo. `clearAndSetSemantics` no caminho esconde a subárvore do
     * TalkBack — o título cortado de uma linha não é texto de botão.
     */
    private fun SemanticsNode.dentroDeInterativo(): Boolean {
        if (config.isClearingSemantics) return false
        var ancestral = parent
        while (ancestral != null) {
            if (ancestral.config.isClearingSemantics) return false
            if (ancestral.config.getOrNull(SemanticsActions.SetText) != null ||
                ancestral.config.getOrNull(SemanticsProperties.EditableText) != null
            ) {
                return false
            }
            if (ancestral.config.getOrNull(SemanticsActions.OnClick) != null) return true
            if (ancestral.config.getOrNull(SemanticsProperties.Role) == Role.Button) return true
            ancestral = ancestral.parent
        }
        return false
    }

    /** O nó mora dentro de um campo de edição (placeholder/texto interno): fora do escopo. */
    private fun SemanticsNode.dentroDeCampoEditavel(): Boolean {
        var ancestral = parent
        while (ancestral != null) {
            if (ancestral.config.getOrNull(SemanticsActions.SetText) != null ||
                ancestral.config.getOrNull(SemanticsProperties.EditableText) != null
            ) {
                return true
            }
            ancestral = ancestral.parent
        }
        return false
    }

    /** Texto que mostra dinheiro ("R$ 80,00", "80,00 de 450"): não pode cortar. */
    private fun SemanticsNode.ehValor(): Boolean {
        val texto = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        return Regex("\\d{1,3}(\\.\\d{3})*,\\d{2}").containsMatchIn(texto)
    }

    /**
     * "Visualmente cortado" montado à mão, porque `hasVisualOverflow` não é
     * confiável sob Robolectric (ver KDoc da classe): quebrou por `maxLines`,
     * a altura ficou menor que a do parágrafo, ou a largura não coube num texto
     * que não pode quebrar linha (`!softWrap` — rótulos de uma linha só).
     */
    private fun TextLayoutResult.cortado(): Boolean =
        multiParagraph.didExceedMaxLines ||
            size.height + 0.5f < multiParagraph.height ||
            (!layoutInput.softWrap && size.width + 0.5f < multiParagraph.maxIntrinsicWidth)

    /**
     * Nenhum texto de botão (dentro de clicável) ou de valor fica cortado na
     * fonte de 200% — na árvore NÃO mesclada, para chegar a cada `Text` real.
     */
    private fun conferirFonteGrande(tela: String) {
        val cortados = mutableListOf<String>()
        varrer(temLayoutDeTexto, unmerged = true).forEach { no ->
            val layouts = mutableListOf<TextLayoutResult>()
            no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            if (layouts.firstOrNull()?.cortado() != true) return@forEach
            if (no.dentroDeCampoEditavel()) return@forEach
            if (no.dentroDeInterativo() || no.ehValor()) {
                cortados += "\"${no.rotuloProprio()}\" (${no.boundsInRoot})"
            }
        }
        assertTrue(
            "[$tela] texto cortado na fonte 200%:\n" + cortados.joinToString("\n"),
            cortados.isEmpty(),
        )
    }

    // endregion

    // region Telas (um setContent por teste)

    @Test fun loginViewRotulosEToque() {
        desenhar { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }
        conferirClicaveis("LoginView")
    }

    @Test fun loginViewFonte200() {
        desenhar(fontScale = 2f) { LoginView(authService = authDeTeste(), aoCriarConta = {}, aoEsqueciSenha = {}) }
        conferirClicaveis("LoginView @200%")
        conferirFonteGrande("LoginView")
        regra.onNode(hasText("Entrar") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun registerViewRotulosEToque() {
        desenhar { RegisterView(authService = authDeTeste(), aoVoltar = {}, aoEntrarComEmail = {}, aoEsqueciSenha = {}) }
        conferirClicaveis("RegisterView")
    }

    @Test fun registerViewFonte200() {
        desenhar(fontScale = 2f) {
            RegisterView(authService = authDeTeste(), aoVoltar = {}, aoEntrarComEmail = {}, aoEsqueciSenha = {})
        }
        conferirClicaveis("RegisterView @200%")
        conferirFonteGrande("RegisterView")
        // O botão principal fica no rodapé fixo: tem de continuar visível sem rolar.
        regra.onNode(hasText("Criar conta") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun redefinirSenhaViewEmailRotulosEToque() {
        desenhar { RedefinirSenhaView(vm = vmRedefinicao(), aoVoltar = {}) }
        conferirClicaveis("RedefinirSenhaView e-mail")
    }

    @Test fun redefinirSenhaViewEmailFonte200() {
        desenhar(fontScale = 2f) { RedefinirSenhaView(vm = vmRedefinicao(), aoVoltar = {}) }
        conferirClicaveis("RedefinirSenhaView e-mail @200%")
        conferirFonteGrande("RedefinirSenhaView e-mail")
        regra.onNode(hasText("Enviar código") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun redefinirSenhaViewCodigoRotulosEToque() {
        val vm = vmRedefinicao()
        runBlocking { vm.enviarCodigo() }
        desenhar { RedefinirSenhaView(vm = vm, aoVoltar = {}) }
        conferirClicaveis("RedefinirSenhaView código")
    }

    @Test fun redefinirSenhaViewCodigoFonte200() {
        // Etapa do código: "Redefinir senha", "Reenviar código" e "Usar outro e-mail".
        val vm = vmRedefinicao()
        runBlocking { vm.enviarCodigo() }
        desenhar(fontScale = 2f) { RedefinirSenhaView(vm = vm, aoVoltar = {}) }
        conferirClicaveis("RedefinirSenhaView código @200%")
        conferirFonteGrande("RedefinirSenhaView código")
        regra.onNode(hasText("Redefinir senha") and hasClickAction()).performScrollTo().assertIsDisplayed()
        regra.onNode(hasText("Usar outro e-mail") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun viagensViewRotulosEToque() {
        val vm = ViagensViewModel(repoComViagens(), relogio)
        desenhar { ViagensView(vm = vm) }
        conferirClicaveis("ViagensView")
    }

    @Test fun viagensViewFonte200() {
        val vm = ViagensViewModel(repoComViagens(), relogio)
        desenhar(fontScale = 2f) { ViagensView(vm = vm) }
        conferirClicaveis("ViagensView @200%")
        conferirFonteGrande("ViagensView")
        regra.onNode(hasContentDescription("Nova viagem")).assertIsDisplayed()
    }

    @Test fun viagensViewVaziaFonte200() {
        // "Nenhuma viagem ainda" + o botão principal, com a fonte grande.
        val vm = ViagensViewModel(FakeRepositorioViagens(), relogio)
        desenhar(fontScale = 2f) { ViagensView(vm = vm) }
        conferirClicaveis("ViagensView vazia @200%")
        conferirFonteGrande("ViagensView vazia")
        regra.onNode(hasText("Nova viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun newCicloViewRotulosEToque() {
        val vm = NovaViagemViewModel(FakeRepositorioViagens(), relogio, SavedStateHandle())
        desenhar { NewCicloView(vm = vm, aoVoltar = {}) }
        conferirClicaveis("NewCicloView")
    }

    @Test fun newCicloViewFonte200() {
        val vm = NovaViagemViewModel(FakeRepositorioViagens(), relogio, SavedStateHandle())
        desenhar(fontScale = 2f) { NewCicloView(vm = vm, aoVoltar = {}) }
        conferirClicaveis("NewCicloView @200%")
        conferirFonteGrande("NewCicloView")
        regra.onNode(hasText("Criar viagem") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun todosGastosViewRotulosEToque() {
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        desenhar { TodosGastosView(vm = vm, raiz = true) }
        // "Limpar busca" só existe com texto na busca.
        vm.mudarBusca("hotel")
        regra.waitForIdle()
        conferirClicaveis("TodosGastosView")
    }

    @Test fun todosGastosViewFonte200() {
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        desenhar(fontScale = 2f) { TodosGastosView(vm = vm, raiz = true) }
        conferirClicaveis("TodosGastosView @200%")
        conferirFonteGrande("TodosGastosView")
        regra.onNode(
            hasContentDescription("Almoço, Alimentação, R$ 80,00, falta a foto") and hasClickAction(),
        ).performScrollTo().assertIsDisplayed()
    }

    @Test fun todosGastosViewEmpilhadaFonte200() {
        // Empilhada (raiz = false): a BarraDeNavegacao com "Voltar" entra na varredura.
        val vm = TodosGastosViewModel(repoComGastos(), relogio, SavedStateHandle())
        desenhar(fontScale = 2f) { TodosGastosView(vm = vm, raiz = false, aoVoltar = {}) }
        conferirClicaveis("TodosGastosView empilhada @200%")
        conferirFonteGrande("TodosGastosView empilhada")
    }

    // endregion
}
