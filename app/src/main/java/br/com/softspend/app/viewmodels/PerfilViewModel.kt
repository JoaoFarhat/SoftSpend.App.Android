package br.com.softspend.app.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.services.AuthService
import br.com.softspend.app.services.Consentimento
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.BloqueioDoApp
import br.com.softspend.app.services.EstadoAutenticacao
import br.com.softspend.app.services.LembreteFimDoDiaApp
import br.com.softspend.app.services.ResultadoBiometria
import br.com.softspend.app.services.GuardaTema
import br.com.softspend.app.tema.PreferenciaTema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    /** A linha "Avisos de diária" existe (fase 6a; `false` nos testes sem avisos). */
    val temAvisos: Boolean = false,
    /** O interruptor "Avisos de diária" (ausente = ligado). */
    val avisosAtivos: Boolean = true,
    /** Ligado, mas as notificações do app estão desligadas no Android: "Abrir configurações". */
    val notificacoesDesligadas: Boolean = false,
    /** A linha "Bloquear o app" existe (`false` nos testes sem bloqueio). */
    val temBloqueio: Boolean = false,
    /** A chave "Bloquear o app" (padrão desligada). */
    val bloqueioAtivo: Boolean = false,
    /** O celular não tem bloqueio de tela: desligado não liga; ligado abre sem pedir até desligar. */
    val semTravaNoCelular: Boolean = false,
    /** A linha "Lembrete de fim do dia" existe (`false` nos testes sem lembrete). */
    val temLembrete: Boolean = false,
    /** A chave "Lembrete de fim do dia" (ausente = ligada). */
    val lembreteAtivo: Boolean = true,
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
    /** O aviso de diária (fase 6a); `null` esconde a linha. */
    private val avisos: AvisosDeDiaria? = null,
    /** O bloqueio do app (decisão de 08/12); `null` esconde a linha "Bloquear o app". */
    private val bloqueio: BloqueioDoApp? = null,
    /** O celular tem bloqueio de tela (relido ao voltar das configurações). */
    private val celularTemTrava: () -> Boolean = { true },
    /** O lembrete de fim do dia; `null` esconde a linha. */
    private val lembrete: LembreteFimDoDiaApp? = null,
) : ViewModel() {

    private val confirmando = MutableStateFlow(false)
    private val leitura = MutableStateFlow(consentimento.leituraAutomatica == true)

    /** As notificações do app estão ligadas no Android (relido ao voltar das configurações). */
    private val permitidas = MutableStateFlow(avisos?.permissao?.permitida() ?: true)
    private val ativos: StateFlow<Boolean> = avisos?.guarda?.ativos ?: MutableStateFlow(true)
    private val lembreteAtivo: StateFlow<Boolean> = lembrete?.guarda?.lembreteAtivo ?: MutableStateFlow(true)

    private val bloqueioAtivo: StateFlow<Boolean> = bloqueio?.ativo ?: MutableStateFlow(false)
    private val temTrava = MutableStateFlow(bloqueio == null || celularTemTrava())

    val estado: StateFlow<EstadoPerfil> =
        combine(
            authService.estado,
            guardaTema.tema,
            confirmando,
            leitura,
            combine(ativos, permitidas, bloqueioAtivo, temTrava, lembreteAtivo) { ligados, ok, travado, trava, lembra ->
                Preferencias(ligados, ok, travado, trava, lembra)
            },
        ) { sessao, tema, aberto, lendo, p ->
            montar(sessao, tema, aberto, lendo, p)
        }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                montar(
                    authService.estado.value,
                    guardaTema.tema.value,
                    confirmando.value,
                    leitura.value,
                    Preferencias(ativos.value, permitidas.value, bloqueioAtivo.value, temTrava.value, lembreteAtivo.value),
                ),
            )

    /** O que vem das preferências do aparelho (avisos e bloqueio). */
    private data class Preferencias(
        val avisosAtivos: Boolean,
        val notificacoesPermitidas: Boolean,
        val bloqueioAtivo: Boolean,
        val celularTemTrava: Boolean,
        val lembreteAtivo: Boolean,
    )

    /**
     * "Bloquear o app" (regra 1): ligar e desligar pedem antes a digital, o
     * rosto ou a senha; cancelou, fica como estava. Sem bloqueio de tela no
     * celular não liga (o apoio explica, regra 2); já ligado, a chave continua
     * ligada e desligar não pede nada — não há o que conferir.
     */
    fun mudarBloqueio(ligar: Boolean) {
        val b = bloqueio ?: return
        if (!ligar) {
            if (!b.ativo.value) return
            if (!celularTemTrava()) {
                // Não há o que pedir: desliga direto.
                b.desligar()
                temTrava.value = false
                return
            }
            viewModelScope.launch {
                if (b.desligarComConfirmacao() == ResultadoBiometria.SemTrava) temTrava.value = false
            }
            return
        }
        if (b.ativo.value) return
        temTrava.value = celularTemTrava()
        if (!temTrava.value) return
        viewModelScope.launch {
            if (b.ligarComConfirmacao() == ResultadoBiometria.SemTrava) temTrava.value = false
        }
    }

    /** "Leitura automática (comprovante e fatura)": ligar grava `true`, desligar grava `false`. */
    fun mudarLeituraAutomatica(ligada: Boolean) {
        consentimento.leituraAutomatica = ligada
        leitura.value = ligada
    }

    /** O interruptor "Avisos de diária". */
    fun mudarAvisos(ligados: Boolean) {
        avisos?.guarda?.gravarAtivos(ligados)
        reconferirNotificacoes()
    }

    /**
     * O interruptor "Lembrete de fim do dia": ligar pede a permissão se ainda
     * não foi perguntada (uma vez só, a mesma marca dos avisos); as duas
     * posições replanejam o alarme (desligar cancela).
     */
    fun mudarLembrete(ligado: Boolean) {
        val l = lembrete ?: return
        viewModelScope.launch {
            l.mudarChave(ligado).join()
            reconferirNotificacoes()
        }
    }

    /** A tela voltou (talvez das configurações do Android): relê se as notificações estão ligadas. */
    fun reconferirNotificacoes() {
        avisos?.let { permitidas.value = it.permissao.permitida() }
        // Pode ter voltado de ligar o bloqueio de tela do celular.
        if (bloqueio != null) temTrava.value = celularTemTrava()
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
        p: Preferencias,
    ) = EstadoPerfil(
        nome = sessao.usuarioAtual?.nome.orEmpty(),
        email = sessao.usuarioAtual?.email.orEmpty(),
        tema = tema,
        leituraAutomatica = leituraAutomatica,
        confirmandoExclusao = confirmandoExclusao,
        carregando = sessao.carregando,
        erro = sessao.mensagemDeErro?.let { MensagemDeErro(titulo = TITULO_ERRO_EXCLUSAO, mensagem = it) },
        temAvisos = avisos != null,
        avisosAtivos = p.avisosAtivos,
        notificacoesDesligadas = avisos != null &&
            (p.avisosAtivos || (lembrete != null && p.lembreteAtivo)) && !p.notificacoesPermitidas,
        temBloqueio = bloqueio != null,
        bloqueioAtivo = p.bloqueioAtivo,
        semTravaNoCelular = bloqueio != null && !p.celularTemTrava,
        temLembrete = lembrete != null,
        lembreteAtivo = p.lembreteAtivo,
    )

    companion object {
        const val TITULO_ERRO_EXCLUSAO = "Erro ao excluir conta"
    }
}
