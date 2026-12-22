package br.com.softspend.app.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.RedefinicaoSenhaAPI
import br.com.softspend.app.services.RegraSenha
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Espelho de `ViewModels/RedefinirSenhaViewModel.swift` do iOS.
//
// "Esqueci minha senha" em duas etapas: e-mail → código de 6 dígitos + senha
// nova. O servidor responde igual com ou sem conta, então os textos dizem
// "se houver uma conta". Depois de trocar a senha, entra direto com ela.
//
// Depois de 5 códigos errados o servidor não manda código novo por 1 h e
// responde 202 do mesmo jeito — a tela conta as recusas por e-mail e bloqueia
// em vez de prometer um e-mail que não chega.

class RedefinirSenhaViewModel(
    email: String = "",
    private val api: RedefinicaoSenhaAPI,
    private val entrar: suspend (String, String) -> Boolean,
    private val escopo: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    enum class Etapa {
        EMAIL,
        CODIGO,

        /// A senha mudou, mas entrar com ela falhou: a tela manda voltar ao login.
        SENHA_ALTERADA,
    }

    object Texto {
        const val codigoInvalido = "Código incorreto ou expirado."
        const val codigoFormato = "O código tem 6 dígitos."
        const val emailInvalido = "Confira o e-mail informado."
        const val senhasDiferentes = "As senhas não conferem."
        const val senhaFraca = "A senha nova não atende aos requisitos."
        const val indisponivel = "A recuperação de senha ainda não está disponível. Tente mais tarde."
        const val muitasTentativas = "Muitas tentativas. Tente de novo em instantes."
        const val semConexao = "Sem conexão com o servidor. Confira a internet e tente de novo."
        const val inesperado = "Não foi possível concluir agora. Tente de novo."

        fun textoBloqueado(horas: Int): String {
            val unidade = if (horas == 1) "hora" else "horas"
            return "Muitas tentativas erradas. Por segurança, peça um novo código daqui a $horas $unidade."
        }

        val bloqueado = textoBloqueado(HORAS_BLOQUEIO)
    }

    var email by mutableStateOf(email.trim())

    private var _codigo by mutableStateOf("")

    /// Só dígitos, no máximo 6 (colar "123 456" do e-mail também vale).
    var codigo: String
        get() = _codigo
        set(valor) {
            _codigo = valor.filter { it.isASCIIDigito() }.take(6)
        }

    var novaSenha by mutableStateOf("")
    var confirmarSenha by mutableStateOf("")

    var etapa by mutableStateOf(Etapa.EMAIL)
        private set
    var carregando by mutableStateOf(false)
        private set
    var erro by mutableStateOf<String?>(null)
        private set

    /// Quantos erros foram postos. O TalkBack usa este número porque a frase
    /// pode ser exatamente a mesma da tentativa anterior.
    var tentativasComErro by mutableIntStateOf(0)
        private set

    /// Último erro foi o código recusado: a tela oferece "Pedir novo código".
    var codigoRecusado by mutableStateOf(false)
        private set

    /// Chegou em `maxTentativas` recusas: o servidor não manda código novo por
    /// `horasBloqueio` horas, então a tela não oferece mais reenvio.
    var bloqueado by mutableStateOf(false)
        private set
    var minutosValidade by mutableIntStateOf(15)
        private set
    var segundosParaReenviar by mutableIntStateOf(0)
        private set

    private var contagem: Job? = null

    /// Recusas `400 invalid_reset_code` do `redefinir` por e-mail (aparado e
    /// em minúsculas — o MySQL casa o e-mail sem caixa), desde que a tela
    /// abriu. `reenviarCodigo()` não zera: o código novo herda as erradas no
    /// servidor. `usarOutroEmail()` mantém a contagem de cada e-mail — trocar
    /// de e-mail recomeça, voltar ao mesmo retoma.
    private val recusasDeCodigoPorEmail = mutableMapOf<String, Int>()

    // MARK: Estado derivado

    val emailAparado: String get() = email.trim()
    val regra: RegraSenha get() = RegraSenha(novaSenha)
    val podeEnviarCodigo: Boolean get() = !carregando && emailPareceValido
    val podeReenviar: Boolean get() = !carregando && !bloqueado && segundosParaReenviar == 0
    val podeRedefinir: Boolean
        get() = !carregando && !bloqueado && codigo.length == 6 && regra.valida && novaSenha == confirmarSenha

    private val emailPareceValido: Boolean
        get() {
            val partes = emailAparado.split("@")
            return partes.size == 2 && partes[0].isNotEmpty() && partes[1].contains(".")
        }

    // MARK: Ações

    suspend fun enviarCodigo() {
        if (!emailPareceValido) {
            definirErro(Texto.emailInvalido)
            return
        }
        pedir()
    }

    suspend fun reenviarCodigo() {
        if (!podeReenviar) return
        codigo = ""
        pedir()
    }

    fun usarOutroEmail() {
        contagem?.cancel()
        segundosParaReenviar = 0
        codigo = ""
        novaSenha = ""
        confirmarSenha = ""
        erro = null
        codigoRecusado = false
        bloqueado = false
        etapa = Etapa.EMAIL
    }

    suspend fun redefinir() {
        if (bloqueado) return
        if (codigo.length != 6) {
            definirErro(Texto.codigoFormato)
            return
        }
        if (!regra.valida) {
            definirErro(Texto.senhaFraca)
            return
        }
        if (novaSenha != confirmarSenha) {
            definirErro(Texto.senhasDiferentes)
            return
        }

        carregando = true
        erro = null
        codigoRecusado = false
        try {
            api.redefinirSenha(emailAparado, codigo, novaSenha)
        } catch (e: CancellationException) {
            // Sair da tela no meio da chamada não é erro: repassa para a
            // corrotina morrer direito (como o `AuthService` faz).
            carregando = false
            throw e
        } catch (e: Throwable) {
            carregando = false
            if (contarRecusaDeCodigo(e)) {
                definirErro(Texto.bloqueado)
                bloqueado = true
            } else {
                mostrar(e)
            }
            return
        }

        val senha = novaSenha
        val entrou = entrar(emailAparado, senha)
        carregando = false
        limparSegredos()
        if (!entrou) etapa = Etapa.SENHA_ALTERADA
    }

    /// Apaga código e senhas da memória (ao sair da tela ou depois de trocar a senha).
    fun limparSegredos() {
        contagem?.cancel()
        codigo = ""
        novaSenha = ""
        confirmarSenha = ""
    }

    // MARK: Apoio

    private suspend fun pedir() {
        // Com `maxTentativas` recusas neste e-mail, o servidor não mandaria um
        // código novo — mas responderia 202 do mesmo jeito. Bloqueia aqui em
        // vez de prometer um e-mail que não chega.
        if ((recusasDeCodigoPorEmail[emailAparado.lowercase()] ?: 0) >= MAX_TENTATIVAS) {
            definirErro(Texto.bloqueado)
            bloqueado = true
            return
        }
        carregando = true
        erro = null
        codigoRecusado = false
        bloqueado = false
        try {
            val resposta = api.pedirCodigoRedefinicao(emailAparado)
            minutosValidade = maxOf(1, resposta.expiresInSeconds / 60)
            iniciarContagem(resposta.resendAfterSeconds)
            etapa = Etapa.CODIGO
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            mostrar(e)
        } finally {
            carregando = false
        }
    }

    private fun iniciarContagem(segundos: Int) {
        contagem?.cancel()
        segundosParaReenviar = maxOf(0, segundos)
        if (segundosParaReenviar <= 0) return
        contagem = escopo.launch {
            while (isActive) {
                delay(1000)
                if (segundosParaReenviar <= 1) {
                    segundosParaReenviar = 0
                    return@launch
                }
                segundosParaReenviar -= 1
            }
        }
    }

    /// Conta uma recusa `400 invalid_reset_code` do `redefinir` no e-mail
    /// aparado e diz se ela fechou a janela. Só o `redefinir` recebe esse
    /// código — e conta igual com ou sem conta, como o servidor responde.
    private fun contarRecusaDeCodigo(erro: Throwable): Boolean {
        if (erro !is APIError.ServerError || erro.statusCode != 400 || erro.mensagem != CODIGO_INVALIDO_SERVIDOR) {
            return false
        }
        val chave = emailAparado.lowercase()
        val recusas = (recusasDeCodigoPorEmail[chave] ?: 0) + 1
        recusasDeCodigoPorEmail[chave] = recusas
        return recusas >= MAX_TENTATIVAS
    }

    private fun definirErro(texto: String) {
        erro = texto
        // Depois do texto: quem lê o par nunca vê a tentativa nova com o erro velho.
        tentativasComErro += 1
    }

    private fun mostrar(erro: Throwable) {
        if (erro is APIError.ServerError) {
            when {
                erro.statusCode == 400 && erro.mensagem == CODIGO_INVALIDO_SERVIDOR -> {
                    definirErro(Texto.codigoInvalido)
                    codigoRecusado = true
                }
                erro.statusCode == 503 && erro.mensagem == EMAIL_INDISPONIVEL_SERVIDOR ->
                    definirErro(Texto.indisponivel)
                erro.statusCode == 429 -> definirErro(Texto.muitasTentativas)
                else -> definirErro(erro.mensagem.ifEmpty { Texto.inesperado })
            }
        } else if (erro is IOException) {
            definirErro(Texto.semConexao)
        } else {
            definirErro(Texto.inesperado)
        }
    }

    companion object {
        const val CODIGO_INVALIDO_SERVIDOR = "invalid_reset_code"
        const val EMAIL_INDISPONIVEL_SERVIDOR = "email_unavailable"

        /// Acompanhar `MAX_TENTATIVAS` e `JANELA_TENTATIVAS` do servidor
        /// (`services/redefinicao_senha_service.py`): com tantas recusas o
        /// servidor não manda código novo nesse período.
        const val MAX_TENTATIVAS = 5
        const val HORAS_BLOQUEIO = 1
    }
}

private fun Char.isASCIIDigito(): Boolean = this in '0'..'9'
