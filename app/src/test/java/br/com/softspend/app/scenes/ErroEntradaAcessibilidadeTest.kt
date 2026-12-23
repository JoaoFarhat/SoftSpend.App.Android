package br.com.softspend.app.scenes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ExclusoesPendentesEmMemoria
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.RedefinirSenhaViewModel
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Um erro novo fala mesmo com a mesma frase; recomposição não repete a fala. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ErroEntradaAcessibilidadeTest {
    @get:Rule val regra = createComposeRule()

    private val regiaoEducada = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private val erroLogin = "E-mail ou senha incorretos."
    private val erroCadastro = "Não foi possível criar a conta agora."

    private fun authRecusandoEntrada() = AuthService(
        usuario = GuardaUsuarioEmMemoria(),
        tokens = CofreDeTokensFalso(access = null, refresh = null),
        apiDeSessao = FakeRedefinicaoSenhaAPI(),
        entrarNoServidor = { throw APIError.ServerError(erroLogin, "r", 401) },
        registrarNoServidor = { throw APIError.ServerError(erroCadastro, "r", 500) },
        deletarContaNoServidor = {},
        apagarDadosLocais = {},
        lerRefreshTokenParaRevogar = { null },
        descartarTokensEmMemoria = {},
        revogarSessaoNoServidor = {},
        exclusoes = ExclusoesPendentesEmMemoria(),
        registrar = {},
    )

    private fun desenhar(conteudo: @Composable () -> Unit) {
        regra.setContent { SoftSpendTema { conteudo() } }
        regra.waitForIdle()
    }

    /** O texto continua na tela, mas sem região ao vivo: quem fala é o
     *  anúncio por tentativa, uma vez só. */
    private fun conferirErroVisivelSemRegiaoAoVivo(texto: String) {
        regra.waitUntil(5_000) {
            regra.onAllNodes(hasText(texto)).fetchSemanticsNodes().isNotEmpty()
        }
        regra.onNode(hasText(texto)).assertExists()
        regra.onNode(hasText(texto) and regiaoEducada).assertDoesNotExist()
    }

    @Test fun mesmoTextoComTentativaNovaAnuncia() {
        assertTrue(deveAnunciar("E-mail ou senha incorretos." to 1, "E-mail ou senha incorretos." to 2))
    }

    @Test fun mesmoTextoEMesmaTentativaNaoAnunciaDeNovo() {
        assertFalse(deveAnunciar("E-mail ou senha incorretos." to 2, "E-mail ou senha incorretos." to 2))
    }

    @Test fun textoNuloOuVazioNaoAnuncia() {
        assertFalse(deveAnunciar(null to 0, null to 1))
        assertFalse(deveAnunciar(null to 0, "" to 1))
    }

    @Test fun textoNovoSemTentativaNovaNaoAnuncia() {
        assertFalse(deveAnunciar("Erro antigo." to 2, "Erro novo." to 2))
    }

    @Test fun efeitoAnunciaUmaVezPorTentativaMesmoRecompondo() {
        val erro = "E-mail ou senha incorretos."
        val anuncios = mutableListOf<String>()
        val texto = mutableStateOf<String?>(null)
        val tentativa = mutableIntStateOf(0)
        val recomposicoes = mutableIntStateOf(0)

        regra.setContent {
            recomposicoes.intValue
            AnunciarErroDeEntrada(
                texto = texto.value,
                tentativa = tentativa.intValue,
                anunciar = anuncios::add,
            )
        }
        regra.waitForIdle()
        assertTrue(anuncios.isEmpty())

        regra.runOnIdle {
            texto.value = erro
            tentativa.intValue = 1
        }
        regra.waitForIdle()
        assertEquals(listOf(erro), anuncios)

        regra.runOnIdle { recomposicoes.intValue += 1 }
        regra.waitForIdle()
        assertEquals(listOf(erro), anuncios)

        regra.runOnIdle { tentativa.intValue = 2 }
        regra.waitForIdle()
        assertEquals(listOf(erro, erro), anuncios)
    }

    @Test fun erroJaPresenteAoAbrirNaoAnunciaMasTentativaNovaSim() {
        val erro = "Senha incorreta."
        val anuncios = mutableListOf<String>()
        val tentativa = mutableIntStateOf(1)

        regra.setContent {
            AnunciarErroDeEntrada(
                texto = erro,
                tentativa = tentativa.intValue,
                anunciar = anuncios::add,
            )
        }
        regra.waitForIdle()
        assertTrue(anuncios.isEmpty())

        regra.runOnIdle { tentativa.intValue = 2 }
        regra.waitForIdle()
        assertEquals(listOf(erro), anuncios)
    }

    @Test fun primeiroErroDepoisDeAbrirAnuncia() {
        val erro = "Senha incorreta."
        val anuncios = mutableListOf<String>()
        val texto = mutableStateOf<String?>(null)
        val tentativa = mutableIntStateOf(0)

        regra.setContent {
            AnunciarErroDeEntrada(
                texto = texto.value,
                tentativa = tentativa.intValue,
                anunciar = anuncios::add,
            )
        }
        regra.waitForIdle()
        assertTrue(anuncios.isEmpty())

        regra.runOnIdle {
            texto.value = erro
            tentativa.intValue = 1
        }
        regra.waitForIdle()
        assertEquals(listOf(erro), anuncios)
    }

    @Test fun erroDoCadastroSomeAoSairDaTela() {
        val auth = authRecusandoEntrada()
        val mostrarCadastro = mutableStateOf(true)
        desenhar {
            if (mostrarCadastro.value) {
                RegisterView(authService = auth, aoVoltar = {})
            }
        }

        runBlocking { auth.register("Teste", "teste", "u1@x.com", "Senha#2026") }
        conferirErroVisivelSemRegiaoAoVivo(erroCadastro)

        regra.runOnIdle { mostrarCadastro.value = false }
        regra.waitForIdle()
        assertNull(auth.mensagemDeErro)
    }

    @Test fun erroDoLoginApareceSemRegiaoAoVivo() {
        val auth = authRecusandoEntrada()
        desenhar { LoginView(authService = auth, aoCriarConta = {}, aoEsqueciSenha = {}) }

        regra.onNode(hasText(erroLogin)).assertDoesNotExist()
        runBlocking { auth.login("u1@x.com", "senha-errada") }

        conferirErroVisivelSemRegiaoAoVivo(erroLogin)
    }

    @Test fun erroDoCadastroApareceSemRegiaoAoVivo() {
        val auth = authRecusandoEntrada()
        desenhar { RegisterView(authService = auth, aoVoltar = {}) }

        regra.onNode(hasText(erroCadastro)).assertDoesNotExist()
        runBlocking { auth.register("Teste", "teste", "u1@x.com", "Senha#2026") }

        conferirErroVisivelSemRegiaoAoVivo(erroCadastro)
    }

    @Test fun erroDaRedefinicaoApareceSemRegiaoAoVivo() {
        val api = FakeRedefinicaoSenhaAPI().apply { erroAoPedir = IOException("sem rede") }
        val vm = RedefinirSenhaViewModel(
            email = "joao@empresa.com",
            api = api,
            entrar = { _, _ -> true },
        )
        val erro = RedefinirSenhaViewModel.Texto.semConexao
        desenhar { RedefinirSenhaView(vm = vm, aoVoltar = {}) }

        regra.onNode(hasText(erro)).assertDoesNotExist()
        runBlocking { vm.enviarCodigo() }

        conferirErroVisivelSemRegiaoAoVivo(erro)
    }
}
