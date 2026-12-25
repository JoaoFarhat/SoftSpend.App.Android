package br.com.softspend.app.viewmodels

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.MensagemDeErro
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.models.diasValidos
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.models.textoLancadoPor
import br.com.softspend.app.services.ErroSemEspaco
import br.com.softspend.app.services.GastoApagado
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.ResultadoLeitura
import br.com.softspend.app.services.ViagemDoDia
import br.com.softspend.app.services.fusoDoCelular
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * O que o bloco do topo do Detalhe desenha (docs/comprovante-android.md §8.4).
 * A foto e os bytes nunca vão para log nem para estado salvo.
 */
sealed interface EstadoNotaDetalhe {
    /** A nota local ainda está sendo lida (o gasto já chegou com `comprovanteAnexado`). */
    data object Carregando : EstadoNotaDetalhe

    /** A nota local abriu e virou imagem (`ResultadoLeitura.Aberta`). */
    class FotoLocal(val imagem: Bitmap) : EstadoNotaDetalhe {
        override fun toString() = "FotoLocal(***)"
    }

    /** A nota é PDF (local ou só no servidor): a caixa "PDF anexado", sem visualizador. */
    data object Pdf : EstadoNotaDetalhe

    /**
     * Só há foto no servidor (`comprovanteUrl`, enviada de outro aparelho ou já
     * subida): baixando, falhou ou pronta — como as fases do `AsyncImage` do iOS.
     */
    class FotoServidor(val url: String, val imagem: Bitmap? = null, val falhou: Boolean = false) : EstadoNotaDetalhe {
        override fun toString() = "FotoServidor(imagem=${imagem != null}, falhou=$falhou)"
    }

    /** A nota abre mas não decodifica como imagem e não há URL do servidor: o ícone de "doc com imagem". */
    data object SemImagem : EstadoNotaDetalhe

    /** `NaoAbre`: a nota guardada não abre neste aparelho — a saída é "Descartar nota". */
    data object Ilegivel : EstadoNotaDetalhe

    /** `Indisponivel`: a nota pode estar boa (Keystore ocupado) — sem "Descartar". */
    data object Indisponivel : EstadoNotaDetalhe

    /** O gasto não tem comprovante (remoção pendente já conta como sem). */
    data object SemComprovante : EstadoNotaDetalhe
}

/** O que a tela Detalhe do gasto desenha (§7.6 do telas-android.md e §8.4 do comprovante-android.md). */
data class EstadoDetalheGasto(
    /** O gasto vivo com o dia e a viagem; `null` = apagado ou inexistente ("Gasto não encontrado"). */
    val gasto: GastoComViagem? = null,
    /** Antes da primeira leitura do banco (não mostra "Gasto não encontrado" à toa). */
    val carregando: Boolean = true,
    /** A leitura contínua do banco quebrou; a tela troca o conteúdo pelo "Tentar de novo". */
    val leituraFalhou: Boolean = false,
    /** A nota/foto do bloco do topo (§8.4). */
    val nota: EstadoNotaDetalhe = EstadoNotaDetalhe.Carregando,
    /** O diálogo "Apagar este gasto?" está aberto. */
    val confirmandoApagar: Boolean = false,
    /** O diálogo "Descartar a nota?" está aberto. */
    val confirmandoDescarte: Boolean = false,
    val apagando: Boolean = false,
    /** Falha ao apagar, anexar, remover ou descartar: diálogo "Não deu certo" (o alerta próprio da tela no iOS). */
    val erro: MensagemDeErro? = null,
    /** Apagou: a tela volta. */
    val concluido: Boolean = false,
    /** Rota do formulário de "Lançar de novo"; consumida pela tela para navegar uma vez. */
    val rotaLancarDeNovo: String? = null,
    /** O id da conta logada: o "Lançado por você". */
    val meuId: String? = null,
) {
    /** "Lançado por Ana", "Lançado por você" ou `null` (viagem só do dono, gasto antigo). */
    val lancadoPor: String?
        get() = gasto?.let { textoLancadoPor(it.gasto, it.viagem, meuId) }
}

/**
 * O ViewModel do Detalhe do gasto (`DetalheGastoView.swift` do iOS). Observa o
 * gasto no Room: apagado no sync enquanto a tela está aberta vira "Gasto não
 * encontrado". A nota lida fica em cache enquanto `comprovanteAnexado`, o
 * ponteiro e a URL não mudam — menos a indisponibilidade passageira do
 * Keystore, que tenta de novo na emissão seguinte. A foto do servidor baixa
 * uma vez por URL e fica só em memória.
 */
