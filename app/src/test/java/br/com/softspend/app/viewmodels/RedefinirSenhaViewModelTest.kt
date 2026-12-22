package br.com.softspend.app.viewmodels

import br.com.softspend.app.models.EsqueciSenhaResponse
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** "Esqueci minha senha" — porte de `RedefinirSenhaTests.swift` do iOS. */
class RedefinirSenhaViewModelTest {

    private val api = FakeRedefinicaoSenhaAPI()
    private val senhaBoa = "Nova#Senha9"

    private class Entradas {
        val feitas = mutableListOf<Pair<String, String>>()
    }

    private fun viewModel(
        email: String = " joao@empresa.com ",
        entrou: Boolean = true,
        entradas: Entradas = Entradas(),
    ) = RedefinirSenhaViewModel(
        email = email,
        api = api,
        entrar = { e, s ->
            entradas.feitas.add(e to s)
            entrou
        },
    )

    private fun falhaServidor(codigo: String, status: Int) =
        APIError.ServerError(mensagem = codigo, requestId = "r", statusCode = status)

    // MARK: Etapa do e-mail

    @Test fun enviarCodigoVaiParaAEtapaDoCodigo() = runBlocking {
        val vm = viewModel()
        vm.enviarCodigo()

        assertEquals(listOf(FakeRedefinicaoSenhaAPI.Chamada.Pedir("joao@empresa.com")), api.chamadas)
        assertEquals(RedefinirSenhaViewModel.Etapa.CODIGO, vm.etapa)
        assertEquals(15, vm.minutosValidade)
        assertEquals(60, vm.segundosParaReenviar)
        assertFalse(vm.podeReenviar)
        assertNull(vm.erro)
    }

    @Test fun emailMalFormadoNaoChamaOServidor() = runBlocking {
        val vm = viewModel(email = "joao@empresa")
        assertFalse(vm.podeEnviarCodigo)
        vm.enviarCodigo()

        assertTrue(api.chamadas.isEmpty())
        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
        assertEquals(RedefinirSenhaViewModel.Texto.emailInvalido, vm.erro)
    }

    @Test fun servidorSemEmailMostraIndisponivel() = runBlocking {
        api.erroAoPedir = falhaServidor("email_unavailable", 503)
        val vm = viewModel()
        vm.enviarCodigo()

        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
        assertEquals(RedefinirSenhaViewModel.Texto.indisponivel, vm.erro)
    }

    @Test fun semConexaoMantemOEmail() = runBlocking {
        api.erroAoPedir = IOException("sem rede")
        val vm = viewModel()
        vm.enviarCodigo()

        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
        assertEquals("joao@empresa.com", vm.email)
        assertEquals(RedefinirSenhaViewModel.Texto.semConexao, vm.erro)
    }

    @Test fun limiteDeTentativasMostraAviso() = runBlocking {
        api.erroAoPedir = falhaServidor("Rate limit exceeded", 429)
        val vm = viewModel()
        vm.enviarCodigo()

        assertEquals(RedefinirSenhaViewModel.Texto.muitasTentativas, vm.erro)
    }

    /** Sair da tela no meio do pedido cancela a corrotina: não é erro, e o
     *  cancelamento sobe para a corrotina morrer direito. */
    @Test fun cancelarOPedidoNaoMostraErroFalso() = runBlocking {
        api.erroAoPedir = CancellationException("saiu da tela")
        val vm = viewModel()

        try {
            vm.enviarCodigo()
            fail("devia repassar o cancelamento")
        } catch (e: CancellationException) {
        }

        assertNull(vm.erro)
        assertFalse(vm.carregando)
        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
    }

    // MARK: Etapa do código

    @Test fun codigoAceitaSoSeisDigitos() {
        val vm = viewModel()
        vm.codigo = "12 34a5678"
        assertEquals("123456", vm.codigo)
    }

