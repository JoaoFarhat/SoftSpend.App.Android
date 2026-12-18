package br.com.softspend.app.models

import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.ErroCompraSemViagem
import br.com.softspend.app.services.ErroLeituraDaViagem
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.PastaDeRelatorios
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * O erro que a tela mostra (docs/telas-android.md §6.3.1 — o `ErrorManager`
 * do iOS): o ViewModel nunca guarda `Throwable`, só a frase pronta.
 */
data class MensagemDeErro(
    val titulo: String = "Erro",
    val mensagem: String,
    val requestId: String? = null,
)

/** Falha do banco ao ler as viagens/gastos das telas (página corrompida, defeito no armazenamento). */
val ERRO_LER_DADOS = MensagemDeErro(
    titulo = "Não deu certo",
    mensagem = "Não foi possível ler suas viagens agora. Tente de novo.",
)

/** Traduz o erro para a [MensagemDeErro] do diálogo. `requestId` `"-"` (sem id) some. */
fun Throwable.paraErro(): MensagemDeErro = when (this) {
    is APIError -> MensagemDeErro(
        mensagem = message ?: ERRO_INESPERADO,
        requestId = (this as? APIError.ServerError)?.requestId?.takeIf { it != "-" },
    )
    is PastaDeRelatorios.RelatorioMuitoGrande,
    is ErroSemEspaco,
    is ErroCompraSemViagem,
    is ArquivoFatura.Erro,
    -> MensagemDeErro(mensagem = message ?: ERRO_INESPERADO)
    is ErroLeituraDaViagem,
    is UnknownHostException,
    is ConnectException,
    is NoRouteToHostException,
    is SocketException,
    is SocketTimeoutException,
    is SSLException,
    -> MensagemDeErro(mensagem = AuthService.SEM_CONEXAO)
    else -> MensagemDeErro(mensagem = ERRO_INESPERADO)
}

private const val ERRO_INESPERADO = "Erro inesperado"
