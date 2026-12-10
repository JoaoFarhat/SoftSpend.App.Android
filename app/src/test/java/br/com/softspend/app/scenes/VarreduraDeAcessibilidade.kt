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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import br.com.softspend.app.tema.SoftSpendTema
import org.junit.Assert.assertTrue

internal class VarreduraDeAcessibilidade(private val regra: ComposeContentTestRule) {
    fun desenhar(fontScale: Float = 1f, conteudo: @Composable () -> Unit) {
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

    private fun SemanticsNode.escondidoDaAcessibilidade(): Boolean =
        config.getOrNull(SemanticsProperties.HideFromAccessibility) != null

    /** Clicável com rótulo falável e área ≥ 48 × 48 dp (§8). */
    fun conferirClicaveis(tela: String) {
        val problemas = mutableListOf<String>()
        varrer(hasClickAction()).forEach { no ->
            if (!no.escondidoDaAcessibilidade() && !no.temRotuloParaTalkBack() && !no.ehLinkInline()) {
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
            if (ancestral.config.getOrNull(SemanticsActions.OnClick) != null &&
                !ancestral.escondidoDaAcessibilidade()
            ) {
                return true
            }
            if (ancestral.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                !ancestral.escondidoDaAcessibilidade()
            ) {
                return true
            }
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
    fun conferirFonteGrande(tela: String) {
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
}
