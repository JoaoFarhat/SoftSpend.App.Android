package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.AcessoSemPlanos
import br.com.softspend.app.services.ConvitesDaViagem
import br.com.softspend.app.services.Repositorio
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * As frases do convite da viagem compartilhada (docs/viagem-compartilhada-android.md §8),
 * usadas pelo "Convidar" do dono e pelo "Entrar com código".
 */
object FrasesDoConvite {
    /** O `error` do servidor: código errado, vencido, usado ou cancelado (o mesmo 400 para todos). */
    const val CODIGO_CONVITE_INVALIDO = "invalid_invite_code"

    /** O `error` do servidor: a viagem já tem o dono e 5 convidados. */
    const val CODIGO_VIAGEM_CHEIA = "trip_full"

    const val CODIGO_INVALIDO = "Código inválido, vencido ou já usado."
    const val VIAGEM_CHEIA = "Esta viagem já tem 5 convidados."
    const val SEM_CONEXAO = "Sem conexão. Tente de novo quando voltar."
    const val VIAGEM_NAO_ENVIADA = "A viagem ainda está sendo enviada. Tente de novo em instantes."
    const val AVISO_GERAR_NOVO = "Gerar um novo código cancela o anterior."
    const val VALIDADE = "Vale por 7 dias."

    /**
     * Provisório: o aviso do `403 subscription_required` enquanto o app não tem
     * a tela de planos (`AcessoSemPlanos`). O iPhone não tem frase para isso
     * (o `tratarErroDeAcesso` do `AssinaturaViewModel.swift` abre os planos
     * direto); quando a tela de planos chegar, o aviso sai e o
     * [AcessoAssinatura] a abre. Único lugar do texto: Convidar e Entrar com código.
     */
    const val AVISO_ASSINATURA = "Viagem compartilhada faz parte da assinatura."

    /** O texto do "Compartilhar" (`Intent.ACTION_SEND`). */
    fun textoParaCompartilhar(codigo: String): String =
        "Entre na minha viagem no SoftSpend com o código $codigo. $VALIDADE"

    /**
     * A frase de cada erro do convite. O `403 subscription_required` não passa
     * por aqui: vai para o fluxo de assinatura ([AcessoAssinatura]).
     * Sem internet não há fila: a pessoa tenta de novo.
     */
    fun mensagem(erro: Throwable): MensagemDeErro {
        val servidor = erro as? APIError.ServerError
        return when {
            servidor?.statusCode == 400 && servidor.mensagem == CODIGO_CONVITE_INVALIDO ->
                MensagemDeErro(mensagem = CODIGO_INVALIDO)
            servidor?.statusCode == 409 && servidor.mensagem == CODIGO_VIAGEM_CHEIA ->
                MensagemDeErro(mensagem = VIAGEM_CHEIA)
            // A frase de limite que o app já usa no 429 (a do Redefinir senha).
            servidor?.statusCode == 429 -> MensagemDeErro(mensagem = RedefinirSenhaViewModel.Texto.muitasTentativas)
            erro is IOException -> MensagemDeErro(mensagem = SEM_CONEXAO)
            else -> erro.paraErro()
        }
    }
}

/**
 * O que a tela "Convidar" desenha. O [codigo] só vive aqui, na memória do
 * ViewModel: nunca vai para o Room, `SharedPreferences`, `SavedStateHandle` ou log.
 */
data class EstadoConvidar(
    val codigo: String? = null,
    val gerando: Boolean = false,
    val cancelando: Boolean = false,
    val erro: MensagemDeErro? = null,
    /** O `403 subscription_required`: a tela abre o fluxo de assinatura uma vez e chama [ConvidarViewModel.assinaturaVista]. */
    val pedirAssinatura: Boolean = false,
    /** O convite foi cancelado (ou a viagem não é do dono): a tela volta. */
    val concluido: Boolean = false,
) {
    val ocupado: Boolean get() = gerando || cancelando

    /** O texto do "Compartilhar"; `null` sem código. */
    val textoParaCompartilhar: String? get() = codigo?.let(FrasesDoConvite::textoParaCompartilhar)

    /** O código é segredo de quem convida: fora de qualquer log. */
    override fun toString(): String =
        "EstadoConvidar(codigo=${if (codigo == null) "null" else "***"}, gerando=$gerando, " +
            "cancelando=$cancelando, erro=$erro, pedirAssinatura=$pedirAssinatura, concluido=$concluido)"
}

