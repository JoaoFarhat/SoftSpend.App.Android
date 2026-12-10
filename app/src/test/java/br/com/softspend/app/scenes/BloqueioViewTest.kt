package br.com.softspend.app.scenes

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.componentes.DialogoDeErro
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.LancarGastoViewModel
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A cortina do bloqueio do app (`scenes/BloqueioView.kt`): trancado, nenhum
 * texto de gasto fica na árvore de semântica (a que o TalkBack lê); diálogo,
 * menu ou folha do app não se compõe (nem acima da cortina nem numa janela
 * legível por baixo); e o que estava aberto/digitado volta intacto ao
 * destrancar (a tela nunca sai da composição).
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class BloqueioViewTest {

    @get:Rule val regra = createComposeRule()

    private var trancado by mutableStateOf(false)
    private var desbloqueios = 0
    private var saidas = 0

    private fun desenhar(conteudo: @androidx.compose.runtime.Composable () -> Unit) {
        regra.setContent {
            SoftSpendTema {
                BloqueioView(
                    trancado = trancado,
                    aoDesbloquear = { desbloqueios++ },
                    aoVoltar = {},
                    aoSair = { saidas++ },
                    conteudo = conteudo,
                )
            }
        }
        regra.waitForIdle()
    }

    private fun existe(texto: String) = regra.onAllNodesWithText(texto).fetchSemanticsNodes().isNotEmpty()

    @Test fun trancadoNenhumTextoDeGastoNaArvore() {
        desenhar {
            Column {
                Text("Almoço no aeroporto")
                Text("R$ 42,00")
                Text("Hoje ainda sobra R$ 300,00")
            }
        }
        assertTrue(existe("Almoço no aeroporto"))

        trancado = true
        regra.waitForIdle()

        for (texto in listOf("Almoço no aeroporto", "R$ 42,00", "Hoje ainda sobra R$ 300,00")) {
            assertTrue("\"$texto\" não pode estar na árvore trancado", !existe(texto))
        }
        regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()
        regra.onNodeWithText(TextosBloqueio.SAIR).assertIsDisplayed()

        regra.onNodeWithText(TextosBloqueio.BOTAO).performClick()
        assertEquals(1, desbloqueios)
        assertEquals(0, saidas)

        // O desbloqueio deu certo: tudo volta.
        trancado = false
        regra.waitForIdle()
        regra.onNodeWithText("Almoço no aeroporto").assertIsDisplayed()
        regra.onNodeWithText(TextosBloqueio.TITULO).assertDoesNotExist()
    }

    /** Regras 4 e 5: "Sair da conta" na cortina (quem perdeu o desbloqueio não fica preso fora). */
    @Test fun sairDaContaNaCortina() {
        desenhar { Text("Almoço no aeroporto") }
        trancado = true
        regra.waitForIdle()

        regra.onNodeWithText(TextosBloqueio.SAIR).performClick()

        assertEquals(1, saidas)
        assertEquals(0, desbloqueios)
    }

    /**
     * Um `AlertDialog` aberto antes de trancar é outra janela, fora do
     * `clearAndSetSemantics` da janela principal: ele não pode continuar na
     * árvore, alcançável pelo TalkBack. Some ao trancar e, como o estado da
     * tela ficou guardado, volta ao destrancar.
     */
    @Test fun dialogoAbertoNaoExisteNaArvoreTrancada() {
        desenhar {
            QuandoDestrancado {
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text("Excluir conta permanentemente?") },
                    text = { Text("Gasto de R$ 42,00") },
                    confirmButton = { TextButton(onClick = {}) { Text("Excluir minha conta") } },
                )
            }
        }
        regra.onNodeWithText("Excluir conta permanentemente?").assertIsDisplayed()

        trancado = true
        regra.waitForIdle()

        regra.onNodeWithText("Excluir conta permanentemente?").assertDoesNotExist()
        regra.onNodeWithText("Gasto de R$ 42,00").assertDoesNotExist()
        regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()

        trancado = false
        regra.waitForIdle()
        regra.onNodeWithText("Excluir conta permanentemente?").assertIsDisplayed()
        regra.onNodeWithText("Gasto de R$ 42,00").assertIsDisplayed()
    }

    /**
     * O estado `rememberSaveable` dentro da própria janela (o caso do modo de
     * digitação do `DatePicker` do Material) atravessa a desmontagem do bloqueio
     * quando o `SaveableStateHolder` fica fora dela: o texto parcial volta ao destrancar.
     */
    @Test fun textoDigitadoDentroDoDialogoVoltaAoDestrancar() {
        desenhar {
            val estadoJanela = rememberSaveableStateHolder()
            QuandoDestrancado {
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text("Escolher data") },
                    text = {
                        estadoJanela.SaveableStateProvider("campo") {
                            CampoInternoDoDialogo()
                        }
                    },
                    confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                )
            }
        }

        regra.onNode(hasContentDescription("Campo interno do diálogo")).performTextInput("1207")
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Campo interno do diálogo") and hasText("1207")).assertIsDisplayed()

        trancado = true
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Campo interno do diálogo")).assertDoesNotExist()

        trancado = false
        regra.waitForIdle()
        regra.onNode(hasContentDescription("Campo interno do diálogo") and hasText("1207")).assertIsDisplayed()
    }

    /**
     * Um erro que chega da sincronização já com o app trancado fica guardado
     * no estado e espera o desbloqueio; a janela dele nunca abre por cima da cortina.
     */
    @Test fun erroQueChegaTrancadoNaoAbrePorCima() {
        var erro by mutableStateOf<MensagemDeErro?>(null)
        desenhar {
            DialogoDeErro(erro = erro, aoFechar = { erro = null })
        }

        trancado = true
        regra.waitForIdle()
        erro = MensagemDeErro(mensagem = "A sincronização falhou")
        regra.waitForIdle()

        regra.onNodeWithText("A sincronização falhou").assertDoesNotExist()
        regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()

        trancado = false
        regra.waitForIdle()
        regra.onNodeWithText("A sincronização falhou").assertIsDisplayed()
    }

    /**
     * Ao destrancar, o diálogo volta com o mesmo conteúdo e a tela de baixo
     * volta sem perder o que estava digitado.
     */
    @Test fun destrancarDialogoERascunhoVoltamComoEstavam() {
        val relogio = RelogioDoDia(
            relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
            fuso = { ZoneId.of("America/Sao_Paulo") },
        )
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = LancarGastoViewModel(
            repo,
            relogio,
            SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to viagem.id.toString())),
        )
        var dialogoAberto by mutableStateOf(false)
        desenhar {
            LancarGastoView(vm = vm, aoVoltar = {})
            if (dialogoAberto) {
                QuandoDestrancado {
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text("Apagar gasto de R$ 43,10?") },
                        text = { Text("A confirmação continua aqui depois do desbloqueio.") },
                        confirmButton = { TextButton(onClick = {}) { Text("Apagar gasto") } },
                    )
                }
            }
        }

        regra.onNode(hasContentDescription("Valor em reais")).performTextInput("43,10")
        regra.onNode(hasContentDescription("Descrição")).performScrollTo().performTextInput("Almoço")
        regra.waitForIdle()
        val antes = vm.estado.value.rascunho
        assertEquals("Almoço", antes.titulo)
        dialogoAberto = true
        regra.waitForIdle()
        regra.onNodeWithText("Apagar gasto de R$ 43,10?").assertIsDisplayed()

        trancado = true
        regra.waitForIdle()
        assertTrue(!existe("Almoço"))
        regra.onNodeWithText("Apagar gasto de R$ 43,10?").assertDoesNotExist()
        regra.onNodeWithText("A confirmação continua aqui depois do desbloqueio.").assertDoesNotExist()
        regra.onNodeWithText(TextosBloqueio.TITULO).assertIsDisplayed()

        trancado = false
        regra.waitForIdle()
        regra.onNodeWithText("Apagar gasto de R$ 43,10?").assertIsDisplayed()
        regra.onNodeWithText("A confirmação continua aqui depois do desbloqueio.").assertIsDisplayed()
        assertEquals(antes, vm.estado.value.rascunho)
        regra.onNode(hasContentDescription("Valor em reais") and hasText("43,10")).assertIsDisplayed()
        regra.onNode(hasContentDescription("Descrição") and hasText("Almoço")).performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Salvar gasto").assertExists()
    }
}

@androidx.compose.runtime.Composable
private fun CampoInternoDoDialogo() {
    var texto by rememberSaveable { mutableStateOf("") }
    BasicTextField(
        value = texto,
        onValueChange = { texto = it },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Campo interno do diálogo" },
    )
}
