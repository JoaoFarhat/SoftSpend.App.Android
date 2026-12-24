package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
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
 * §4.1): valor, estabelecimento (opcional) e "Registrar". Numa abertura nova os
 * campos começam **vazios** e só mudam pelo que a pessoa digita — nada vem do
 * `Intent` (§4.6). O que foi digitado volta pelo [SavedStateHandle] quando o
 * Android encerra o processo; `gravando`, `erroValor` e `resposta` ficam só em memória.
 *
 * [registrar] é o `ContainerDoApp.registrarRapido` em produção (lança quando a
 * gravação falha); [temUsuario] é conferido na abertura para já mostrar
 * "Abra o SoftSpend" sem fazer a pessoa digitar à toa.
 */
class RegistrarGastoViewModel(
    temUsuario: () -> Boolean,
    private val registrar: suspend (valor: String, estabelecimento: String) -> ResultadoRegistro,
    private val salvo: SavedStateHandle,
) : ViewModel() {

    private val _estado = MutableStateFlow(
        EstadoRegistrarGasto(
            valor = salvo.get<String>(K_VALOR).orEmpty(),
            estabelecimento = salvo.get<String>(K_ESTABELECIMENTO).orEmpty(),
            resposta = if (temUsuario()) null else RespostaRegistro.SemConta,
        ),
    )
    val estado: StateFlow<EstadoRegistrarGasto> = _estado.asStateFlow()

    fun mudarValor(texto: String) {
        val digitado = texto.take(LIMITE_VALOR)
        salvo[K_VALOR] = digitado
        _estado.update { it.copy(valor = digitado, erroValor = null) }
    }

    fun mudarEstabelecimento(texto: String) {
        val digitado = texto.take(LIMITE_ESTABELECIMENTO)
        salvo[K_ESTABELECIMENTO] = digitado
        _estado.update { it.copy(estabelecimento = digitado) }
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
            if (resultado is ResultadoRegistro.Gravado || resultado is ResultadoRegistro.GuardadoSemViagem) limparSalvo()
            _estado.update { aplicar(it.copy(gravando = false), resultado) }
        }
    }

    private fun limparSalvo() {
        salvo.remove<String>(K_VALOR)
        salvo.remove<String>(K_ESTABELECIMENTO)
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
            MotivoRecusa.SemEspaco, MotivoRecusa.BancoPassageiro, MotivoRecusa.DiaApagado ->
                estado.copy(resposta = RespostaRegistro.Aviso(RegistroRapido.texto(resultado)))
        }
    }

    companion object {
        /** Mais que isso no valor é lixo (o teto é R$ 100.000,00). */
        const val LIMITE_VALOR = 20

        /** O título corta em 60; o campo aceita um pouco mais para a pessoa não perder o que colou. */
        const val LIMITE_ESTABELECIMENTO = 120

        /** Quanto a resposta de sucesso fica na tela antes de fechar sozinha. */
        const val FECHA_SOZINHA_MS = 3_000L

        private const val K_VALOR = "registrar_valor"
        private const val K_ESTABELECIMENTO = "registrar_estabelecimento"
    }
}
