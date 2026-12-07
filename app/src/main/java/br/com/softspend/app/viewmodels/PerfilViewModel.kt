package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.Consentimento
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.EstadoAutenticacao
import br.com.softspend.app.services.GuardaTema
import br.com.softspend.app.tema.PreferenciaTema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** O que o Perfil e ajustes desenha (docs/telas-android.md §7.8). */
data class EstadoPerfil(
    val nome: String = "",
    val email: String = "",
    val tema: PreferenciaTema = PreferenciaTema.automatico,
    /** "Leitura automática (comprovante e fatura)": ligado só com `true` (nunca perguntado = desligado). */
    val leituraAutomatica: Boolean = false,
    /** O diálogo "Excluir conta permanentemente?" está aberto. */
    val confirmandoExclusao: Boolean = false,
    /** Uma operação de conta em andamento (a exclusão): "Sair da conta" e "Excluir conta" ficam desligados. */
    val carregando: Boolean = false,
    /** A exclusão falhou: o alerta "Erro ao excluir conta". */
    val erro: MensagemDeErro? = null,
)

/**
 * O ViewModel do Perfil e ajustes (`PerfilView.swift` do iOS, sem as linhas
 * das fases 6 e 8). O [AuthService] continua dono da sessão: aqui só se
 * repassa o `logout()` e a exclusão ([AuthService.excluirConta], que roda no
 * escopo do serviço e sobrevive a este ViewModel) e se lê o `estado`.
 */
class PerfilViewModel(
    private val authService: AuthService,
    private val guardaTema: GuardaTema,
    /** A resposta à leitura automática (fase 5b, docs/comprovante-android.md §8.5). */
    private val consentimento: Consentimento = ConsentimentoEmMemoria(),
) : ViewModel() {

    private val confirmando = MutableStateFlow(false)
    private val leitura = MutableStateFlow(consentimento.leituraAutomatica == true)

    val estado: StateFlow<EstadoPerfil> =
        combine(authService.estado, guardaTema.tema, confirmando, leitura) { sessao, tema, aberto, lendo ->
            montar(sessao, tema, aberto, lendo)
        }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                montar(authService.estado.value, guardaTema.tema.value, confirmando.value, leitura.value),
            )

    /** "Leitura automática (comprovante e fatura)": ligar grava `true`, desligar grava `false`. */
    fun mudarLeituraAutomatica(ligada: Boolean) {
        consentimento.leituraAutomatica = ligada
        leitura.value = ligada
    }

    /** "Sair da conta": desligado enquanto a exclusão está em andamento. */
    fun sair() {
        if (authService.estado.value.carregando) return
        authService.logout()
    }

    fun pedirExclusao() {
        if (authService.estado.value.carregando) return
        confirmando.value = true
    }

    fun cancelarExclusao() {
        confirmando.value = false
    }

    /** "Excluir minha conta" do diálogo. */
    fun confirmarExclusao() {
        confirmando.value = false
        authService.excluirConta()
    }

    /** "Tema": grava e vale na hora (a raiz observa o mesmo [GuardaTema]). */
    fun escolherTema(tema: PreferenciaTema) {
        guardaTema.gravar(tema)
    }

    fun erroLido() {
        authService.limparErro()
    }

    private fun montar(
        sessao: EstadoAutenticacao,
        tema: PreferenciaTema,
        confirmandoExclusao: Boolean,
        leituraAutomatica: Boolean,
    ) = EstadoPerfil(
        nome = sessao.usuarioAtual?.nome.orEmpty(),
        email = sessao.usuarioAtual?.email.orEmpty(),
        tema = tema,
        leituraAutomatica = leituraAutomatica,
        confirmandoExclusao = confirmandoExclusao,
        carregando = sessao.carregando,
        erro = sessao.mensagemDeErro?.let { MensagemDeErro(titulo = TITULO_ERRO_EXCLUSAO, mensagem = it) },
    )

    companion object {
        const val TITULO_ERRO_EXCLUSAO = "Erro ao excluir conta"
    }
}