    @Test fun redefinirDuasVezesComCodigoDeCincoDigitosSobeContadorDuasVezes() = runBlocking {
        val vm = viewModel()
        vm.codigo = "12345"

        assertEquals(0, vm.tentativasComErro)
        vm.redefinir()
        assertEquals(1, vm.tentativasComErro)
        assertEquals(RedefinirSenhaViewModel.Texto.codigoFormato, vm.erro)

        vm.redefinir()

        assertEquals(2, vm.tentativasComErro)
        assertEquals(RedefinirSenhaViewModel.Texto.codigoFormato, vm.erro)
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun redefinirTrocaASenhaEEntraComAsenhaNova() = runBlocking {
        val entradas = Entradas()
        val vm = viewModel(entradas = entradas)
        vm.enviarCodigo()
        vm.codigo = "042917"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa
        assertTrue(vm.podeRedefinir)

        vm.redefinir()

        assertEquals(
            FakeRedefinicaoSenhaAPI.Chamada.Redefinir("joao@empresa.com", "042917", senhaBoa),
            api.chamadas.last(),
        )
        assertEquals(1, entradas.feitas.size)
        assertEquals("joao@empresa.com", entradas.feitas.first().first)
        assertEquals(senhaBoa, entradas.feitas.first().second)
        // Código e senhas saem da memória depois da troca.
        assertTrue(vm.codigo.isEmpty() && vm.novaSenha.isEmpty() && vm.confirmarSenha.isEmpty())
        assertEquals(RedefinirSenhaViewModel.Etapa.CODIGO, vm.etapa)
    }

    @Test fun senhaTrocadaMasLoginFalhouMostraSenhaAlterada() = runBlocking {
        val vm = viewModel(entrou = false)
        vm.enviarCodigo()
        vm.codigo = "042917"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        vm.redefinir()

        assertEquals(RedefinirSenhaViewModel.Etapa.SENHA_ALTERADA, vm.etapa)
    }

    @Test fun codigoRecusadoOferecePedirOutro() = runBlocking {
        api.erroAoRedefinir = falhaServidor("invalid_reset_code", 400)
        val entradas = Entradas()
        val vm = viewModel(entradas = entradas)
        vm.enviarCodigo()
        vm.codigo = "000000"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        vm.redefinir()

        assertEquals(RedefinirSenhaViewModel.Texto.codigoInvalido, vm.erro)
        assertTrue(vm.codigoRecusado)
        assertEquals(RedefinirSenhaViewModel.Etapa.CODIGO, vm.etapa)
        assertTrue(entradas.feitas.isEmpty())
        // A senha digitada fica para tentar de novo com outro código.
        assertEquals(senhaBoa, vm.novaSenha)
    }

    /** Idem ao pedido: cancelar a troca de senha não é erro nem recusa de código. */
    @Test fun cancelarORedefinirNaoMostraErroFalso() = runBlocking {
        api.erroAoRedefinir = CancellationException("saiu da tela")
        val vm = viewModel()
        vm.enviarCodigo()
        vm.codigo = "042917"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        try {
            vm.redefinir()
            fail("devia repassar o cancelamento")
        } catch (e: CancellationException) {
        }

        assertNull(vm.erro)
        assertFalse(vm.carregando)
        assertFalse(vm.bloqueado)
        assertFalse(vm.codigoRecusado)
    }

    @Test fun senhasDiferentesOuFracasNaoChamamOServidor() = runBlocking {
        val vm = viewModel()
        vm.enviarCodigo()
        vm.codigo = "042917"

        vm.novaSenha = senhaBoa
        vm.confirmarSenha = "Outra#Senha9"
        assertFalse(vm.podeRedefinir)
        vm.redefinir()
        assertEquals(RedefinirSenhaViewModel.Texto.senhasDiferentes, vm.erro)

        vm.novaSenha = "fraca"
        vm.confirmarSenha = "fraca"
        vm.redefinir()
        assertEquals(RedefinirSenhaViewModel.Texto.senhaFraca, vm.erro)

        assertEquals(listOf(FakeRedefinicaoSenhaAPI.Chamada.Pedir("joao@empresa.com")), api.chamadas)
    }

    @Test fun usarOutroEmailVoltaAoComecoELimpaOCodigo() = runBlocking {
        val vm = viewModel()
        vm.enviarCodigo()
        vm.codigo = "042917"
        vm.novaSenha = senhaBoa

        vm.usarOutroEmail()

        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
        assertTrue(vm.codigo.isEmpty() && vm.novaSenha.isEmpty())
        assertTrue(vm.podeReenviar)
    }

    @Test fun reenviarSoDepoisDaEspera() = runBlocking {
        api.resposta = EsqueciSenhaResponse(expiresInSeconds = 600, resendAfterSeconds = 0)
        val vm = viewModel()
        vm.enviarCodigo()
        assertEquals(10, vm.minutosValidade)
        assertTrue(vm.podeReenviar)

        vm.codigo = "111111"
        vm.reenviarCodigo()

        assertEquals(2, api.chamadas.size)
        assertTrue(vm.codigo.isEmpty())
    }

    // MARK: Bloqueio depois de 5 códigos errados

    /** Deixa a tela na etapa do código com senha válida e o servidor
     *  respondendo `invalid_reset_code`; sem espera para reenviar. */
    private suspend fun telaDeCodigoRecusado(): RedefinirSenhaViewModel {
        api.resposta = EsqueciSenhaResponse(expiresInSeconds = 900, resendAfterSeconds = 0)
        api.erroAoRedefinir = falhaServidor("invalid_reset_code", 400)
        val vm = viewModel()
        vm.enviarCodigo()
        vm.codigo = "000000"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa
        return vm
    }

    @Test fun quatroRecusasSeguemOferecendoPedirOutro() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(4) { vm.redefinir() }

        assertFalse(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.codigoInvalido, vm.erro)
        assertTrue(vm.codigoRecusado)
        assertTrue(vm.podeReenviar)
        assertTrue(vm.podeRedefinir)
    }

    @Test fun quintaRecusaBloqueia() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(5) { vm.redefinir() }

