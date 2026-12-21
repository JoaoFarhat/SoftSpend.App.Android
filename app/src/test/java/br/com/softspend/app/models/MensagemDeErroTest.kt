package br.com.softspend.app.models

import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ErroCompraSemViagem
import br.com.softspend.app.services.ErroLeituraDaViagem
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.PastaDeRelatorios
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MensagemDeErroTest {

    @Test fun apiErrorMantemFraseERequestId() {
        val erro = APIError.ServerError("O servidor recusou o pedido.", "req-7", 500)

        val resultado = erro.paraErro()

        assertEquals("O servidor recusou o pedido.", resultado.mensagem)
        assertEquals("req-7", resultado.requestId)
    }

    @Test fun serverErrorComTracinhoEscondeRequestId() {
        val erro = APIError.ServerError("O servidor recusou o pedido.", "-", 500)

        val resultado = erro.paraErro()

        assertEquals("O servidor recusou o pedido.", resultado.mensagem)
        assertNull(resultado.requestId)
    }

    @Test fun relatorioMuitoGrandeMantemAFraseDele() {
        val erro = PastaDeRelatorios.RelatorioMuitoGrande()

        assertEquals("O arquivo passa do tamanho máximo (100 MB).", erro.paraErro().mensagem)
    }

    @Test fun erroSemEspacoMantemAFraseDele() {
        assertEquals(
            "Sem espaço no celular e sem internet: o gasto se perderia ao fechar o app. Libere espaço ou conecte à internet.",
            ErroSemEspaco().paraErro().mensagem,
        )
    }

    @Test fun erroCompraSemViagemMantemAFraseDele() {
        assertEquals(
            "Sem espaço no celular; libere espaço e lance de novo.",
            ErroCompraSemViagem.SemEspaco().paraErro().mensagem,
        )
        assertEquals(
            "Não foi possível ler esta compra agora. Tente de novo.",
            ErroCompraSemViagem.FilaIlegivel().paraErro().mensagem,
        )
        assertEquals(
            "Não foi possível lançar esta compra agora. Tente de novo.",
            ErroCompraSemViagem.FilaNaoGravou().paraErro().mensagem,
        )
    }

    @Test fun erroDaFaturaMantemAFraseDele() {
        assertEquals(
            "Formato não reconhecido. Envie a fatura em PDF, OFX ou CSV.",
            ArquivoFatura.Erro.TipoInvalido.paraErro().mensagem,
        )
    }

    @Test fun erroLeituraDaViagemViraSemConexao() = afirmaSemConexao(ErroLeituraDaViagem())

    @Test fun unknownHostViraSemConexao() = afirmaSemConexao(UnknownHostException("softspend.com.br"))

    @Test fun connectExceptionViraSemConexao() = afirmaSemConexao(ConnectException("recusado"))

    @Test fun noRouteToHostViraSemConexao() = afirmaSemConexao(NoRouteToHostException("sem rota"))

    @Test fun socketExceptionViraSemConexao() = afirmaSemConexao(SocketException("socket fechado"))

    @Test fun socketTimeoutViraSemConexao() = afirmaSemConexao(SocketTimeoutException("tempo esgotado"))

    @Test fun sslExceptionViraSemConexao() = afirmaSemConexao(SSLException("handshake"))

    @Test fun erroQualquerViraErroInesperadoSemTextoTecnico() {
        val resultado = IllegalStateException("boom").paraErro()

        assertEquals("Erro inesperado", resultado.mensagem)
        assertNull(resultado.requestId)
    }

    @Test fun ioExceptionComumTambemViraErroInesperado() {
        assertEquals("Erro inesperado", IOException("falha de disco").paraErro().mensagem)
    }

    private fun afirmaSemConexao(erro: Throwable) {
        val resultado = erro.paraErro()

        assertEquals(AuthService.SEM_CONEXAO, resultado.mensagem)
        assertNull(resultado.requestId)
    }
}