/**
 * "Convidar", aberto pelo dono no Detalhe da viagem: lê o id da viagem no
 * servidor e espera o "Gerar código" da pessoa (`POST /ciclos/{id}/convites`),
 * porque gerar cancela o código anterior. "Gerar novo código" cancela o
 * anterior no servidor; "Cancelar convite" apaga os códigos em aberto e volta.
 */
class ConvidarViewModel(
    private val repositorio: Repositorio,
    private val convites: ConvitesDaViagem,
    salvo: SavedStateHandle,
    private val acesso: AcessoAssinatura = AcessoSemPlanos,
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private val _estado = MutableStateFlow(EstadoConvidar())
    val estado: StateFlow<EstadoConvidar> = _estado.asStateFlow()

    /** O id da viagem no servidor, lido ao abrir e relido no "Gerar código" quando ainda não existia. */
    private var backendId: Long? = null

    init {
        _estado.update { it.copy(gerando = true) }
        viewModelScope.launch {
            lerBackendIdDaViagem()
            _estado.update { it.copy(gerando = false) }
        }
    }

    private suspend fun lerBackendIdDaViagem(): Long? {
        val viagem = try {
            cicloId?.let { repositorio.observarViagem(it).first() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _estado.update { it.copy(gerando = false, erro = e.paraErro()) }
            return null
        }
        if (viagem == null || viagem.ehConvidado) {
            // Só o dono convida (a tela nem mostra o botão ao convidado).
            _estado.update { it.copy(gerando = false, concluido = true) }
            return null
        }
        val id = viagem.backendId
        if (id == null) {
            _estado.update {
                it.copy(gerando = false, erro = MensagemDeErro(mensagem = FrasesDoConvite.VIAGEM_NAO_ENVIADA))
            }
            return null
        }
        backendId = id
        return id
    }

    /** "Gerar código" da abertura ou "Gerar novo código" (cancela o anterior no servidor). */
    fun gerar() {
        if (_estado.value.ocupado) return
        _estado.update { it.copy(gerando = true) }
        viewModelScope.launch {
            val id = backendId ?: lerBackendIdDaViagem() ?: return@launch
            _estado.update { it.copy(erro = null) }
            pedirCodigo(id)
        }
    }

    private suspend fun pedirCodigo(id: Long) {
        try {
            val convite = convites.gerarConvite(id)
            _estado.update { it.copy(gerando = false, codigo = convite.codigo) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            falhou(e)
        }
    }

    /** "Cancelar convite": o código deixa de valer e a tela volta. */
    fun cancelar() {
        val id = backendId ?: return
        if (_estado.value.ocupado) return
        _estado.update { it.copy(cancelando = true) }
        viewModelScope.launch {
            try {
                convites.cancelarConvites(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                falhou(e)
                return@launch
            }
            _estado.update { it.copy(cancelando = false, codigo = null, concluido = true) }
        }
    }

    private fun falhou(e: Exception) {
        if (acesso.tratarErroDeAcesso(e)) {
            _estado.update { it.copy(gerando = false, cancelando = false, pedirAssinatura = true) }
        } else {
            _estado.update { it.copy(gerando = false, cancelando = false, erro = FrasesDoConvite.mensagem(e)) }
        }
    }

    fun assinaturaVista() {
        _estado.update { it.copy(pedirAssinatura = false) }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        /** Argumento da rota `convidar/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"
    }
}
