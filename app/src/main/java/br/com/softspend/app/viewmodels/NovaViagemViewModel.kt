package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.intervaloViagem
import br.com.softspend.app.services.EncurtarViagem
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.LimiteTexto
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.ViagemApagada
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela Nova viagem / Editar viagem desenha (§7.3). */
data class EstadoNovaViagem(
    val editando: Boolean,
    /** `null` só ao editar, enquanto a viagem ainda não chegou do banco. */
    val formulario: FormularioViagem? = null,
    /** Linha da diária sugerida; `null` a esconde. */
    val textoSugestao: String? = null,
    /** Aviso perto do botão (validação, trava ou falha ao salvar), em `estouro`. */
    val erroSalvar: String? = null,
    /** Campo que recebe o foco quando [erroSalvar] é de validação; `null` nos outros erros. */
    val campoErro: FormularioViagem.CampoErro? = null,
    val salvando: Boolean = false,
    /** > 0: o diálogo "Encurtar a viagem?" está aberto com esta contagem. */
    val gastosEmRisco: Int = 0,
    /** Salvou: a tela fecha. */
    val concluido: Boolean = false,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    /** Falha ao ler a viagem no banco: o diálogo de erro comum. */
    val erro: MensagemDeErro? = null,
)

/**
 * O ViewModel de Nova viagem / Editar viagem (`NewCicloView.swift` do iOS):
 * o [FormularioViagem] puro + as travas de editar, o aviso de encurtar e o
 * salvamento. O que foi digitado vive no [SavedStateHandle] (girar a tela ou
 * o Android matar o processo não apaga nada, §2.1).
 *
 * Editar: `cicloId` vem do argumento da rota (`editar_viagem/{cicloId}`),
 * que a navegação já põe no [SavedStateHandle].
 */