        assertTrue(vm.bloqueado)
        assertEquals(
            "Muitas tentativas erradas. Por segurança, peça um novo código daqui a 1 hora.",
            vm.erro,
        )
        assertEquals(RedefinirSenhaViewModel.Texto.bloqueado, vm.erro)
        assertFalse(vm.codigoRecusado)
        assertFalse(vm.podeReenviar)
        assertFalse(vm.podeRedefinir)
    }

    @Test fun textoBloqueadoUsaSingularEPlural() {
        assertEquals(
            "Muitas tentativas erradas. Por segurança, peça um novo código daqui a 1 hora.",
            RedefinirSenhaViewModel.Texto.textoBloqueado(1),
        )
        assertEquals(
            "Muitas tentativas erradas. Por segurança, peça um novo código daqui a 2 horas.",
            RedefinirSenhaViewModel.Texto.textoBloqueado(2),
        )
    }

    @Test fun reenviarCodigoNaoZeraAsRecusas() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(4) { vm.redefinir() }
        assertFalse(vm.bloqueado)

        vm.reenviarCodigo()   // o servidor herda as erradas no código novo
        assertTrue(vm.codigo.isEmpty())
        assertFalse(vm.bloqueado)

        vm.codigo = "111111"
        vm.redefinir()        // 5ª recusa do mesmo e-mail

        assertTrue(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.bloqueado, vm.erro)
    }

    @Test fun trocarOEmailZeraAsRecusas() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(5) { vm.redefinir() }
        assertTrue(vm.bloqueado)

        vm.usarOutroEmail()
        assertFalse(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)

        vm.email = "maria@empresa.com"
        vm.enviarCodigo()
        vm.codigo = "000000"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        repeat(4) { vm.redefinir() }

        assertFalse(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.codigoInvalido, vm.erro)
        assertTrue(vm.codigoRecusado)
    }

    @Test fun mesmoEmailMantemAsRecusasDepoisDeUsarOutroEmail() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(4) { vm.redefinir() }

        vm.usarOutroEmail()         // volta à etapa do e-mail sem trocá-lo
        vm.enviarCodigo()
        vm.codigo = "000000"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        vm.redefinir()              // 5ª recusa do mesmo e-mail

        assertTrue(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.bloqueado, vm.erro)
    }

    @Test fun usarOutroEmailComOMesmoEmailMantemOBloqueio() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(5) { vm.redefinir() }
        assertTrue(vm.bloqueado)
        val chamadasAteAqui = api.chamadas.size

        vm.usarOutroEmail()         // volta à etapa do e-mail sem trocá-lo
        vm.enviarCodigo()           // o servidor responderia 202 sem mandar e-mail

        assertEquals(chamadasAteAqui, api.chamadas.size)
        assertTrue(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.bloqueado, vm.erro)
        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)
    }

    @Test fun trocarOEmailDepoisDoBloqueioNaEtapaDoEmailDesbloqueia() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(5) { vm.redefinir() }
        assertTrue(vm.bloqueado)

        vm.usarOutroEmail()
        vm.enviarCodigo()           // mesmo e-mail: bloqueia na etapa do e-mail
        assertTrue(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Etapa.EMAIL, vm.etapa)

        vm.email = "maria@empresa.com"
        vm.enviarCodigo()

        assertFalse(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Etapa.CODIGO, vm.etapa)
        vm.codigo = "123456"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa
        assertTrue(vm.podeRedefinir)
    }

    @Test fun recusasSeguemOEmailSemCaixa() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(4) { vm.redefinir() }

        vm.usarOutroEmail()
        vm.email = "JOAO@empresa.com"   // o MySQL casa o e-mail sem caixa
        vm.enviarCodigo()
        vm.codigo = "000000"
        vm.novaSenha = senhaBoa
        vm.confirmarSenha = senhaBoa

        vm.redefinir()              // 5ª recusa da conta, não 1ª da caixa nova

        assertTrue(vm.bloqueado)
        assertEquals(RedefinirSenhaViewModel.Texto.bloqueado, vm.erro)
    }

    @Test fun bloqueadoNaoSaiChamadaNovaParaAAPI() = runBlocking {
        val vm = telaDeCodigoRecusado()

        repeat(5) { vm.redefinir() }
        assertTrue(vm.bloqueado)
        val chamadasAteAqui = api.chamadas.size

        vm.redefinir()
        vm.reenviarCodigo()
        vm.enviarCodigo()

        assertEquals(chamadasAteAqui, api.chamadas.size)
    }

    // MARK: Cadastro com e-mail já usado

    @Test fun emailJaCadastradoSoNo409ComOCodigo() {
        assertTrue(falhaServidor("email_in_use", 409).emailJaCadastrado)
        assertFalse(falhaServidor("Dados de cadastro ja em uso", 400).emailJaCadastrado)
        assertFalse(falhaServidor("email_in_use", 400).emailJaCadastrado)
    }
}
