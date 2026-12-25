package br.com.softspend.app.scenes

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.FilaDeComprasAguardandoViagem
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.tema.SoftSpendTema
import br.com.softspend.app.viewmodels.InicioViewModel
import br.com.softspend.app.viewmodels.UsuarioMenu
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * §9.10–§9.12 de `docs/telas-android.md` para o Início: os textos do §7.1, a
 * fonte em 200% sem quebrar os alvos de toque e a semântica (cabeçalho, um nó
 * só na linha de gasto, rótulo do avatar).
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class InicioViewTest {
    @get:Rule val regra = createComposeRule()

    // `horaCurta` usa o fuso do aparelho; fixa o de Brasília para o teste não depender da máquina (o CI roda em UTC).
    private val fusoOriginal: TimeZone = TimeZone.getDefault()

    @Before fun fixarFuso() = TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))

    @After fun restaurarFuso() = TimeZone.setDefault(fusoOriginal)

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val usuario = UsuarioMenu("João Farhat", "joao@x.com")

    private fun relogio(dia: Int) = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-${"%02d".format(dia)}T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { fuso },
    )

    private fun vm(
        repo: Repositorio,
        dia: Int,
        fila: FilaDeComprasAguardandoViagem? = null,
        usuarioId: () -> String? = { null },
    ): InicioViewModel =
        InicioViewModel(repo, relogio(dia), fila = fila, usuarioId = usuarioId) {}

    /** Uma fila de verdade num arquivo temporário (a tela só lê/regrava). */
    private fun fila(): ComprasAguardandoViagem =
        ComprasAguardandoViagem(File(Files.createTempDirectory("fila-inicio").toFile(), "fila.json"))

    private fun compra(
        userId: String = "u1",
        estabelecimento: String = "Spoleto",
        recebidaEm: Instant = Instant.parse("2026-11-14T14:32:00Z"),
    ) = CompraAguardandoViagem(
        id = UUID.randomUUID(), userId = userId, valor = BigDecimal("43.10"),
        estabelecimento = estabelecimento, cartao = "Nubank",
        categoria = Categoria.ALIMENTACAO, recebidaEm = recebidaEm,
    )

    private class FilaRecusandoRemocao(comprasIniciais: List<CompraAguardandoViagem>) : FilaDeComprasAguardandoViagem {
        private val compras = comprasIniciais.toMutableList()
        private val trava = Any()

        override fun ler(userId: String): List<CompraAguardandoViagem> =
            synchronized(trava) { compras.filter { it.userId == userId } }

        override fun contem(id: UUID): Boolean = synchronized(trava) { compras.any { it.id == id } }

        override fun adicionar(compra: CompraAguardandoViagem) {
            synchronized(trava) { compras += compra }
        }

        override fun remover(id: UUID): Boolean = false
    }

    /** Fila em memória cuja leitura falha como um arquivo ilegível até o teste liberar. */
    private class FilaComLeituraQuebrada(comprasIniciais: List<CompraAguardandoViagem>) : FilaDeComprasAguardandoViagem {
        private val compras = comprasIniciais.toMutableList()
        private val trava = Any()

        @Volatile var erroAoLer: Exception? = IOException("falha de leitura")

        override fun ler(userId: String): List<CompraAguardandoViagem> {
            erroAoLer?.let { throw it }
            return synchronized(trava) { compras.filter { it.userId == userId } }
        }

        override fun contem(id: UUID): Boolean = synchronized(trava) { compras.any { it.id == id } }

        override fun adicionar(compra: CompraAguardandoViagem) {
            synchronized(trava) { compras += compra }
        }

        override fun remover(id: UUID): Boolean = synchronized(trava) { compras.removeAll { it.id == id } }
    }

    /** Emite a viagem uma vez e quebra como o SQLite; a releitura volta ao repositório bom. */
    private class RepositorioComInicioQuebrado(
        private val base: Repositorio,
        private val viagem: Viagem,
    ) : Repositorio by base {
        private var chamadas = 0

        override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> {
            chamadas++
            if (chamadas > 1) return base.observarViagemDoInicio(hoje)
            return flow {
                emit(viagem)
                throw SQLiteException("página corrompida")
            }
        }
    }

    private fun desenhar(vm: InicioViewModel, fontScale: Float = 1f, irPara: (String) -> Unit = {}) {
        regra.setContent {
            SoftSpendTema {
                if (fontScale == 1f) {
                    InicioView(vm = vm, usuario = usuario, sincronizando = false, irPara = irPara)
                } else {
                    CompositionLocalProvider(
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        InicioView(vm = vm, usuario = usuario, sincronizando = false, irPara = irPara)
                    }
                }
            }
        }
        regra.waitForIdle()
    }

    /** A fila "sem viagem" lê arquivo em segundo plano: espera o aviso aparecer. */
    private fun esperarTexto(texto: String) {
        regra.waitUntil(30_000) {
            regra.onAllNodesWithText(texto).fetchSemanticsNodes().isNotEmpty()
        }
    }

    // O puxar-para-atualizar mantém um indicador fora da tela mesmo parado; a rodinha proibida é a visível.
    private val indicadorDeProgresso = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    private fun afirmarSemRodinhaVisivel() {
        val visiveis = regra.onAllNodes(indicadorDeProgresso).fetchSemanticsNodes().filter {
            it.boundsInRoot.bottom >= 0f && it.boundsInRoot.right >= 0f
        }
        assertTrue("rodinha de carregamento visível: $visiveis", visiveis.isEmpty())
    }

    @Test fun semViagemMostraVazioENovaViagem() {
        val repo = FakeRepositorioViagens()
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Nenhuma viagem agora").assertIsDisplayed()
        regra.onNodeWithText("Nova viagem").assertIsDisplayed()
    }

    @Test fun falhaDeLeituraMostraTentarDeNovoSemRodinhaVazioOuDadosVelhos() {
        val base = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        base.viagens.value = listOf(viagem)
        desenhar(vm(RepositorioComInicioQuebrado(base, viagem), 5))

        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("Nenhuma viagem agora").assertDoesNotExist()
        regra.onNodeWithText("Para Cuiabá").assertDoesNotExist()
        afirmarSemRodinhaVisivel()

        regra.onNodeWithText("OK").performClick()
        regra.onNodeWithText("Tentar de novo").performClick()
        regra.waitForIdle()
        regra.onNodeWithText("Para Cuiabá").assertIsDisplayed()
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertDoesNotExist()
    }

    @Test fun duranteMostraPassagemDiaEHoje() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Para Cuiabá").assertIsDisplayed()
        regra.onNodeWithText("Ainda dá para gastar hoje").assertIsDisplayed()
        regra.onNodeWithText("Hoje").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Nenhum gasto hoje").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Fotografar comprovante").assertIsDisplayed()
        regra.onNode(lancarSemFoto).assertIsDisplayed()
    }

    @Test fun duranteMostraPrevisaoDoFim() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val primeiro = viagem.dias.first()
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == primeiro.id) {
                    it.copy(gastos = listOf(gastoDeTeste(valor = BigDecimal("100"), diaId = it.id)))
                } else {
                    it
                }
            }),
        )
        desenhar(vm(repo, 5))
        regra.onNodeWithText("No ritmo atual", substring = true).performScrollTo().assertIsDisplayed()
    }

    /** "Lançar sem foto": o "+" redondo (rótulo) lado a lado, ou a pílula com o texto em coluna. */
    private val lancarSemFoto =
        (hasText("Lançar sem foto") or hasContentDescription("Lançar sem foto")) and hasClickAction()

    /** Os dois botões do iOS (docs/comprovante-android.md §8.5): com foto abre a câmera, o "+" abre direto o confirmar. */
    @Test fun duranteOsDoisBotoesAbremOLancar() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        repo.viagens.value = listOf(viagem)
        val destinos = mutableListOf<String>()
        desenhar(vm(repo, 5)) { destinos += it }
        regra.onNodeWithText("Fotografar comprovante").performClick()
        regra.onNode(lancarSemFoto).performClick()
        assert(destinos == listOf("lancar/${viagem.id}?comFoto=true", "lancar/${viagem.id}")) { destinos.toString() }
    }

    /** Celular largo: o "+" redondo ao lado, só com o rótulo do TalkBack. */
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    @Test fun celularLargoPoeOMaisRedondoAoLado() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5))
        regra.onNode(hasContentDescription("Lançar sem foto") and hasClickAction()).assertIsDisplayed()
        assert(regra.onAllNodes(hasText("Lançar sem foto")).fetchSemanticsNodes().isEmpty())
    }

    /** Fonte grande: os dois botões em coluna, e o "+" vira a pílula com o texto. */
    @Test fun fonteGrandePoeOsBotoesEmColuna() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5), fontScale = 1.5f)
        regra.onNodeWithText("Fotografar comprovante").assertIsDisplayed()
        regra.onNodeWithText("Lançar sem foto").assertIsDisplayed()
    }

    @Test fun antesDaViagemMostraDicasEEditar() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 10), volta = LocalDate.of(2026, 7, 15)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Antes de viajar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Fotografe todo comprovante na hora, mesmo os pequenos.").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Editar viagem").assertIsDisplayed()
    }

    @Test fun encerradaMostraFecharViagem() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 3)))
        desenhar(vm(repo, 5))
        regra.onNodeWithText("Viagem encerrada").assertIsDisplayed()
        regra.onNodeWithText("Fechar viagem").assertIsDisplayed()
    }

    @Test fun todosOsGastosEAvatarTemPapelDeBotao() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5))

        val avatar = regra.onNode(hasContentDescription("Menu da conta") and hasClickAction())
            .assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.Button, avatar.config.getOrNull(SemanticsProperties.Role))

        val todosOsGastos = regra.onNode(hasText("Todos os gastos") and hasClickAction())
            .performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.Button, todosOsGastos.config.getOrNull(SemanticsProperties.Role))
    }

    @Test fun avatarAbreMenuDaConta() {
        val repo = FakeRepositorioViagens()
        var foiPerfil = false
        desenhar(vm(repo, 5)) { foiPerfil = it == "perfil" }
        regra.onNode(hasContentDescription("Menu da conta")).performClick()
        regra.onNodeWithText("Perfil e ajustes").assertIsDisplayed()
        regra.onNodeWithText("Sair").assertIsDisplayed()
        regra.onNodeWithText("Perfil e ajustes").performClick()
        assert(foiPerfil)
    }

    @Test fun gastoSemFotoMostraAlerta() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val hoje = viagem.dias.first { it.data == LocalDate.of(2026, 7, 5) }
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id, comComprovante = false))) else it
            }),
        )
        var destino: String? = null
        desenhar(vm(repo, 5)) { destino = it }
        regra.onNodeWithText("1 gasto sem foto").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Adicionar").performClick()
        assert(destino == "todos_gastos?filtro=sem_comprovante")
    }

    @Test fun fonte200PorCentoNaoQuebraNemEncolheToque() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        desenhar(vm(repo, 5), fontScale = 2f)
        regra.onNodeWithText("Fotografar comprovante").assertIsDisplayed()
        regra.onNodeWithText("Lançar sem foto").assertIsDisplayed()
        // A varredura compartilhada rola também as barras na horizontal e mede
        // o tamanho do alvo, não o recorte visível na janela.
        VarreduraDeAcessibilidade(regra).conferirClicaveis("InicioView @200%")
    }

    /** §12.7: o aviso da fila "sem viagem" com uma compra (estado sem viagem). */
    @Test fun avisoFilaComUmaCompra() {
        val repo = FakeRepositorioViagens()
        val fila = fila()
        fila.adicionar(compra())
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))
        esperarTexto("1 compra esperando uma viagem")
        regra.onNodeWithText("1 compra esperando uma viagem").assertIsDisplayed()
        regra.onNodeWithText("Ver").assertIsDisplayed()
    }

    /** Arquivo ilegível: a falha com "Tentar de novo" ocupa o lugar do aviso até a leitura voltar. */
    @Test fun filaIlegivelMostraTentarDeNovoNoLugarDoAviso() {
        val repo = FakeRepositorioViagens()
        val fila = FilaComLeituraQuebrada(listOf(compra()))
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))

        esperarTexto("Tentar de novo")
        regra.onNodeWithText("Não foi possível ler suas viagens agora.").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertIsDisplayed()
        regra.onNodeWithText("1 compra esperando uma viagem").assertDoesNotExist()

        fila.erroAoLer = null
        regra.onNodeWithText("Tentar de novo").performClick()

        esperarTexto("1 compra esperando uma viagem")
        regra.onNodeWithText("1 compra esperando uma viagem").assertIsDisplayed()
        regra.onNodeWithText("Tentar de novo").assertDoesNotExist()
    }

    /** §12.7: o aviso da fila "sem viagem" com N compras, numa viagem em andamento. */
    @Test fun avisoFilaComNCompras() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10)))
        val fila = fila()
        repeat(3) { fila.adicionar(compra()) }
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))
        esperarTexto("3 compras esperando uma viagem")
        // O aviso fica abaixo do CartaoPassagem; rola até ele na tela pequena do teste.
        regra.onNodeWithText("3 compras esperando uma viagem").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Ver").assertIsDisplayed()
    }

    /** Sem usuário logado, o aviso não aparece (as compras são de outra conta). */
    @Test fun avisoFilaSemUsuarioNaoAparece() {
        val repo = FakeRepositorioViagens()
        val fila = fila()
        fila.adicionar(compra(userId = "u1"))
        desenhar(vm(repo, 5, fila = fila, usuarioId = { null }))
        regra.onNodeWithText("1 compra esperando uma viagem").assertDoesNotExist()
    }

    /** "Ver" abre a folha "Compras sem viagem" com o cartão da compra. */
    @Test fun verAbreAFolhaDeCompras() {
        val repo = FakeRepositorioViagens()
        val fila = fila()
        fila.adicionar(compra())
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))

        esperarTexto("1 compra esperando uma viagem")
        regra.onNodeWithText("Ver").performClick()
        regra.waitForIdle()

        regra.onNodeWithText("Compras sem viagem").assertIsDisplayed()
        regra.onNodeWithText("Spoleto").assertIsDisplayed()
        // Sem viagem naquela data (a repo falso não tem viagem em 14/11).
        regra.onNodeWithText("Crie a viagem desta data para lançar").performScrollTo().assertIsDisplayed()
        regra.onNodeWithText("Descartar").assertIsDisplayed()
    }

    @Test fun lancarSemConseguirTirarDaFilaMostraErroSemGasto() {
        val repo = FakeRepositorioViagens()
        repo.viagens.value = listOf(
            viagemDeTeste(ida = LocalDate.of(2026, 11, 13), volta = LocalDate.of(2026, 11, 15)),
        )
        val fila = FilaRecusandoRemocao(listOf(compra()))
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))

        esperarTexto("1 compra esperando uma viagem")
        regra.onNodeWithText("Ver").performClick()
        esperarTexto("Lançar em Cuiabá, MT · 14/11")
        regra.onNodeWithText("Lançar em Cuiabá, MT · 14/11").performScrollTo().performClick()

        esperarTexto("Não foi possível lançar esta compra agora. Tente de novo.")
        regra.onNodeWithText("Não foi possível lançar esta compra agora. Tente de novo.").assertIsDisplayed()
        regra.onNodeWithText("Compras sem viagem").assertIsDisplayed()
        assertTrue(repo.gastosGravados.isEmpty())
    }

    @Test fun descartarSemConseguirRemoverMostraErroComAFolhaAberta() {
        val repo = FakeRepositorioViagens()
        val fila = FilaRecusandoRemocao(listOf(compra()))
        desenhar(vm(repo, 5, fila = fila, usuarioId = { "u1" }))

        esperarTexto("1 compra esperando uma viagem")
        regra.onNodeWithText("Ver").performClick()
        esperarTexto("Compras sem viagem")

        regra.onNodeWithText("Descartar").performClick()
        regra.onNodeWithText("Descartar esta compra?").assertIsDisplayed()
        regra.onAllNodesWithText("Descartar")[1].performClick()

        esperarTexto("Não foi possível descartar esta compra. Tente de novo.")
        regra.onNodeWithText("Não foi possível descartar esta compra. Tente de novo.").assertIsDisplayed()
        regra.onNodeWithText("Não deu certo").assertIsDisplayed()
        regra.onNodeWithText("Compras sem viagem").assertIsDisplayed()
    }

    @Test fun linhaDeGastoEUmNoSo() {
        val repo = FakeRepositorioViagens()
        val viagem = viagemDeTeste(ida = LocalDate.of(2026, 7, 1), volta = LocalDate.of(2026, 7, 10))
        val hoje = viagem.dias.first { it.data == LocalDate.of(2026, 7, 5) }
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id))) else it
            }),
        )
        desenhar(vm(repo, 5))
        // A linha inteira é um nó só com a frase completa.
        regra.onNode(hasContentDescription("Padaria, Alimentação, 13:42, R$ 30,00"))
            .performScrollTo().assertIsDisplayed()
    }
}
