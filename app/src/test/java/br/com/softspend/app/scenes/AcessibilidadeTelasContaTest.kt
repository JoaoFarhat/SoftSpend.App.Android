package br.com.softspend.app.scenes

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.models.MatchPreviaFatura
import br.com.softspend.app.models.TipoCompraFatura
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeFaturaApi
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.BloqueioEmMemoria
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.GuardaUsuarioEmMemoria
import br.com.softspend.app.services.ResultadoRegistro
import br.com.softspend.app.services.TemaEmMemoria
import br.com.softspend.app.services.ViagemDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import br.com.softspend.app.viewmodels.ImportarFaturaViewModel
import br.com.softspend.app.viewmodels.PerfilViewModel
import br.com.softspend.app.viewmodels.RegistrarGastoViewModel
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A mesma varredura do [AcessibilidadeTelasTest], agora nas telas da conta e
 * nas entradas abertas com pressa: Perfil (com "Bloquear o app"), Importar
 * fatura (escolha e conferência), Compras sem viagem, o formulário do atalho
 * "Registrar gasto" e a cortina do bloqueio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcessibilidadeTelasContaTest {
    @get:Rule val regra = createComposeRule()

    private val varredura = VarreduraDeAcessibilidade(regra)
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")

    private fun d(n: Int, mes: Int = 7) = LocalDate.of(2026, mes, n)

    // region Perfil

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authLogado(): AuthService {
        val auth = AuthService(
            usuario = GuardaUsuarioEmMemoria(),
            tokens = CofreDeTokensFalso(access = null, refresh = null),
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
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
        runBlocking { auth.login("u1@x.com", "senha") }
        return auth
    }

    /** Perfil completo, com a linha "Bloquear o app" (o celular tem trava). */
    private fun desenharPerfil(fontScale: Float = 1f) {
        val bloqueio = BloqueioDoApp(BloqueioEmMemoria(), agora = { 0L }, temSessao = { true })
        val vm = PerfilViewModel(
            authLogado(),
            TemaEmMemoria(),
            ConsentimentoEmMemoria(),
            bloqueio = bloqueio,
            celularTemTrava = { true },
        )
        varredura.desenhar(fontScale) { PerfilView(vm = vm, aoVoltar = {}) }
    }

    // endregion

    // region Importar fatura

    private fun faturaPadrao() = FaturaLida(
        emissor = "Banco Teste", finalCartao = "4321", vencimento = d(5, 8), totalFatura = BigDecimal("730"),
        compras = listOf(
            CompraLida(0, d(21), "PADARIA SAO JOAO", BigDecimal("150"), dentroDaViagem = true, match = MatchPreviaFatura(7, 90, "AUTO_MATCHED")),
            CompraLida(1, d(22), "UBER BRASIL", BigDecimal("50"), dentroDaViagem = true),
            CompraLida(2, d(23), "CAFE CENTRAL", BigDecimal("30"), dentroDaViagem = true, parcelaAtual = 2, parcelaTotal = 3),
            CompraLida(3, d(23), "ESTORNO LOJA", BigDecimal("20"), tipo = TipoCompraFatura.ESTORNO, dentroDaViagem = true),
            CompraLida(4, d(1, 8), "ELETRO STORE", BigDecimal("500")),
        ),
    )

    private fun vmFatura(api: FakeFaturaApi): ImportarFaturaViewModel {
        val base = viagemDeTeste(ida = d(20), volta = d(25)).copy(backendId = 100)
        val viagem = base.copy(
            dias = base.dias.map { dia ->
                if (dia.data == d(21)) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id).copy(backendId = 7))) else dia
            },
        )
        val repo = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        return ImportarFaturaViewModel(
            repositorio = repo,
            api = api,
            sincronizar = { Job().apply { complete() } },
            consentimento = ConsentimentoEmMemoria(leituraAutomatica = true, avisoFatura = true),
            escopoDoApp = CoroutineScope(Dispatchers.Unconfined),
            salvo = SavedStateHandle(mapOf(ImportarFaturaViewModel.ARG_CICLO_ID to viagem.id.toString())),
            hoje = { d(30) },
        )
    }

    private fun desenharEscolhaFatura(fontScale: Float = 1f) {
        varredura.desenhar(fontScale) { ImportarFaturaView(vm = vmFatura(FakeFaturaApi()), aoFechar = {}) }
    }

    /** A conferência com uma compra já lançada, duas faltando, um estorno e uma fora da viagem. */
    private fun desenharConferenciaFatura(fontScale: Float = 1f) {
        val api = FakeFaturaApi().apply { lida = faturaPadrao() }
        val vm = vmFatura(api)
        runBlocking {
            vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx")
            vm.ler()
        }
        varredura.desenhar(fontScale) { ImportarFaturaView(vm = vm, aoFechar = {}) }
    }

    // endregion

    // region Compras sem viagem

    private fun compra(
        estabelecimento: String,
        valor: BigDecimal,
    ) = CompraAguardandoViagem(
        id = UUID.randomUUID(),
        userId = "u1",
        valor = valor,
        estabelecimento = estabelecimento,
        cartao = "Nubank",
        categoria = Categoria.ALIMENTACAO,
        recebidaEm = Instant.parse("2026-11-14T14:32:00Z"),
    )

    /** Destino na viagem 13–15/11, como o Início resolve antes de abrir a folha. */
    private fun destino(): ViagemDoDia.Destino {
        val viagem = viagemDeTeste(
            titulo = "Cuiabá, MT",
            ida = LocalDate.of(2026, 11, 13),
            volta = LocalDate.of(2026, 11, 15),
        )
        return ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), listOf(viagem), fuso)!!
    }

    /** Duas compras: uma com viagem para lançar e uma sem destino, só com "Descartar". */
    private fun desenharComprasSemViagem(fontScale: Float = 1f) {
        val comDestino = compra("Spoleto", BigDecimal("43.10"))
        val semDestino = compra("Cafe Central", BigDecimal("18.50"))
        varredura.desenhar(fontScale) {
            ComprasSemViagemView(
                compras = listOf(comDestino, semDestino),
                destinos = mapOf(comDestino.id to destino()),
                aoFechar = {},
                aoLancar = {},
                aoDescartar = {},
                fuso = fuso,
            )
        }
    }

    // endregion

    // region Registrar gasto e bloqueio

    /** O formulário inicial do atalho (com usuário na conta), sem passar pelo `Intent`. */
    private fun desenharRegistrarGasto(fontScale: Float = 1f) {
        val vm = RegistrarGastoViewModel(
            temUsuario = { true },
            registrar = { _, _ -> ResultadoRegistro.Duplicado },
            salvo = SavedStateHandle(),
        )
        varredura.desenhar(fontScale) { RegistrarGastoView(vm = vm, aoFechar = {}, aoAbrirApp = {}) }
    }

    private fun desenharBloqueio(fontScale: Float = 1f) {
        varredura.desenhar(fontScale) {
            BloqueioView(
                trancado = true,
                aoDesbloquear = {},
                aoVoltar = {},
                aoSair = {},
                conteudo = { Text("Almoço no aeroporto") },
            )
        }
    }

    // endregion

    // region Telas (um setContent por teste)

    @Test fun perfilViewRotulosEToque() {
        desenharPerfil()
        varredura.conferirClicaveis("PerfilView")
    }

    @Test fun perfilViewFonte200() {
        desenharPerfil(fontScale = 2f)
        varredura.conferirClicaveis("PerfilView @200%")
        varredura.conferirFonteGrande("PerfilView")
        regra.onNode(hasText(TextosPerfil.BLOQUEAR_APP) and isToggleable()).performScrollTo().assertIsDisplayed()
    }

    @Test fun importarFaturaEscolhaRotulosEToque() {
        desenharEscolhaFatura()
        varredura.conferirClicaveis("ImportarFaturaView escolha")
    }

    @Test fun importarFaturaEscolhaFonte200() {
        desenharEscolhaFatura(fontScale = 2f)
        varredura.conferirClicaveis("ImportarFaturaView escolha @200%")
        varredura.conferirFonteGrande("ImportarFaturaView escolha")
        regra.onNode(hasText("Escolher arquivo") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun importarFaturaConferenciaRotulosEToque() {
        desenharConferenciaFatura()
        varredura.conferirClicaveis("ImportarFaturaView conferência")
    }

    @Test fun importarFaturaConferenciaFonte200() {
        desenharConferenciaFatura(fontScale = 2f)
        varredura.conferirClicaveis("ImportarFaturaView conferência @200%")
        varredura.conferirFonteGrande("ImportarFaturaView conferência")
        regra.onNode(hasText("Importar") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun comprasSemViagemRotulosEToque() {
        desenharComprasSemViagem()
        varredura.conferirClicaveis("ComprasSemViagemView")
    }

    @Test fun comprasSemViagemFonte200() {
        desenharComprasSemViagem(fontScale = 2f)
        varredura.conferirClicaveis("ComprasSemViagemView @200%")
        varredura.conferirFonteGrande("ComprasSemViagemView")
        regra.onNode(hasText("Lançar em Cuiabá, MT · 14/11") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun registrarGastoRotulosEToque() {
        desenharRegistrarGasto()
        varredura.conferirClicaveis("RegistrarGastoView")
    }

    @Test fun registrarGastoFonte200() {
        desenharRegistrarGasto(fontScale = 2f)
        varredura.conferirClicaveis("RegistrarGastoView @200%")
        varredura.conferirFonteGrande("RegistrarGastoView")
        regra.onNode(hasText("Registrar") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun bloqueioViewRotulosEToque() {
        desenharBloqueio()
        varredura.conferirClicaveis("BloqueioView")
    }

    @Test fun bloqueioViewFonte200() {
        desenharBloqueio(fontScale = 2f)
        varredura.conferirClicaveis("BloqueioView @200%")
        varredura.conferirFonteGrande("BloqueioView")
        regra.onNode(hasText(TextosBloqueio.BOTAO) and hasClickAction()).assertIsDisplayed()
        regra.onNode(hasText(TextosBloqueio.SAIR) and hasClickAction()).assertIsDisplayed()
    }

    // endregion
}
