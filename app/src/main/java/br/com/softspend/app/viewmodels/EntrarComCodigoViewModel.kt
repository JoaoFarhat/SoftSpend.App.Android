package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.AcessoSemPlanos
import br.com.softspend.app.services.ConvitesDaViagem
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O código do convite tem 8 caracteres (letras e números). */
const val TAMANHO_CODIGO_CONVITE = 8

private val padraoCodigoNaMensagem = Regex(
    "\\b[cC][óÓoO][dD][iI][gG][oO][\\s:]+([A-Za-z0-9-]{8,9})(?![A-Za-z0-9-])"
)

/**
 * O código como o servidor espera: sem espaços (nem o hífen que o servidor
 * também ignora) e em maiúsculas. Para em [TAMANHO_CODIGO_CONVITE] caracteres.
 */
fun normalizarCodigoConvite(texto: String): String {
    val daMensagem = padraoCodigoNaMensagem.findAll(texto)
        .map { it.groupValues[1] }
        .firstOrNull { trecho ->
            val hifens = trecho.count { it == '-' }
            hifens <= 1 &&
                trecho.length - hifens == TAMANHO_CODIGO_CONVITE &&
                trecho.first() != '-' &&
                trecho.last() != '-'
        }
    return (daMensagem ?: texto)
        .filterNot { it.isWhitespace() || it == '-' }
        .uppercase(Locale.ROOT)
        .take(TAMANHO_CODIGO_CONVITE)
}

/** 8 letras (A–Z) ou números, já normalizado. */
fun codigoConviteCompleto(codigo: String): Boolean =
    codigo.length == TAMANHO_CODIGO_CONVITE && codigo.all { it in 'A'..'Z' || it in '0'..'9' }

/** O que a tela "Entrar com código" desenha. O código digitado também só vive aqui. */
data class EstadoEntrarComCodigo(
    val codigo: String = "",
    val entrando: Boolean = false,
    val erro: MensagemDeErro? = null,
    /** O `403 subscription_required`: a tela abre o fluxo de assinatura e chama [EntrarComCodigoViewModel.assinaturaVista]. */
    val pedirAssinatura: Boolean = false,
    /** Entrou: o id local da viagem, já gravada com dias e gastos; a tela a abre. */
    val entrouEm: UUID? = null,
) {
    val podeEntrar: Boolean get() = codigoConviteCompleto(codigo) && !entrando

    override fun toString(): String =
        "EstadoEntrarComCodigo(codigo=${if (codigo.isEmpty()) "" else "***"}, entrando=$entrando, " +
            "erro=$erro, pedirAssinatura=$pedirAssinatura, entrouEm=$entrouEm)"
}

/**
 * "Entrar com código", aberto em Viagens: normaliza o que foi digitado e
 * chama `POST /convites/aceitar`. Quem já participa (ou é o dono) recebe a
 * viagem do mesmo jeito (200) e a abre sem erro.
 */
class EntrarComCodigoViewModel(
    private val convites: ConvitesDaViagem,
    private val acesso: AcessoAssinatura = AcessoSemPlanos,
) : ViewModel() {

    private val _estado = MutableStateFlow(EstadoEntrarComCodigo())
    val estado: StateFlow<EstadoEntrarComCodigo> = _estado.asStateFlow()

    fun mudarCodigo(texto: String) {
        if (_estado.value.entrando) return
        _estado.update { it.copy(codigo = normalizarCodigoConvite(texto)) }
    }

    fun entrar() {
        val estado = _estado.value
        if (!estado.podeEntrar) return
        val codigo = estado.codigo
        _estado.update { it.copy(entrando = true) }
        viewModelScope.launch {
            val id = try {
                convites.aceitarConvite(codigo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (acesso.tratarErroDeAcesso(e)) {
                    _estado.update { it.copy(entrando = false, pedirAssinatura = true) }
                } else {
                    _estado.update { it.copy(entrando = false, erro = FrasesDoConvite.mensagem(e)) }
                }
                return@launch
            }
            if (id == null) {
                // Ninguém logado no aparelho quando a resposta chegou.
                _estado.update { it.copy(entrando = false, erro = APIError.Authentication().paraErro()) }
            } else {
                _estado.update { it.copy(entrando = false, entrouEm = id) }
            }
        }
    }

    /** A tela já abriu a viagem: não abre de novo ao voltar. */
    fun viagemAberta() {
        _estado.update { it.copy(entrouEm = null) }
    }

    fun assinaturaVista() {
        _estado.update { it.copy(pedirAssinatura = false) }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }
}