class NovaViagemViewModel(
    private val repositorio: Repositorio,
    relogio: RelogioDoDia,
    private val salvo: SavedStateHandle,
) : ViewModel() {

    private val cicloId: UUID? = salvo.get<String>(ARG_CICLO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    private val hoje: LocalDate = relogio.hoje.value

    /** O fuso do relógio, lido na hora (só o ano do `periodo` de viagem sem dias). */
    private val fusoAgora: () -> ZoneId = relogio::fusoAgora

    /** O "Usar" fica no [SavedStateHandle]: girar ou morrer não faz a linha voltar. */
    private val sugestao = SugestaoDiariaNovaViagem(usada = salvo.get<Boolean>(K_SUGESTAO_USADA) == true)

    private val _estado = MutableStateFlow(
        EstadoNovaViagem(editando = cicloId != null, formulario = restaurar() ?: formularioNovo()),
    )
    val estado: StateFlow<EstadoNovaViagem> = _estado.asStateFlow()

    /** A viagem em edição como está no banco agora (dias e gastos vivos). */
    private var viagem: Viagem? = null
    private var pediuDias = false

    /** A coleta da viagem em andamento: recomeçada pelo "Tentar de novo". */
    private var leitura: Job? = null

    init {
        val id = cicloId
        if (id != null) {
            coletarViagem(id)
        } else {
            carregarSugestao()
        }
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        val id = cicloId ?: return
        coletarViagem(id)
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     * O [pediuDias] não volta a `false`: o pedido dos dias já feito continua valendo.
     */
    private fun coletarViagem(id: UUID) {
        leitura?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        leitura = viewModelScope.launch {
            repositorio.observarViagem(id)
                .capturarErroDeLeitura {
                    _estado.update { it.copy(leituraFalhou = true, erro = ERRO_LER_DADOS) }
                }
                .collect { atual ->
                    viagem = atual
                    if (atual == null) return@collect
                    if (_estado.value.formulario == null) {
                        mudarFormulario(formularioDaViagem(atual), limparErro = false)
                    }
                    // Viagem sincronizada sem dias locais: pede os dias ao servidor,
                    // que salvar exige para editar sem corromper a viagem.
                    if (!pediuDias && atual.backendId != null && atual.dias.isEmpty()) {
                        pediuDias = true
                        pedirDias(id)
                    }
                }
        }
    }

    // MARK: Campos

    fun mudarDestino(texto: String) = editar { it.copy(destino = LimiteTexto.cortarTitulo(texto)) }
    fun mudarIda(data: LocalDate) = editar { it.mudarIda(data) }
    fun mudarVolta(data: LocalDate) = editar { it.mudarVolta(data) }
    fun editarTotal(texto: String) = editar { it.editarTotal(texto) }
    fun editarDiaria(texto: String) = editar { it.editarDiaria(texto) }

    /** "Moeda da viagem": a que vem marcada ao lançar um gasto (padrão Real). */
    fun escolherMoeda(codigo: String) = editar { it.escolherMoeda(codigo) }

    /**
     * "Usar" da sugestão: passa pela mesma edição da diária digitada (mudar as
     * datas recalcula o total) e marca o uso no [SavedStateHandle]. Com a
     * diária já preenchida, [SugestaoDiariaNovaViagem.usar] não mexe nela.
     */
    fun usarSugestao() {
        if (cicloId != null || _estado.value.salvando) return
        val form = _estado.value.formulario ?: return
        val novo = sugestao.usar(form)
        if (sugestao.usada) salvo[K_SUGESTAO_USADA] = true
        if (novo != form) mudarFormulario(novo, limparErro = true)
    }

    /** Ao sair de um campo de valor: reformata ("2.700,00"). Não limpa o aviso. */
    fun formatarCampos() {
        val form = _estado.value.formulario ?: return
        mudarFormulario(form.formatarCampos(), limparErro = false)
    }

    // MARK: Salvar

    /**
     * "Criar viagem" / "Salvar alterações". Síncrono até decidir (o segundo
     * toque com `salvando` não faz nada); valida, confere o encurtar e grava.
     */
    fun salvar() {
        val atual = _estado.value
        if (atual.salvando || atual.gastosEmRisco > 0) return
        val form = (atual.formulario ?: return).formatarCampos()
        mudarFormulario(form, limparErro = false)
        form.erroDeValidacao?.let { erro ->
            _estado.update { it.copy(erroSalvar = erro.mensagem, campoErro = erro.campo) }
            return
        }
        _estado.update { it.copy(erroSalvar = null, campoErro = null) }

        // Encurtar a viagem apaga os dias fora das novas datas e os gastos deles:
        // com gastos em risco, confirma antes (mesma ordem do iOS).
        if (cicloId != null) {
            val v = viagem
            // Formulário restaurado (processo morto) antes de a viagem voltar do
            // banco: sem ela não dá para contar os gastos em risco — não grava.
            if (v == null) {
                _estado.update { it.copy(erroSalvar = DIAS_CARREGANDO, campoErro = null) }
                return
            }
            // Antes do aviso de encurtar: sem o id do servidor o gravar trava em
            // "ainda está sincronizando" — abrir o diálogo faria a pessoa
            // confirmar "Salvar e excluir" para só então descobrir que não salva.
            if (v.backendId == null) {
                _estado.update { it.copy(erroSalvar = SINCRONIZANDO, campoErro = null) }
                return
            }
            val emRisco = EncurtarViagem.gastosForaDoPeriodo(v.dias, form.ida, form.volta)
            if (emRisco > 0) {
                _estado.update { it.copy(gastosEmRisco = emRisco) }
                return
            }
        }
        gravar(form)
    }

    /** "Salvar e excluir" do aviso de encurtar: o formulário não mudou com o diálogo aberto. */
    fun confirmarEncurtar() {
        val form = _estado.value.formulario ?: return
        if (_estado.value.salvando) return
        _estado.update { it.copy(gastosEmRisco = 0) }
        gravar(form)
    }

    /** "Cancelar" do aviso de encurtar: volta ao formulário sem gravar. */
    fun cancelarEncurtar() {
        _estado.update { it.copy(gastosEmRisco = 0) }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    private fun gravar(form: FormularioViagem) {
        val total: BigDecimal = form.total ?: return
        val titulo = form.destino.trim()
        val id = cicloId
        if (id != null) {
            val v = viagem
            if (v == null) {
                _estado.update { it.copy(erroSalvar = DIAS_CARREGANDO, campoErro = null) }
                return
            }
            if (v.backendId == null) {
                // O envio da viagem nova ainda não voltou com o id do servidor.
                _estado.update { it.copy(erroSalvar = SINCRONIZANDO, campoErro = null) }
                return
            }
            if (v.dias.isEmpty()) {
                // Sem os dias locais, editar recriaria todos os dias: a viagem
                // ficaria com dias duplicados ou em datas erradas.
                _estado.update { it.copy(erroSalvar = DIAS_CARREGANDO, campoErro = null) }
                return
            }
        }
        // `salvando` liga antes da corrotina: o segundo toque já encontra o botão travado.
        _estado.update { it.copy(salvando = true, erroSalvar = null, campoErro = null) }
        viewModelScope.launch {
            try {
                if (id != null) {
                    repositorio.editarViagem(id, titulo, form.ida, form.volta, total, form.moeda)
                } else {
                    repositorio.criarViagem(titulo, form.ida, form.volta, total, form.moeda)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val frase = if (e is ErroSemEspaco || e is ViagemApagada) {
                    e.message ?: ""
                } else if (id != null) {
                    "Não foi possível salvar a viagem. Tente novamente."
                } else {
                    "Não foi possível criar a viagem. Tente novamente."
                }
                _estado.update { it.copy(salvando = false, erroSalvar = frase, campoErro = null) }
                return@launch
            }
            // Estado zerado antes de fechar.
            limparSalvo()
            _estado.update {
                it.copy(salvando = false, erroSalvar = null, campoErro = null, gastosEmRisco = 0, concluido = true)
            }
        }
    }

    // MARK: Privado

    /**
     * Uma leitura só do banco local ao criar (`first`, sem `atualizar` e sem
     * rede). Erro de leitura só esconde a sugestão — nunca vira aviso do
     * formulário. A edição nem chama esta leitura.
     */
    private fun carregarSugestao() {
        viewModelScope.launch {
            try {
                sugestao.carregar(hoje) { repositorio.observarViagens().first() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sem aviso: a sugestão é um extra.
            }
            atualizarTextoSugestao()
        }
    }

    private fun textoSugestao(form: FormularioViagem?): String? =
        form?.let { sugestao.texto(criando = cicloId == null, diariaTexto = it.diariaTexto) }

    private fun atualizarTextoSugestao() {
        _estado.update { it.copy(textoSugestao = textoSugestao(it.formulario)) }
    }

    private fun pedirDias(id: UUID) {
        viewModelScope.launch {
            try {
                repositorio.abrirViagem(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sem diálogo sobre o formulário (§6.3): a trava de "dias
                // carregando" avisa ao salvar.
            }
        }
    }

    private fun editar(mudar: (FormularioViagem) -> FormularioViagem) {
        val form = _estado.value.formulario ?: return
        if (_estado.value.salvando) return
        mudarFormulario(mudar(form), limparErro = true)
    }

    private fun mudarFormulario(form: FormularioViagem, limparErro: Boolean) {
        guardar(form)
        _estado.update {
            val base = if (limparErro) {
                it.copy(formulario = form, erroSalvar = null, campoErro = null)
            } else {
                it.copy(formulario = form)
            }
            base.copy(textoSugestao = textoSugestao(form))
        }
    }

    /** Nova viagem: hoje até hoje + 7. Editar: espera a viagem chegar do banco. */
    private fun formularioNovo(): FormularioViagem? =
        if (cicloId != null) null else FormularioViagem.novo(ida = hoje, volta = hoje.plusDays(7), hoje = hoje)

    /** Editar começa pelo total e pelas datas dos dias (sem dias, pelo `periodo`; nunca por "hoje + 7"). */
    private fun formularioDaViagem(v: Viagem): FormularioViagem {
        val intervalo = intervaloViagem(v, fusoAgora())
        val ida = intervalo?.first ?: hoje
        val volta = intervalo?.second ?: ida
        return FormularioViagem.novo(
            ida = ida, volta = volta, hoje = hoje, total = v.valorTotal, destino = v.titulo,
            datasOriginais = ida to volta,
            moeda = v.moeda,
        )
    }

    private fun guardar(f: FormularioViagem) {
        salvo[K_DESTINO] = f.destino
        salvo[K_IDA] = f.ida.toEpochDay()
        salvo[K_VOLTA] = f.volta.toEpochDay()
        salvo[K_TOTAL] = f.totalTexto
        salvo[K_DIARIA] = f.diariaTexto
        salvo[K_ULTIMO] = f.ultimoEditado?.name
        salvo[K_IDA_ORIGINAL] = f.idaOriginal?.toEpochDay()
        salvo[K_VOLTA_ORIGINAL] = f.voltaOriginal?.toEpochDay()
        salvo[K_MOEDA] = f.moeda
    }

    private fun limparSalvo() {
        for (k in listOf(K_DESTINO, K_IDA, K_VOLTA, K_TOTAL, K_DIARIA, K_ULTIMO, K_IDA_ORIGINAL, K_VOLTA_ORIGINAL, K_MOEDA, K_SUGESTAO_USADA)) {
            salvo.remove<Any>(k)
        }
    }

    /** O formulário que o processo morto deixou no [SavedStateHandle]; `null` se não há. */
    private fun restaurar(): FormularioViagem? {
        val ida = salvo.get<Long>(K_IDA) ?: return null
        val volta = salvo.get<Long>(K_VOLTA) ?: return null
        return FormularioViagem(
            destino = salvo.get<String>(K_DESTINO).orEmpty(),
            ida = LocalDate.ofEpochDay(ida),
            volta = LocalDate.ofEpochDay(volta),
            totalTexto = salvo.get<String>(K_TOTAL).orEmpty(),
            diariaTexto = salvo.get<String>(K_DIARIA).orEmpty(),
            ultimoEditado = salvo.get<String>(K_ULTIMO)?.let { n -> FormularioViagem.Campo.entries.firstOrNull { it.name == n } },
            hoje = hoje,
            idaOriginal = salvo.get<Long>(K_IDA_ORIGINAL)?.let { LocalDate.ofEpochDay(it) },
            voltaOriginal = salvo.get<Long>(K_VOLTA_ORIGINAL)?.let { LocalDate.ofEpochDay(it) },
            moeda = MoedaNaTela.codigoValido(salvo.get<String>(K_MOEDA)),
        )
    }

    companion object {
        /** Argumento da rota `editar_viagem/{cicloId}`. */
        const val ARG_CICLO_ID = "cicloId"

        private const val DIAS_CARREGANDO = "Os dias da viagem ainda estão carregando. Tente de novo em instantes."
        private const val SINCRONIZANDO = "A viagem ainda está sincronizando. Tente editar daqui a pouco."

        private const val K_DESTINO = "form_destino"
        private const val K_IDA = "form_ida"
        private const val K_VOLTA = "form_volta"
        private const val K_TOTAL = "form_total"
        private const val K_DIARIA = "form_diaria"
        private const val K_ULTIMO = "form_ultimo"
        private const val K_IDA_ORIGINAL = "form_ida_original"
        private const val K_VOLTA_ORIGINAL = "form_volta_original"
        private const val K_MOEDA = "form_moeda"
        private const val K_SUGESTAO_USADA = "sugestao_diaria_usada"
    }
}
