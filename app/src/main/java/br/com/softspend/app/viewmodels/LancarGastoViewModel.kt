package br.com.softspend.app.viewmodels

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.FaixaDiaria
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.MoedaDoGasto
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.network.CotacaoApi
import br.com.softspend.app.network.lerDiaDaCotacao
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.GuardaDeCotacoesEmMemoria
import br.com.softspend.app.services.GuardaValoresDeTexto
import br.com.softspend.app.services.MoedaNaTela
import java.math.BigDecimal
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.diaDeHoje
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.faixaDaDiaria
import br.com.softspend.app.services.AplicarLeitura
import br.com.softspend.app.services.ComprovanteParaGravar
import br.com.softspend.app.services.Consentimento
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.ErroDeComprovante
import br.com.softspend.app.services.AvisosDeDiaria
import br.com.softspend.app.services.LembreteFimDoDiaApp
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.FalhaComprovante
import br.com.softspend.app.services.DiaApagado
import br.com.softspend.app.services.GastoApagado
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.editarGastoComComprovante
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** As etapas do `LancarGastoView` do iOS (docs/comprovante-android.md §8.2). */
enum class EtapaLancar { CONSENTIMENTO, CAMERA, CONFIRMAR }

/**
 * A nota anexada no formulário, **só em memória** (fora do [SavedStateHandle]):
 * matar o processo devolve o formulário sem ela (§8.2). Nunca vai para log.
 */
sealed interface NotaDoRascunho {
    /** Foto (câmera, galeria ou arquivo de imagem), de pé; vira JPEG (≤ 9 MB) só ao salvar. */
    class Foto(val imagem: Bitmap, val miniatura: Bitmap) : NotaDoRascunho {
        override fun toString() = "Foto(***)"
    }

    /** PDF escolhido em "Arquivos" (até 9 MB, já conferido pelo `NotaFiscal.abrir`). PDF não passa pela leitura. */
    class Pdf(val bytes: ByteArray) : NotaDoRascunho {
        override fun toString() = "Pdf(***)"
    }
}

/** O anexo guardado enquanto a folha do consentimento espera resposta. */
private sealed interface AnexoPendente {
    /** O que veio de "Adicionar comprovante" do Confirmar (ainda precisa abrir o `Uri`). */
    data class DoConfirmar(val resultado: ResultadoComprovante) : AnexoPendente

    /** A nota já lida pela entrada do "Compartilhar" (não tem `Uri` para abrir de novo). */
    data class Pronta(val arquivo: NotaFiscal.Arquivo) : AnexoPendente
}

/** O que a tela Lançar gasto / Editar gasto desenha (§7.5 do telas-android.md e §8.2/§8.3 do comprovante-android.md). */
data class EstadoLancarGasto(
    val hoje: LocalDate,
    val rascunho: RascunhoGasto,
    /** A viagem do gasto como está no banco agora; `null` enquanto carrega ou se sumiu. */
    val viagem: Viagem? = null,
    /** As opções do menu "Data" (um dia por data, §7.5). */
    val dias: List<Dia> = emptyList(),
    /** O dia escolhido no rascunho, para o texto "Quarta, 23/07". */
    val diaEscolhido: Dia? = null,
    val faixa: FaixaDiaria? = null,
    /** O conteúdo ainda está sendo lido do banco antes de o formulário abrir. */
    val carregando: Boolean = true,
    /** A viagem não pôde ser lida antes de o formulário iniciar: a tela oferece "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    /** Editar: o gasto foi apagado (aqui ou no sync). */
    val gastoNaoEncontrado: Boolean = false,
    /** Salvou: a tela fecha. */
    val concluido: Boolean = false,
    /** Falha ao ler a viagem no banco: o diálogo de erro comum. */
    val erro: MensagemDeErro? = null,
    /** A etapa aberta: consentimento → câmera → confirmar (o "+" abre direto no confirmar). */
    val etapa: EtapaLancar = EtapaLancar.CONFIRMAR,
    /** Começou por "Fotografar comprovante": o voltar do confirmar é "Refazer foto". */
    val comFoto: Boolean = false,
    /** A nota nova anexada agora (só em memória). */
    val nota: NotaDoRascunho? = null,
    /** Editar: o gasto já tinha nota (enviada ou pendente de envio, sem remoção pendente). */
    val notaSalva: Boolean = false,
    val notaSalvaPdf: Boolean = false,
    /** Editar: a miniatura da nota guardada no aparelho (a do servidor é da tarefa 5c). */
    val miniaturaSalva: Bitmap? = null,
    /** Editar: "Remover comprovante" da nota salva (vale ao salvar). */
    val removerNotaSalva: Boolean = false,
    /** A leitura do comprovante está em andamento ("Lendo o comprovante com IA"). */
    val lendo: Boolean = false,
    /** O arquivo escolhido ainda está sendo lido: o Salvar espera. */
    val preparandoNota: Boolean = false,
    /** A foto anexada pelo Confirmar espera a resposta do consentimento (folha). */
    val perguntandoConsentimento: Boolean = false,
    /** A sugestão da cotação está a caminho (o indicador pequeno da linha "Cotação"). */
    val buscandoCotacao: Boolean = false,
) {
    val editando: Boolean get() = rascunho.editando

    /** `temComprovante` do iOS: nota nova, ou a salva que não foi removida. */
    val temComprovante: Boolean get() = nota != null || (notaSalva && !removerNotaSalva)

    /** `comprovanteEhPdf` do iOS. */
    val comprovanteEhPdf: Boolean
        get() = nota is NotaDoRascunho.Pdf || (nota == null && temComprovante && notaSalvaPdf)

    /** A imagem da miniatura: a foto nova, ou a nota salva que abriu no aparelho. */
    val miniatura: Bitmap?
        get() = (nota as? NotaDoRascunho.Foto)?.miniatura ?: if (nota == null && temComprovante) miniaturaSalva else null

    /** O Salvar: o do rascunho, e não enquanto o arquivo escolhido ainda está sendo lido. */
    val podeSalvar: Boolean get() = rascunho.podeSalvar && !preparandoNota
}

