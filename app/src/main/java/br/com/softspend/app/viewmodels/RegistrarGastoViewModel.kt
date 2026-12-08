package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.services.MotivoRecusa
import br.com.softspend.app.services.RegistroRapido
import br.com.softspend.app.services.ResultadoRegistro
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A resposta que toma o lugar do formulário depois do toque em "Registrar". */
sealed interface RespostaRegistro {
    val texto: String

    /** Gravou ou guardou na fila: a tela fecha sozinha em ~3 s. */
    data class Registrado(override val texto: String) : RespostaRegistro

    /** Duplicata, sem espaço ou falha na gravação: mensagem e "Fechar". */
    data class Aviso(override val texto: String) : RespostaRegistro

    /** Sem `user_data` salvo: "Abra o SoftSpend e entre na sua conta." e o botão "Abrir o SoftSpend". */
    data object SemConta : RespostaRegistro {
        override val texto: String = RegistroRapido.texto(ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario))
    }
}

/** O que o formulário rápido desenha. */
data class EstadoRegistrarGasto(
    val valor: String = "",
    val estabelecimento: String = "",
    /** Trava do toque duplo: com `true`, "Registrar" não faz nada. */
    val gravando: Boolean = false,
    /** O valor não foi entendido: a frase fica embaixo do campo e o formulário continua. */
    val erroValor: String? = null,
    val resposta: RespostaRegistro? = null,
)

/**
 * O formulário do atalho "Registrar gasto" (docs/open-finance-e-atalhos-android.md
 * §4.1): valor, estabelecimento (opcional) e "Registrar". Os campos começam
 * **vazios** e só mudam pelo que a pessoa digita — nada vem do `Intent` (§4.6).
 *
 * [registrar] é o `ContainerDoApp.registrarRapido` em produção (lança quando a
 * gravação falha); [temUsuario] é conferido na abertura para já mostrar
 * "Abra o SoftSpend" sem fazer a pessoa digitar à toa.
 */
class RegistrarGastoViewModel(
    temUsuario: () -> Boolean,
    private val registrar: suspend (valor: String, estabelecimento: String) -> ResultadoRegistro,
) : ViewModel() {

    private val _estado = MutableStateFlow(
        EstadoRegistrarGasto(resposta = if (temUsuario()) null else RespostaRegistro.SemConta),
    )
    val estado: StateFlow<EstadoRegistrarGasto> = _estado.asStateFlow()

    fun mudarValor(texto: String) {
        _estado.update { it.copy(valor = texto.take(LIMITE_VALOR), erroValor = null) }
    }

    fun mudarEstabelecimento(texto: String) {
        _estado.update { it.copy(estabelecimento = texto.take(LIMITE_ESTABELECIMENTO)) }
    }

    /**
     * "Registrar": grava uma vez só. A trava ([EstadoRegistrarGasto.gravando])
     * liga antes de a corrotina começar, na mesma thread do toque — um segundo
     * toque já encontra a trava ligada.
     */
    fun registrar() {
        val atual = _estado.value
        if (atual.gravando || atual.resposta != null) return
        _estado.update { it.copy(gravando = true, erroValor = null) }
        viewModelScope.launch {
            val resultado: ResultadoRegistro? = try {
                registrar(atual.valor, atual.estabelecimento)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _estado.update { aplicar(it.copy(gravando = false), resultado) }
        }
    }

    private fun aplicar(estado: EstadoRegistrarGasto, resultado: ResultadoRegistro?): EstadoRegistrarGasto = when (resultado) {
        null -> estado.copy(resposta = RespostaRegistro.Aviso(RegistroRapido.TEXTO_FALHA))
        is ResultadoRegistro.Gravado, is ResultadoRegistro.GuardadoSemViagem ->
            estado.copy(resposta = RespostaRegistro.Registrado(RegistroRapido.texto(resultado)))
        ResultadoRegistro.Duplicado -> estado.copy(resposta = RespostaRegistro.Aviso(RegistroRapido.texto(resultado)))
        is ResultadoRegistro.Recusado -> when (resultado.motivo) {
            // A pessoa está no formulário: corrige o campo e tenta de novo.
            MotivoRecusa.ValorInvalido -> estado.copy(erroValor = RegistroRapido.texto(resultado))
            MotivoRecusa.SemUsuario -> estado.copy(resposta = RespostaRegistro.SemConta)
            MotivoRecusa.SemEspaco -> estado.copy(resposta = RespostaRegistro.Aviso(RegistroRapido.texto(resultado)))
        }
    }

    companion object {
        /** Mais que isso no valor é lixo (o teto é R$ 100.000,00). */
        const val LIMITE_VALOR = 20

        /** O título corta em 60; o campo aceita um pouco mais para a pessoa não perder o que colou. */
        const val LIMITE_ESTABELECIMENTO = 120

        /** Quanto a resposta de sucesso fica na tela antes de fechar sozinha. */
        const val FECHA_SOZINHA_MS = 3_000L
    }
}