class DetalheGastoViewModel(
    private val repositorio: Repositorio,
    salvo: SavedStateHandle,
    /** Abre a nota cifrada do gasto (`Repositorio.lerComprovante`, fora da thread principal). `null` = sem nota local. */
    private val lerNotaSalva: suspend (UUID) -> ResultadoLeitura? = { null },
    /** Abre o arquivo escolhido em "Fotos"/"Arquivos" (`NotaFiscal.abrir` pelo `ContentResolver`, fora da thread principal). */
    private val abrirArquivo: suspend (Uri) -> NotaFiscal.Arquivo = { NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER) },
    /** Decodifica bytes de imagem (`NotaFiscal.decodificar`); roda no [trabalho]. */
    private val decodificar: (ByteArray) -> Bitmap? = { NotaFiscal.decodificar(it) },
    /**
     * Baixa a foto do servidor pela URL com o cliente OkHttp comum, **sem**
     * autorização (o `AsyncImage` do iOS também não manda token). `null` = falhou.
     */
    private val baixarFoto: suspend (String) -> ByteArray? = { null },
    /** Codifica a foto em JPEG (≤ 9 MB) na hora de anexar. */
    private val codificar: (Bitmap) -> ByteArray? = { NotaFiscal.codificar(it) },
    /** Onde roda o que é pesado (decodificar, codificar, cifrar e gravar a nota). */
    private val trabalho: CoroutineDispatcher = Dispatchers.Default,
    /** O "hoje" e o fuso do celular, para achar a viagem do relançamento. */
    private val relogio: RelogioDoDia = RelogioDoDia(fuso = ::fusoDoCelular),
    /** O id da conta logada (`AuthService.usuarioAtual?.id`), para o "Lançado por você". */
    private val usuarioId: suspend () -> String? = { null },
) : ViewModel() {

    private val gastoId: UUID? = salvo.get<String>(ARG_GASTO_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private data class ChaveDaNota(
        val gastoId: UUID,
        val anexado: Boolean,
        val ponteiro: ComprovanteCifrado?,
        val url: String?,
    )

    private sealed interface NotaLocalLida {
        data object Ilegivel : NotaLocalLida
        data object Indisponivel : NotaLocalLida
        data object Pdf : NotaLocalLida
        class Foto(val imagem: Bitmap) : NotaLocalLida
        data object SemImagem : NotaLocalLida
    }

    private data class NotaEmCache(val chave: ChaveDaNota, val nota: NotaLocalLida)

    /** A última nota definitiva lida; emissões que só mudam o sync não decifram de novo. */
    private var notaLida: NotaEmCache? = null

    /**
     * A chave da última tentativa, inclusive quando o Keystore estava indisponível:
     * a tentativa seguinte não esconde a explicação da tela atrás de um "carregando".
     */
    private var chaveDaUltimaTentativa: ChaveDaNota? = null

    /** A foto do servidor já baixada — o "cache só em memória" (§8.4). */
    private var urlBaixada: String? = null
    private var imagemBaixada: Bitmap? = null
    private var urlFalhou: String? = null
    private var download: Job? = null
    private var urlEmDownload: String? = null

    /** Um "Lançar de novo" em andamento: o segundo toque não navega de novo. */
    private var lancandoDeNovo = false

    /** A coleta do gasto em andamento: recomeçada pelo "Tentar de novo". */
    private var coletaGasto: Job? = null

    private val _estado = MutableStateFlow(EstadoDetalheGasto(carregando = gastoId != null))
    val estado: StateFlow<EstadoDetalheGasto> = _estado.asStateFlow()

    init {
        viewModelScope.launch {
            val meu = usuarioId()
            _estado.update { it.copy(meuId = meu) }
        }
        val id = gastoId
        if (id != null) iniciarColetaGasto(id)
    }

    /** Depois de uma falha de leitura do banco, abandona a coleta antiga e tenta de novo. */
    fun tentarLerDeNovo() {
        val id = gastoId ?: return
        iniciarColetaGasto(id)
    }

    /**
     * A coleta contínua fica num [Job]: quando o fluxo do Room quebra, ele
     * termina; o "Tentar de novo" cancela o que sobrou e cria outra coleta.
     */
    private fun iniciarColetaGasto(id: UUID) {
        coletaGasto?.cancel()
        _estado.update { it.copy(leituraFalhou = false) }
        coletaGasto = viewModelScope.launch {
            repositorio.observarGasto(id)
                .capturarErroDeLeitura {
                    _estado.update {
                        it.copy(carregando = false, leituraFalhou = true, erro = ERRO_LER_DADOS)
                    }
                }
                .collect { atual ->
                    val (nota, urlPendente) = if (atual == null) {
                        limparNotaLida()
                        EstadoNotaDetalhe.Carregando to null
                    } else {
                        if (trocouAChaveDaNota(atual.gasto)) {
                            _estado.update { it.copy(gasto = atual, carregando = false, nota = EstadoNotaDetalhe.Carregando) }
                        }
                        notaPara(atual.gasto)
                    }
                    _estado.update { it.copy(gasto = atual, carregando = false, nota = nota) }
                    urlPendente?.let(::iniciarDownload)
                }
        }
    }

    // MARK: Nota (§8.4)

    /**
     * O estado da nota para a emissão atual; devolve junto a URL para baixar,
     * se a foto do servidor ainda não está na memória.
     */
    private suspend fun notaPara(gasto: Gasto): Pair<EstadoNotaDetalhe, String?> {
        if (!gasto.comprovanteAnexado) {
            limparNotaLida()
            return EstadoNotaDetalhe.SemComprovante to null
        }
        return when (val local = notaLocalPara(gasto)) {
            NotaLocalLida.Ilegivel -> EstadoNotaDetalhe.Ilegivel to null
            NotaLocalLida.Indisponivel -> EstadoNotaDetalhe.Indisponivel to null
            NotaLocalLida.Pdf -> EstadoNotaDetalhe.Pdf to null
            is NotaLocalLida.Foto -> EstadoNotaDetalhe.FotoLocal(local.imagem) to null
            NotaLocalLida.SemImagem -> {
                val url = gasto.comprovanteUrl
                if (url == null) EstadoNotaDetalhe.SemImagem to null else fotoServidor(url)
            }
        }
    }

    /**
     * Lê e decodifica os resultados definitivos uma vez por gasto/ponteiro/URL.
     * `Indisponivel` não entra no cache: a emissão seguinte tenta abrir de novo.
     */
    private suspend fun notaLocalPara(gasto: Gasto): NotaLocalLida {
        val chave = chaveDaNota(gasto)
        notaLida?.takeIf { it.chave == chave }?.let { return it.nota }
        notaLida = null
        val leitura = lerNotaSalva(gasto.id)
        val nota = when (leitura) {
            is ResultadoLeitura.NaoAbre -> NotaLocalLida.Ilegivel
            is ResultadoLeitura.Indisponivel -> NotaLocalLida.Indisponivel
            else -> {
                if (gasto.comprovantePdf) {
                    NotaLocalLida.Pdf
                } else {
                    val imagem = (leitura as? ResultadoLeitura.Aberta)?.let {
                        withContext(trabalho) { decodificar(it.bytes) }
                    }
                    if (imagem != null) NotaLocalLida.Foto(imagem) else NotaLocalLida.SemImagem
                }
            }
        }
        chaveDaUltimaTentativa = chave
        if (nota != NotaLocalLida.Indisponivel) notaLida = NotaEmCache(chave, nota)
        return nota
    }

    private fun trocouAChaveDaNota(gasto: Gasto): Boolean =
        gasto.comprovanteAnexado && chaveDaUltimaTentativa != chaveDaNota(gasto)

    private fun chaveDaNota(gasto: Gasto) = ChaveDaNota(
        gastoId = gasto.id,
        anexado = gasto.comprovanteAnexado,
        ponteiro = gasto.ponteiroDoComprovante,
        url = gasto.comprovanteUrl,
    )

    private fun limparNotaLida() {
        notaLida = null
        chaveDaUltimaTentativa = null
    }

    private fun fotoServidor(url: String): Pair<EstadoNotaDetalhe, String?> = when {
        url == urlBaixada && imagemBaixada != null -> EstadoNotaDetalhe.FotoServidor(url, imagem = imagemBaixada) to null
        url == urlFalhou -> EstadoNotaDetalhe.FotoServidor(url, falhou = true) to null
        else -> EstadoNotaDetalhe.FotoServidor(url) to url
    }

    private fun iniciarDownload(url: String) {
        if (download?.isActive == true && urlEmDownload == url) return
        download?.cancel()
        urlEmDownload = url
        download = viewModelScope.launch {
            val imagem = try {
                baixarFoto(url)?.let { bytes -> withContext(trabalho) { decodificar(bytes) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (imagem != null) {
                urlBaixada = url
                imagemBaixada = imagem
            } else {
                urlFalhou = url
            }
            _estado.update { e ->
                val n = e.nota
                if (n is EstadoNotaDetalhe.FotoServidor && n.url == url && n.imagem == null && !n.falhou) {
                    e.copy(nota = EstadoNotaDetalhe.FotoServidor(url, imagem = imagem, falhou = imagem == null))
                } else {
                    e
                }
            }
        }
    }

    // MARK: Anexar / trocar / remover (o `anexar` do iOS: só codifica e guarda — não lê por IA)

    /**
     * O que os seletores devolveram ("Adicionar comprovante" ou "Trocar
     * comprovante" — a troca é o mesmo anexo: o repositório substitui a nota).
     */
    fun receberComprovante(resultado: ResultadoComprovante) {
        val id = gastoId ?: return
        viewModelScope.launch {
            val frase = tentarAnexar(id, resultado)
            if (frase != null) _estado.update { it.copy(erro = MensagemDeErro(titulo = "Não deu certo", mensagem = frase)) }
        }
    }

    private suspend fun tentarAnexar(id: UUID, resultado: ResultadoComprovante): String? {
        val (bytes, mime) = when (resultado) {
            is ResultadoComprovante.Foto ->
                (withContext(trabalho) { codificar(resultado.imagem) } ?: return ERRO_LER_IMAGEM) to NotaFiscal.MIME_JPEG
            is ResultadoComprovante.Arquivo -> when (val arquivo = abrirSeguro(resultado.uri)) {
                is NotaFiscal.Arquivo.Erro -> return arquivo.frase
                is NotaFiscal.Arquivo.Pdf -> arquivo.bytes to NotaFiscal.MIME_PDF
                is NotaFiscal.Arquivo.Imagem ->
                    (withContext(trabalho) { codificar(arquivo.bitmap) } ?: return ERRO_LER_IMAGEM) to NotaFiscal.MIME_JPEG
            }
            ResultadoComprovante.SemFoto -> return null
        }
        return try {
            withContext(trabalho) { repositorio.anexarComprovante(id, bytes, mime) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ErroSemEspaco) {
            // O ErroSemEspaco já traz a frase exata do motivo (o `localizedDescription` do iOS).
            e.message.orEmpty()
        } catch (e: GastoApagado) {
            GastoApagado.MENSAGEM
        } catch (e: Exception) {
            ERRO_AO_ANEXAR
        }
    }

    private suspend fun abrirSeguro(uri: Uri): NotaFiscal.Arquivo = try {
        abrirArquivo(uri)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER)
    }

    /** "Remover comprovante" do diálogo "Comprovante" (sem confirmação, como no Confirmar). */
    fun removerComprovante() {
        remover(ERRO_AO_REMOVER)
    }

    /** "Descartar nota" (nota que não abre): pede confirmação antes. */
    fun pedirDescarte() {
        if (_estado.value.gasto == null) return
        _estado.update { it.copy(confirmandoDescarte = true) }
    }

    fun cancelarDescarte() {
        _estado.update { it.copy(confirmandoDescarte = false) }
    }

    /**
     * "Descartar nota" do diálogo: a mesma remoção do comprovante — limpa os
     * bytes que não abrem e marca a remoção para subir (o DELETE do servidor
     * vale mesmo quando a nota nunca chegou lá: o 404 é tratado como removido).
     */
    fun confirmarDescarte() {
        _estado.update { it.copy(confirmandoDescarte = false) }
        remover(ERRO_AO_DESCARTAR)
    }

    private fun remover(frase: String) {
        val id = gastoId ?: return
        viewModelScope.launch {
            val erro = try {
                withContext(trabalho) { repositorio.removerComprovante(id) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: GastoApagado) {
                MensagemDeErro(titulo = "Não deu certo", mensagem = GastoApagado.MENSAGEM)
            } catch (e: Exception) {
                MensagemDeErro(titulo = "Não deu certo", mensagem = frase)
            }
            if (erro != null) _estado.update { it.copy(erro = erro) }
        }
    }

    // MARK: Lançar de novo

    /**
     * "Lançar de novo": abre o formulário de gasto novo copiando este. Se a
     * viagem dele tem o dia de hoje, o destino é ela; senão vale a viagem que
     * contém hoje (`ViagemDoDia`, com a escolha de sobreposição já dela). Sem
     * viagem para hoje, nada navega e a tela mostra a frase no diálogo.
     */
    fun lancarDeNovo() {
        val item = _estado.value.gasto ?: return
        if (lancandoDeNovo) return
        lancandoDeNovo = true
        viewModelScope.launch {
            val destino = try {
                destinoDeCopia(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lancandoDeNovo = false
                _estado.update { it.copy(erro = ERRO_LER_VIAGENS) }
                return@launch
            }
            lancandoDeNovo = false
            if (destino == null) {
                _estado.update { it.copy(erro = ERRO_SEM_VIAGEM_HOJE) }
            } else {
                val rota = "lancar/${destino.viagem.id}?comFoto=false&copiarDe=${item.gasto.id}"
                _estado.update { it.copy(rotaLancarDeNovo = rota) }
            }
        }
    }

    private suspend fun destinoDeCopia(item: GastoComViagem): ViagemDoDia.Destino? {
        val hoje = relogio.hoje.value
        diasValidos(item.viagem).firstOrNull { it.data == hoje }?.let { return ViagemDoDia.Destino(item.viagem, it) }
        return repositorio.destinoNoDia(hoje, relogio.fusoAgora())
    }

    /** A tela já navegou para a rota desta emissão: limpa para não navegar de novo na recomposição. */
    fun lancarDeNovoNavegado() {
        _estado.update { it.copy(rotaLancarDeNovo = null) }
    }

    // MARK: Gasto que parou de enviar (P4, docs/tratamento-erros-rede.md §6)

    /**
     * "Tentar de novo" da linha "Envio" do gasto parado: volta à fila e pede o
     * envio forçado. Sem frase nova: uma falha da gravação aparece pelo caminho
     * de erro do detalhe, e o botão continua lá.
     */
    fun tentarEnviarDeNovo() {
        val id = gastoId ?: return
        viewModelScope.launch {
            try {
                repositorio.tentarDeNovoGasto(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(erro = e.paraErro()) }
            }
        }
    }

    // MARK: Apagar gasto

    /** "Apagar gasto": pede confirmação antes. */
    fun pedirApagar() {
        if (_estado.value.apagando || _estado.value.gasto == null) return
        _estado.update { it.copy(confirmandoApagar = true) }
    }

    fun cancelarApagar() {
        _estado.update { it.copy(confirmandoApagar = false) }
    }

    /** "Apagar gasto" do diálogo. `apagando` liga antes da corrotina (o segundo toque não faz nada). */
    fun confirmarApagar() {
        val id = gastoId ?: return
        if (_estado.value.apagando) return
        _estado.update { it.copy(confirmandoApagar = false, apagando = true) }
        viewModelScope.launch {
            try {
                repositorio.apagarGasto(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _estado.update { it.copy(apagando = false, erro = ERRO_AO_APAGAR) }
                return@launch
            }
            _estado.update { it.copy(apagando = false, concluido = true) }
        }
    }

    fun erroLido() {
        _estado.update { it.copy(erro = null) }
    }

    companion object {
        /** Argumento da rota `gasto/{gastoId}`. */
        const val ARG_GASTO_ID = "gastoId"

        val ERRO_AO_APAGAR = MensagemDeErro(
            titulo = "Não deu certo",
            mensagem = "Não foi possível apagar o gasto. Tente novamente.",
        )

        val ERRO_SEM_VIAGEM_HOJE = MensagemDeErro(
            titulo = "Não deu certo",
            mensagem = "Hoje não está em nenhuma viagem. Crie a viagem para lançar este gasto de novo.",
        )

        val ERRO_LER_VIAGENS = MensagemDeErro(
            titulo = "Não deu certo",
            mensagem = "Não foi possível ler suas viagens agora. Tente de novo.",
        )

        const val ERRO_LER_IMAGEM = "Não foi possível ler a imagem do comprovante."
        const val ERRO_AO_ANEXAR = "Não foi possível anexar o comprovante. Tente novamente."
        const val ERRO_AO_DESCARTAR = "Não foi possível descartar a nota. Tente novamente."
        const val ERRO_AO_REMOVER = "Não foi possível remover o comprovante. Tente novamente."
    }
}