/**
 * O ViewModel de Lançar gasto / Editar gasto (o `LancarGastoView` e o
 * `RascunhoGasto` do iOS). O que foi digitado vive no [SavedStateHandle]
 * (§2.1 do telas-android.md); a nota, a foto e o texto lido ficam **só em
 * memória** (§8.2 do comprovante-android.md).
 *
 * Rotas: `lancar/{cicloId}?comFoto={comFoto}` (novo) e
 * `lancar/{cicloId}/{gastoId}` (editar); a navegação já põe os argumentos no
 * [SavedStateHandle].
 */
class LancarGastoViewModel(
    private val repositorio: Repositorio,
    private val relogio: RelogioDoDia,
    private val salvo: SavedStateHandle,
    /** O aviso de diária (fase 6a); `null` nos testes que não o usam. */
    private val avisos: AvisosDeDiaria? = null,
    /** A resposta da pessoa à leitura automática (§5.4). */
    private val consentimento: Consentimento = ConsentimentoEmMemoria(),
    /** A leitura do comprovante (o `LeituraComprovante.ler`); `null` = sem leitura. */
    private val lerComprovante: (suspend (Bitmap, AplicarLeitura) -> String?)? = null,
    /** Abre o arquivo escolhido (o `NotaFiscal.abrir` pelo `ContentResolver`, fora da thread principal). */
    private val abrirArquivo: suspend (Uri) -> NotaFiscal.Arquivo = { NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER) },
    /** Editar: abre a nota guardada no aparelho e devolve a miniatura; `null` = sem miniatura. */
    private val abrirNotaSalva: (suspend (UUID) -> Bitmap?)? = null,
    /** Editar: baixa e decodifica a foto do servidor (sem nota local); `null` = sem foto do servidor. */
    private val baixarMiniatura: (suspend (String) -> Bitmap?)? = null,
    /** Codifica a foto em JPEG (≤ 9 MB), na hora de salvar. */
    private val codificar: (Bitmap) -> ByteArray? = { NotaFiscal.codificar(it) },
    /** Onde roda o que é pesado ao salvar com nota (codificar, cifrar e gravar o arquivo). */
    private val trabalho: CoroutineDispatcher = Dispatchers.Default,
    /** A cotação sugerida (`GET /cotacao/{moeda}`); `null` = sem busca (vale a última usada). */
    private val cotacaoApi: CotacaoApi? = null,
    /** Onde fica a última cotação usada em cada moeda. */
    private val guardaCotacoes: GuardaValoresDeTexto = GuardaDeCotacoesEmMemoria(),
    /** O lembrete de fim do dia: pede a permissão depois do gasto (como os avisos); `null` nos testes. */
    private val lembrete: LembreteFimDoDiaApp? = null,
) : ViewModel() {

    private val cicloId: UUID? = uuid(salvo.get<String>(ARG_CICLO_ID))
    private val gastoId: UUID? = uuid(salvo.get<String>(ARG_GASTO_ID))
    private val copiarDe: UUID? = if (gastoId == null) uuid(salvo.get<String>(ARG_COPIAR_DE)) else null
    private val comFoto: Boolean = gastoId == null && salvo.get<Boolean>(ARG_COM_FOTO) == true

    /** O rascunho já recebeu o dia padrão (novo) ou o gasto do banco (editar). */
    private var iniciado = false

    /** O gasto de "Lançar de novo" já foi lido (uma vez só). */
    private var copiaIniciada = false

    /** A cópia chegou: a moeda dela não é trocada pela moeda padrão da viagem. */
    private var copiaAplicada = false

    /** A leitura do comprovante em andamento: cancelada ao salvar, ao "Refazer foto" e ao sair. */
    private var leitura: Job? = null

    /** O arquivo escolhido sendo lido. */
    private var abertura: Job? = null

    /** O anexo esperando a resposta do consentimento em folha. */
    private var aguardandoConsentimento: AnexoPendente? = null

    /** O processo morto deixou um rascunho: a moeda dele vale, não a da viagem. */
    private val restaurado: Boolean = salvo.contains(K_TITULO)

    /** A busca da cotação sugerida em andamento: cancelada ao trocar de moeda e ao salvar. */
    private var buscaCotacao: Job? = null

    /** A coleta da viagem em andamento: recomeçada pelo "Tentar de novo". */
    private var coletaViagem: Job? = null

    /** A primeira busca da sugestão (ao abrir) já foi pedida. */
    private var pediuSugestaoInicial = false

    private val _estado = MutableStateFlow(
        EstadoLancarGasto(
            hoje = relogio.hoje.value,
            rascunho = restaurar() ?: RascunhoGasto(gastoId = gastoId),
            carregando = gastoId != null,
            etapa = etapaInicial(),
            comFoto = comFoto,
        ),
    )
    val estado: StateFlow<EstadoLancarGasto> = _estado.asStateFlow()

    init {
        val id = cicloId
        if (id == null) {
            _estado.update { it.copy(carregando = false) }
        } else {
            iniciarColetaViagem(id)
        }
        val origem = copiarDe
        // Processo morto: o SavedStateHandle já tem o rascunho (copiado ou
        // digitado); ele não é copiado de novo.
        if (origem != null && !salvo.contains(K_TITULO)) {
            viewModelScope.launch {
                val gasto = try {
                    repositorio.observarGasto(origem).first()?.gasto
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _estado.update { it.copy(erro = ERRO_LER_DADOS) }
                    null
                }
                aplicarCopia(gasto)
            }
        }
    }

    // MARK: Campos

    fun mudarTitulo(texto: String) = editar { it.comTitulo(texto) }
    fun mudarValor(texto: String) = editar { it.comValor(texto) }
    fun escolherCategoria(categoria: Categoria) = editar { it.comCategoria(categoria) }
    fun escolherDia(diaId: UUID) = editar { it.copy(diaId = diaId) }

    /** O seletor "Quem pagou"; `null` = "Não informado". */
    fun escolherQuemPagou(quemPagou: QuemPagou?) = editar { it.comQuemPagou(quemPagou) }

    // MARK: Moeda e cotação

    /**
     * O seletor de moeda ao lado do valor. Real limpa a cotação (o gasto salva
     * sem os três campos); outra moeda zera a cotação e busca a sugestão.
     */
    fun trocarMoeda(codigo: String) {
        val atual = _estado.value.rascunho
        if (atual.salvando || MoedaNaTela.codigoValido(codigo) == atual.moeda) return
        pararBuscaCotacao()
        editar { it.trocarMoeda(codigo) }
        prepararCotacao()
    }

    /** Cotação digitada: fica fixa, a sugestão que chegar depois não a troca. */
    fun mudarCotacao(texto: String) = editar { it.editarCotacao(texto) }

    /**
     * Em outra moeda, sem cotação fixada nem busca em andamento e com o campo
     * vazio, pede a sugestão ao servidor. Na edição a cotação guardada já está
     * fixada e nada é buscado.
     */
    private fun prepararCotacao() {
        val rascunho = _estado.value.rascunho
        if (!rascunho.precisaDeSugestao || buscaCotacao?.isActive == true) return
        val moeda = rascunho.moeda
        _estado.update { it.copy(buscandoCotacao = true) }
        buscaCotacao = viewModelScope.launch {
            val resposta = try {
                cotacaoApi?.cotacao(moeda)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nunca mostra erro: o lançamento não trava por causa da busca.
                Log.i(TAG, "cotação sugerida indisponível ($moeda): ${e::class.simpleName}")
                null
            }
            val sugestao = resposta?.takeIf { it.cotacao > BigDecimal.ZERO }
            if (!isActive) return@launch
            val ultima = if (sugestao == null) GastoEmMoeda.ultimaCotacao(moeda, guardaCotacoes) else null
            _estado.update { it.copy(buscandoCotacao = false) }
            val atual = _estado.value.rascunho
            if (!atual.salvando) {
                val novo = atual.receberSugestao(moeda, sugestao, ultima)
                if (novo != atual) mudarRascunho(novo)
            }
        }
    }

    private fun pararBuscaCotacao() {
        buscaCotacao?.cancel()
        buscaCotacao = null
        _estado.update { it.copy(buscandoCotacao = false) }
    }

    // MARK: Etapas (o `LancarGastoView` do iOS)

    /** "Permitir leitura" / "Agora não, preencho eu" (tela cheia ou a folha do Confirmar). */
    fun responderConsentimento(permitiu: Boolean) {
        consentimento.leituraAutomatica = permitiu
        if (_estado.value.etapa == EtapaLancar.CONSENTIMENTO) mudarEtapa(EtapaLancar.CAMERA)
        liberarAnexoAguardando()
    }

    /** A folha do consentimento fechou sem resposta: anexa a foto sem ler (nada é gravado). */
    fun consentimentoSemResposta() {
        liberarAnexoAguardando()
    }

    /** O que a câmera devolveu: anexa (lendo, se houver consentimento) e vai para o confirmar. */
    fun receberDaCamera(resultado: ResultadoComprovante) {
        when (resultado) {
            is ResultadoComprovante.Foto -> receberImagem(resultado.imagem, ler = true)
            is ResultadoComprovante.Arquivo -> receberArquivo(resultado.uri, ler = true)
            ResultadoComprovante.SemFoto -> removerComprovante()
        }
        mudarEtapa(EtapaLancar.CONFIRMAR)
    }

    /**
     * O ✕ da câmera: volta ao confirmar se já há foto, título ou valor.
     * `true` = não há nada: o Lançar fecha.
     */
    fun fecharCamera(): Boolean {
        val e = _estado.value
        if (e.temComprovante || e.rascunho.titulo.isNotEmpty() || e.rascunho.valorTexto.isNotEmpty()) {
            mudarEtapa(EtapaLancar.CONFIRMAR)
            return false
        }
        return true
    }

    /**
     * O voltar do confirmar: com foto é "Refazer foto" (cancela a leitura e
     * volta à câmera); sem foto é "Cancelar". `true` = o Lançar fecha.
     */
    fun voltarDoConfirmar(): Boolean {
        if (!comFoto) return true
        cancelarLeitura()
        mudarEtapa(EtapaLancar.CAMERA)
        return false
    }

    // MARK: Comprovante

    /**
     * "Adicionar comprovante" / "Trocar comprovante" do Confirmar. Gasto novo
     * lê a foto (com o consentimento perguntado antes, em folha, se nunca
     * houve resposta); a edição não lê (trocaria o que já foi salvo). "Sem
     * foto" aqui não faz nada.
     */
    fun anexarPeloConfirmar(resultado: ResultadoComprovante) {
        if (resultado == ResultadoComprovante.SemFoto) return
        if (_estado.value.rascunho.salvando) return
        if (!_estado.value.editando && consentimento.leituraAutomatica == null) {
            aguardandoConsentimento = AnexoPendente.DoConfirmar(resultado)
            _estado.update { it.copy(perguntandoConsentimento = true) }
        } else {
            anexar(resultado)
        }
    }

    /**
     * A nota recebida pelo "Compartilhar", já lida do arquivo na entrada do
     * app. O caminho é o mesmo do [anexarPeloConfirmar]: sem resposta de
     * consentimento a folha pergunta antes, PDF não passa pela leitura e um
     * erro de abertura vira aviso no formulário.
     */
    fun receberNotaPronta(arquivo: NotaFiscal.Arquivo) {
        if (_estado.value.rascunho.salvando) return
        if (!_estado.value.editando && consentimento.leituraAutomatica == null) {
            aguardandoConsentimento = AnexoPendente.Pronta(arquivo)
            _estado.update { it.copy(perguntandoConsentimento = true) }
        } else {
            anexarPronto(arquivo)
        }
    }

    /** "Remover comprovante" (e o "Sem foto" da câmera). */
    fun removerComprovante() {
        if (_estado.value.rascunho.salvando) return
        abertura?.cancel()
        cancelarLeitura()
        _estado.update {
            it.copy(nota = null, preparandoNota = false, removerNotaSalva = it.notaSalva || it.removerNotaSalva)
        }
    }

    /** Para a leitura em andamento; o que ela já preencheu fica. */
    fun cancelarLeitura() {
        leitura?.cancel()
        leitura = null
        _estado.update { it.copy(lendo = false) }
    }

    // MARK: Salvar

    /**
     * "Salvar gasto" / "Salvar alterações". `iniciarSalvamento()` é síncrono,
     * antes da corrotina: o segundo toque já encontra `salvando` e não cria
     * dois gastos. A leitura em andamento é cancelada.
     */
    fun salvar() {
        val atual = _estado.value
        if (atual.preparandoNota) return
        // Outra moeda sem cotação nunca grava (nada de cotação vazia ou zero):
        // o `podeSalvar` já barra.
        val moeda = atual.rascunho.moedaDoGasto ?: return
        val pronto = atual.rascunho.iniciarSalvamento() ?: return
        cancelarLeitura()
        // A sugestão que ainda estiver a caminho não troca o que foi salvo.
        pararBuscaCotacao()
        mudarRascunho(pronto)
        val diaId = pronto.diaId ?: return
        val titulo = pronto.titulo.trim()
        val valor = pronto.valor
        val nota = atual.nota
        val removerSalva = atual.removerNotaSalva
        val emOutraMoeda = moeda as? MoedaDoGasto.Definir
        val marca = pronto.marcaQuemPagou
        viewModelScope.launch {
            try {
                val id = pronto.gastoId
                if (nota == null && !removerSalva) {
                    // Sem mudança de nota: o caminho da fase 4, sem trocar de thread.
                    if (id != null) {
                        repositorio.editarGasto(id, diaId, titulo, valor, pronto.categoria, moeda, quemPagou = marca)
                    } else {
                        repositorio.criarGasto(
                            diaId, titulo, valor, pronto.categoria,
                            moedaOriginal = emOutraMoeda?.moeda,
                            valorOriginal = emOutraMoeda?.valor,
                            cotacao = emOutraMoeda?.cotacao,
                            quemPagou = marca,
                        )
                    }
                } else {
                    // Codificar, cifrar e gravar a nota é pesado: fora da thread principal.
                    withContext(trabalho) {
                        val anexo = nota?.let { paraGravar(it) }
                        if (id != null) {
                            repositorio.editarGastoComComprovante(
                                id, diaId, titulo, valor, pronto.categoria, anexar = anexo, remover = removerSalva,
                                moeda = moeda,
                                quemPagou = marca,
                            )
                        } else {
                            repositorio.criarGasto(
                                diaId, titulo, valor, pronto.categoria, anexo,
                                moedaOriginal = emOutraMoeda?.moeda,
                                valorOriginal = emOutraMoeda?.valor,
                                cotacao = emOutraMoeda?.cotacao,
                                quemPagou = marca,
                            )
                        }
                    }
                }
            } catch (e: FalhaComprovante) {
                // A edição foi salva (com a moeda): a cotação já conta como usada.
                lembrarCotacao(emOutraMoeda)
                mudarRascunho(_estado.value.rascunho.copy(salvando = false, aviso = fraseDaFalha(e)))
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // O formulário fica aberto com o que foi digitado (e a nota); o aviso aparece nele.
                mudarRascunho(_estado.value.rascunho.copy(salvando = false, aviso = fraseDaFalha(e)))
                return@launch
            }
            lembrarCotacao(emOutraMoeda)
            limparSalvo()
            avisarSeForDeHoje(diaId)
            _estado.update { it.copy(rascunho = it.rascunho.copy(salvando = false), concluido = true) }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    /** Recomeça a coleta da viagem; antes de o formulário iniciar, a espera volta a ser a rodinha. */
    fun tentarLerDeNovo() {
        val id = cicloId ?: return
        val antesDeIniciar = !iniciado
        _estado.update { it.copy(carregando = antesDeIniciar, leituraFalhou = false, erro = null) }
        iniciarColetaViagem(id)
    }

    // MARK: Privado

    private fun iniciarColetaViagem(id: UUID) {
        coletaViagem?.cancel()
        coletaViagem = viewModelScope.launch {
            combine(repositorio.observarViagem(id), relogio.hoje) { viagem, hoje -> viagem to hoje }
                .capturarErroDeLeitura { publicarErroDeLeitura() }
                .collect { (viagem, hoje) -> aoMudarViagem(viagem, hoje) }
        }
    }

    /** Erro na coleta contínua: antes do formulário iniciar vira a tela de nova tentativa; depois, só avisa. */
    private fun publicarErroDeLeitura() {
        if (iniciado) {
            _estado.update { it.copy(leituraFalhou = false, erro = ERRO_LER_DADOS) }
        } else {
            _estado.update { it.copy(carregando = false, leituraFalhou = true, erro = ERRO_LER_DADOS) }
        }
    }

    private fun etapaInicial(): EtapaLancar {
        if (!comFoto) return EtapaLancar.CONFIRMAR
        salvo.get<String>(K_ETAPA)?.let { nome -> EtapaLancar.entries.firstOrNull { it.name == nome } }?.let { return it }
        return if (consentimento.leituraAutomatica == null) EtapaLancar.CONSENTIMENTO else EtapaLancar.CAMERA
    }

    private fun mudarEtapa(etapa: EtapaLancar) {
        salvo[K_ETAPA] = etapa.name
        _estado.update { it.copy(etapa = etapa) }
    }

    private fun anexar(resultado: ResultadoComprovante) {
        val ler = !_estado.value.editando
        when (resultado) {
            is ResultadoComprovante.Foto -> receberImagem(resultado.imagem, ler)
            is ResultadoComprovante.Arquivo -> receberArquivo(resultado.uri, ler)
            ResultadoComprovante.SemFoto -> Unit
        }
    }

    /** Anexa o que esperava a resposta do consentimento (lê só se a resposta foi "sim"). */
    private fun liberarAnexoAguardando() {
        val pendente = aguardandoConsentimento
        aguardandoConsentimento = null
        _estado.update { it.copy(perguntandoConsentimento = false) }
        when (pendente) {
            is AnexoPendente.DoConfirmar -> anexar(pendente.resultado)
            is AnexoPendente.Pronta -> anexarPronto(pendente.arquivo)
            null -> Unit
        }
    }

    /** Anexa o arquivo já lido pela entrada do "Compartilhar", cancelando qualquer abertura em andamento. */
    private fun anexarPronto(arquivo: NotaFiscal.Arquivo) {
        abertura?.cancel()
        anexarArquivoLido(arquivo, ler = !_estado.value.editando)
    }

    /** PDF, imagem ou erro depois que o conteúdo do arquivo já foi lido. */
    private fun anexarArquivoLido(arquivo: NotaFiscal.Arquivo, ler: Boolean) {
        _estado.update { it.copy(preparandoNota = false) }
        when (arquivo) {
            is NotaFiscal.Arquivo.Pdf -> {
                cancelarLeitura()
                _estado.update { it.copy(nota = NotaDoRascunho.Pdf(arquivo.bytes), removerNotaSalva = false) }
            }
            is NotaFiscal.Arquivo.Imagem -> receberImagem(arquivo.bitmap, ler)
            is NotaFiscal.Arquivo.Erro -> mudarRascunho(_estado.value.rascunho.copy(aviso = arquivo.frase))
        }
    }

    /** Anexa a foto (resolução original) e, se [ler] e houver consentimento, preenche os campos com a leitura. */
    private fun receberImagem(imagem: Bitmap, ler: Boolean) {
        abertura?.cancel()
        _estado.update {
            it.copy(
                nota = NotaDoRascunho.Foto(imagem, miniaturaDe(imagem)),
                preparandoNota = false,
                removerNotaSalva = false,
            )
        }
        if (ler && consentimento.leituraAutomatica == true) iniciarLeitura(imagem)
    }

    /** Imagem ou PDF escolhido em "Fotos" ou "Arquivos" (PDF não passa pela leitura). */
    private fun receberArquivo(uri: Uri, ler: Boolean) {
        abertura?.cancel()
        _estado.update { it.copy(preparandoNota = true) }
        abertura = viewModelScope.launch {
            val arquivo = try {
                abrirArquivo(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER)
            }
            anexarArquivoLido(arquivo, ler)
        }
    }

    private fun iniciarLeitura(imagem: Bitmap) {
        val ler = lerComprovante ?: return
        leitura?.cancel()
        mudarRascunho(_estado.value.rascunho.copy(aviso = null))
        _estado.update { it.copy(lendo = true) }
        leitura = viewModelScope.launch {
            val aviso = try {
                ler(imagem) { titulo, valor, categoria ->
                    // A leitura nunca escreve por cima do que a pessoa digitou (`camposEditados`).
                    if (isActive) {
                        val r = _estado.value.rascunho
                        if (!r.salvando) mudarRascunho(r.aplicarLeitura(titulo, valor, categoria))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LeituraComprovante.AVISO_SEM_LEITURA
            }
            if (!isActive) return@launch
            mudarRascunho(_estado.value.rascunho.copy(aviso = aviso))
            _estado.update { it.copy(lendo = false) }
        }
    }

    private fun paraGravar(nota: NotaDoRascunho): ComprovanteParaGravar = when (nota) {
        is NotaDoRascunho.Pdf -> ComprovanteParaGravar(nota.bytes, NotaFiscal.MIME_PDF)
        is NotaDoRascunho.Foto -> {
            val bytes = codificar(nota.imagem)
                ?: throw ErroDeComprovante.FalhaAoProteger(IllegalStateException("foto não codificou"))
            ComprovanteParaGravar(bytes, NotaFiscal.MIME_JPEG)
        }
    }

    /**
     * O aviso de diária (docs/open-finance-e-atalhos-android.md §3.2): só
     * quando o dia do gasto é hoje, com a viagem relida do repositório
     * **depois** da gravação. Falha aqui não desfaz nem esconde o salvamento.
     */
    private suspend fun avisarSeForDeHoje(diaId: UUID) {
        if (avisos == null && lembrete == null) return
        val id = cicloId ?: return
        try {
            val hoje = relogio.hoje.value
            val viagem = repositorio.observarViagem(id).first() ?: return
            if (viagem.dias.firstOrNull { it.id == diaId }?.data != hoje) return
            val trabalhoDosAvisos = avisos?.verificar(viagem, hoje)
            // O lembrete pede depois dos avisos (a mesma marca): o app nunca pergunta duas vezes.
            lembrete?.aoSalvarGasto(viagem, hoje, antes = trabalhoDosAvisos)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sem texto do gasto no log.
            Log.w(TAG, "aviso de diária: falhou (${e::class.simpleName})")
        }
    }

    private fun aoMudarViagem(viagem: Viagem?, hoje: LocalDate) {
        var rascunho = _estado.value.rascunho
        var naoEncontrado = false
        val idGasto = gastoId
        if (idGasto != null) {
            val achado = viagem?.dias.orEmpty()
                .firstNotNullOfOrNull { dia -> dia.gastos.firstOrNull { it.id == idGasto }?.let { it to dia } }
            if (achado == null) {
                // Apagado aqui, no sync ou em outro aparelho: o formulário não tem o que editar.
                naoEncontrado = viagem != null || iniciado
            } else if (!iniciado) {
                val (gasto, dia) = achado
                val doBanco = RascunhoGasto.editando(gasto, dia.data)
                // Processo morto: volta o que foi digitado, com os originais do banco.
                rascunho = if (salvo.contains(K_TITULO)) {
                    rascunho.copy(
                        gastoId = gasto.id,
                        valorOriginal = doBanco.valorOriginal,
                        dataOriginal = doBanco.dataOriginal,
                        moedaGuardada = doBanco.moedaGuardada,
                        // A marca de quando o formulário abriu; sem a chave (estado de versão anterior), a do banco.
                        quemPagouInicial = if (salvo.contains(K_QUEM_PAGOU_INICIAL)) {
                            QuemPagou.deValorServidor(salvo.get<String>(K_QUEM_PAGOU_INICIAL))
                        } else {
                            doBanco.quemPagouInicial
                        },
                        // Rascunho de antes do seletor: abre na marca gravada.
                        quemPagou = if (salvo.contains(K_QUEM_PAGOU)) rascunho.quemPagou else doBanco.quemPagou,
                    )
                } else {
                    doBanco
                }
                _estado.update { it.copy(notaSalva = gasto.comprovanteAnexado, notaSalvaPdf = gasto.comprovantePdf) }
                if (gasto.comprovanteAnexado && !gasto.comprovantePdf) {
                    carregarMiniaturaSalva(gasto.id, gasto.comprovanteUrl)
                }
                iniciado = true
            }
        } else if (!iniciado && viagem != null) {
            if (rascunho.diaId == null) {
                // "Lançar de novo" mira o dia de hoje; sem ele (rota aberta
                // fora de fluxo, ou a viagem trocou) o dia fica por escolher —
                // nunca cai no primeiro dia.
                val diaPadrao = if (copiarDe != null) {
                    diasValidos(viagem).firstOrNull { it.data == hoje }
                } else {
                    diaDeHoje(viagem, hoje)
                }
                rascunho = rascunho.copy(diaId = diaPadrao?.id)
            }
            // A moeda que vem marcada é a da viagem (padrão Real); o rascunho
            // que o processo morto deixou já tem a dele. "Lançar de novo" fica
            // com a moeda da cópia, não com a da viagem.
            if (!restaurado && !copiaAplicada) rascunho = rascunho.trocarMoeda(viagem.moeda)
            iniciado = true
        }
        if (rascunho != _estado.value.rascunho) guardar(rascunho)
        _estado.update {
            recalcular(
                it.copy(
                    hoje = hoje,
                    viagem = viagem,
                    rascunho = rascunho,
                    dias = diasValidos(viagem),
                    carregando = idGasto != null && !iniciado && !naoEncontrado,
                    leituraFalhou = false,
                    gastoNaoEncontrado = naoEncontrado,
                ),
            )
        }
        // Gasto novo em outra moeda: pede a sugestão (na edição a cotação guardada já está fixada).
        // Uma vez só, como o `.task` da tela do iOS: a viagem que muda depois não busca de novo.
        // "Lançar de novo" espera a cópia chegar: ela traz a moeda dela e `aplicarCopia` pede a sugestão.
        val esperandoCopia = copiarDe != null && !restaurado && !copiaIniciada
        if (iniciado && !pediuSugestaoInicial && !esperandoCopia) {
            pediuSugestaoInicial = true
            prepararCotacao()
        }
    }

    /** Guarda a cotação do gasto salvo como "última usada" da moeda: é a que a próxima busca usa quando o servidor não responde. */
    private fun lembrarCotacao(moeda: MoedaDoGasto.Definir?) {
        moeda ?: return
        GastoEmMoeda.gravarUltimaCotacao(moeda.cotacao, moeda.moeda, guardaCotacoes)
    }

    /**
     * Preenche o rascunho com o gasto de "Lançar de novo", lido uma vez só.
     * Se ele sumiu, o formulário segue vazio. O que a pessoa já digitou antes
     * da leitura chegar é preservado e continua marcado como editado.
     */
    private fun aplicarCopia(gasto: Gasto?) {
        if (copiaIniciada) return
        copiaIniciada = true
        val atual = _estado.value.rascunho
        if (atual.salvando) return
        copiaAplicada = gasto != null
        // "Quem pagou" não é copiado: fica o que a pessoa já escolheu (o padrão é "Não informado").
        var novo = (gasto?.let(RascunhoGasto::copiando) ?: RascunhoGasto())
            .copy(diaId = atual.diaId, quemPagou = atual.quemPagou)
        if (RascunhoGasto.Campo.TITULO in atual.camposEditados) novo = novo.copy(titulo = atual.titulo)
        if (RascunhoGasto.Campo.VALOR in atual.camposEditados) novo = novo.copy(valorTexto = atual.valorTexto)
        if (RascunhoGasto.Campo.CATEGORIA in atual.camposEditados) novo = novo.copy(categoria = atual.categoria)
        mudarRascunho(novo.copy(camposEditados = atual.camposEditados))
        // Em outra moeda a cópia traz moeda e valor original, mas não a cotação: busca a sugestão de hoje.
        // Em reais não há o que sugerir (precisaDeSugestao é falso) e a busca é só encerrada.
        pararBuscaCotacao()
        prepararCotacao()
    }

    /** Editar: a miniatura da nota do aparelho ou, sem nota local, a foto do servidor (falha = fica o ícone). */
    private fun carregarMiniaturaSalva(id: UUID, urlServidor: String?) {
        if (abrirNotaSalva == null && baixarMiniatura == null) return
        viewModelScope.launch {
            val miniatura = try {
                val imagem = abrirNotaSalva?.invoke(id)
                    ?: urlServidor?.let { baixarMiniatura?.invoke(it) }
                imagem?.let { miniaturaDe(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@launch
            _estado.update { it.copy(miniaturaSalva = miniatura) }
        }
    }

    private fun editar(mudar: (RascunhoGasto) -> RascunhoGasto) {
        val atual = _estado.value.rascunho
        if (atual.salvando) return
        mudarRascunho(mudar(atual))
    }

    private fun mudarRascunho(novo: RascunhoGasto) {
        guardar(novo)
        _estado.update { recalcular(it.copy(rascunho = novo)) }
    }

    /** Dia escolhido e faixa da diária a partir do rascunho e da viagem. */
    private fun recalcular(e: EstadoLancarGasto): EstadoLancarGasto {
        val dia = e.viagem?.dias?.firstOrNull { it.id == e.rascunho.diaId }
        return e.copy(diaEscolhido = dia, faixa = faixaDaDiaria(e.viagem, e.hoje, e.rascunho, dia?.data))
    }

    private fun guardar(r: RascunhoGasto) {
        salvo[K_TITULO] = r.titulo
        salvo[K_VALOR] = r.valorTexto
        salvo[K_CATEGORIA] = r.categoria.name
        salvo[K_DIA] = r.diaId?.toString()
        salvo[K_EDITADOS] = r.camposEditados.joinToString(",") { it.name }
        salvo[K_MOEDA] = r.moeda
        salvo[K_COTACAO] = r.cotacaoTexto
        salvo[K_COTACAO_FIXADA] = r.cotacaoFixada
        salvo[K_ORIGEM_COTACAO] = when (r.origemCotacao) {
            is RascunhoGasto.OrigemCotacao.BancoCentral -> ORIGEM_BANCO_CENTRAL
            RascunhoGasto.OrigemCotacao.UltimaUsada -> ORIGEM_ULTIMA_USADA
            RascunhoGasto.OrigemCotacao.Digitada -> ORIGEM_DIGITADA
            RascunhoGasto.OrigemCotacao.Guardada -> ORIGEM_GUARDADA
            null -> null
        }
        salvo[K_DATA_COTACAO] = (r.origemCotacao as? RascunhoGasto.OrigemCotacao.BancoCentral)?.data?.toString()
        // "" = "Não informado" (a chave presente separa da falta de escolha guardada).
        salvo[K_QUEM_PAGOU] = r.quemPagou?.valorServidor.orEmpty()
        salvo[K_QUEM_PAGOU_INICIAL] = r.quemPagouInicial?.valorServidor.orEmpty()
    }

    private fun limparSalvo() {
        for (k in listOf(
            K_TITULO, K_VALOR, K_CATEGORIA, K_DIA, K_EDITADOS, K_ETAPA,
            K_MOEDA, K_COTACAO, K_COTACAO_FIXADA, K_ORIGEM_COTACAO, K_DATA_COTACAO, K_QUEM_PAGOU,
            K_QUEM_PAGOU_INICIAL,
        )) {
            salvo.remove<Any>(k)
        }
    }

    /** O rascunho que o processo morto deixou; `null` se não há. */
    private fun restaurar(): RascunhoGasto? {
        val titulo = salvo.get<String>(K_TITULO) ?: return null
        return RascunhoGasto(
            titulo = titulo,
            valorTexto = salvo.get<String>(K_VALOR).orEmpty(),
            categoria = salvo.get<String>(K_CATEGORIA)
                ?.let { n -> Categoria.entries.firstOrNull { it.name == n } } ?: Categoria.ALIMENTACAO,
            diaId = uuid(salvo.get<String>(K_DIA)),
            gastoId = gastoId,
            camposEditados = salvo.get<String>(K_EDITADOS).orEmpty().split(",")
                .mapNotNull { n -> RascunhoGasto.Campo.entries.firstOrNull { it.name == n } }
                .toSet(),
            moeda = MoedaNaTela.codigoValido(salvo.get<String>(K_MOEDA)),
            cotacaoTexto = salvo.get<String>(K_COTACAO).orEmpty(),
            cotacaoFixada = salvo.get<Boolean>(K_COTACAO_FIXADA) == true,
            origemCotacao = when (salvo.get<String>(K_ORIGEM_COTACAO)) {
                ORIGEM_BANCO_CENTRAL ->
                    RascunhoGasto.OrigemCotacao.BancoCentral(lerDiaDaCotacao(salvo.get<String>(K_DATA_COTACAO)))
                ORIGEM_ULTIMA_USADA -> RascunhoGasto.OrigemCotacao.UltimaUsada
                ORIGEM_DIGITADA -> RascunhoGasto.OrigemCotacao.Digitada
                ORIGEM_GUARDADA -> RascunhoGasto.OrigemCotacao.Guardada
                else -> null
            },
            quemPagou = QuemPagou.deValorServidor(salvo.get<String>(K_QUEM_PAGOU)),
        )
    }

    companion object {
        /** Argumentos das rotas `lancar/{cicloId}?comFoto={comFoto}&copiarDe={copiarDe}` e `lancar/{cicloId}/{gastoId}`. */
        const val ARG_CICLO_ID = "cicloId"
        const val ARG_GASTO_ID = "gastoId"
        const val ARG_COM_FOTO = "comFoto"
        const val ARG_COPIAR_DE = "copiarDe"

        const val FALHA_AO_SALVAR = "Não foi possível salvar o gasto. Tente novamente."

        /** O maior lado da miniatura do Confirmar (52 × 68 dp; folga para telas densas). */
        const val LADO_MINIATURA = 320
        private const val TAG = "LancarGasto"

        private const val K_TITULO = "rascunho_titulo"
        private const val K_VALOR = "rascunho_valor"
        private const val K_CATEGORIA = "rascunho_categoria"
        private const val K_DIA = "rascunho_dia"
        private const val K_EDITADOS = "rascunho_editados"
        private const val K_ETAPA = "lancar_etapa"
        private const val K_MOEDA = "rascunho_moeda"
        private const val K_COTACAO = "rascunho_cotacao"
        private const val K_COTACAO_FIXADA = "rascunho_cotacao_fixada"
        private const val K_ORIGEM_COTACAO = "rascunho_origem_cotacao"
        private const val K_DATA_COTACAO = "rascunho_data_cotacao"
        private const val K_QUEM_PAGOU = "rascunho_quem_pagou"
        private const val K_QUEM_PAGOU_INICIAL = "rascunho_quem_pagou_inicial"

        private const val ORIGEM_BANCO_CENTRAL = "BANCO_CENTRAL"
        private const val ORIGEM_ULTIMA_USADA = "ULTIMA_USADA"
        private const val ORIGEM_DIGITADA = "DIGITADA"
        private const val ORIGEM_GUARDADA = "GUARDADA"

        private fun uuid(texto: String?): UUID? = texto?.let { runCatching { UUID.fromString(it) }.getOrNull() }

        /** A frase do aviso no formulário para cada falha ao salvar (§3 e §5.5). */
        internal fun fraseDaFalha(e: Exception): String = when (e) {
            is ErroSemEspaco -> e.message.orEmpty()
            is GastoApagado -> GastoApagado.MENSAGEM
            is DiaApagado -> DiaApagado.MENSAGEM
            is FalhaComprovante -> FalhaComprovante.MENSAGEM
            is ErroDeComprovante -> ErroDeComprovante.MENSAGEM_FALHA_AO_PROTEGER
            else -> FALHA_AO_SALVAR
        }

        /** Uma cópia pequena para a miniatura (a imagem inteira não vai para a tela). */
        internal fun miniaturaDe(imagem: Bitmap): Bitmap {
            val maiorLado = max(imagem.width, imagem.height)
            if (maiorLado <= LADO_MINIATURA) return imagem
            val escala = LADO_MINIATURA.toDouble() / maiorLado
            return runCatching {
                Bitmap.createScaledBitmap(
                    imagem,
                    max(1, (imagem.width * escala).roundToInt()),
                    max(1, (imagem.height * escala).roundToInt()),
                    true,
                )
            }.getOrDefault(imagem)
        }
    }
}
