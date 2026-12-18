package br.com.softspend.app.services

import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.network.SyncApi
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * O passo `syncComprovantes` do motor de envio (docs/sync-android.md §4.8 e
 * docs/comprovante-android.md §6). O motor é o dono das passadas, do backoff,
 * da troca de conta e do 429; quem implementa só decide o que fazer com a nota
 * de um gasto. Em produção é o [EnvioDeComprovanteDoAparelho].
 */
interface EnvioDeComprovante {

    /**
     * Envia ou apaga o comprovante de [gasto] (que já tem [backendId] e tem
     * nota guardada ou remoção pendente). [foto] é o gasto como estava antes
     * da chamada. Erro da API sobe: o motor trata a troca de conta, o 429 por
     * minuto e a falha com backoff.
     *
     * Devolve `true` quando uma requisição foi feita ao servidor. A nota que
     * não abre localmente devolve `false`: sem requisição, o sucesso local não
     * pode zerar o freio de servidor fora.
     */
    suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean

    companion object {
        /** Nada a enviar (testes do motor que não olham a nota). O gasto com nota guardada segue pendente. */
        val NADA_A_ENVIAR: EnvioDeComprovante = object : EnvioDeComprovante {
            override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento) = false
        }
    }
}

/** O que o motor oferece ao [EnvioDeComprovante] durante um `sync`. */
interface EnvioEmAndamento {
    /** O "agora" deste `sync`. */
    val agora: Instant

    /** O dono deste `sync` (a pasta das notas é por usuário). */
    val userId: String

    /** O logado ainda é o dono do `sync`? Chamar antes e depois de cada chamada à API (§4.7). */
    suspend fun mesmoUsuario(): Boolean

    /**
     * Relê o gasto [id] numa transação nova e grava o que [alterar] devolver
     * (`null`: nada a gravar). Devolve `false` se a transação falhou (nada
     * foi gravado) ou o gasto não existe mais.
     */
    suspend fun gravarGasto(id: UUID, etapa: String, alterar: suspend (GastosDia) -> GastosDia?): Boolean

    /**
     * `concluirGasto`: mudou → "mudou durante o envio"; senão, sem comprovante a
     * mexer → sucesso; com nota a enviar ou a apagar → `pending`, sem erro,
     * tentativa nem backoff (§4.10 item 2).
     */
    fun concluirGasto(atual: GastosDia, mudou: Boolean): GastosDia

    /** `marcarFalha` com o texto [erro] (por exemplo [SyncEngine.ERRO_NOTA_NAO_ABRE]). */
    fun marcarFalha(atual: GastosDia, erro: String): GastosDia
}

/**
 * A nota não abriu agora porque o Keystore não respondeu (não é "não abre"):
 * o motor espera 60 s (`EstadoSync.aguardandoLimite`: `pending`, sem erro e
 * sem contar tentativa) e segue a rodada; os bytes ficam. Igual ao
 * `aguardandoDesbloqueio` do iPhone (docs/tratamento-erros-rede.md §9.2 item 2).
 * A [MENSAGEM] não vai para o `syncError`.
 */
class NotaIndisponivelAgora(causa: Throwable) : Exception(MENSAGEM, causa) {
    companion object {
        const val MENSAGEM = "A nota não está disponível agora. Tente de novo em instantes."
    }
}

/**
 * O envio de verdade da nota (o `sincronizarComprovante` do iOS, sem o ramo
 * da chave trancada; docs/comprovante-android.md §6). A ordem dos ramos importa:
 *
 * 1. **a nota abre**: `POST` → relê o gasto, grava a `comprovanteUrl` e só
 *    limpa o ponteiro (e apaga o arquivo, depois de gravar) se ele ainda é o
 *    da foto — anexo novo durante o upload fica para a próxima passada;
 * 2. **remoção pendente**: `DELETE` (404 da API conta como removido). Não
 *    precisa da chave e vem antes dos ramos de "não abre";
 * 3. **não abre**: `ERRO_NOTA_NAO_ABRE` com backoff; os bytes ficam e a tela
 *    oferece "Descartar nota";
 * 4. **indisponível** (Keystore ocupado): lança [NotaIndisponivelAgora]; o
 *    motor espera 60 s sem contar tentativa e sem erro, e a rodada segue. Bytes ficam.
 */
class EnvioDeComprovanteDoAparelho(
    private val api: SyncApi,
    private val notas: NotasCifradas,
) : EnvioDeComprovante {

    override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean {
        val ponteiro = gasto.comprovanteDataCriptografado
        // Só abre a nota se há nota: a remoção pendente nunca toca a chave.
        val leitura = ponteiro?.let { notas.ler(envio.userId, it) }

        return when {
            leitura is ResultadoLeitura.Aberta -> enviar(gasto, backendId, foto, leitura.bytes, envio)
            gasto.comprovanteParaRemover -> remover(gasto, backendId, foto, envio)
            leitura is ResultadoLeitura.NaoAbre -> {
                envio.gravarGasto(gasto.id, "syncComprovantes-nao-abre") { atual ->
                    if (FotoGasto(atual) != foto) {
                        envio.concluirGasto(atual, mudou = true)
                    } else {
                        envio.marcarFalha(atual, SyncEngine.ERRO_NOTA_NAO_ABRE)
                    }
                }
                false
            }
            leitura is ResultadoLeitura.Indisponivel -> throw NotaIndisponivelAgora(leitura.causa)
            // Sem nota e sem remoção: a consulta do motor não traz esse gasto.
            else -> false
        }
    }

    private suspend fun enviar(gasto: GastosDia, backendId: Long, foto: FotoGasto, bytes: ByteArray, envio: EnvioEmAndamento): Boolean {
        if (!envio.mesmoUsuario()) return false
        val resposta = api.uploadComprovante(backendId, bytes, gasto.comprovanteMime)
        // Erro do upload sobe: o motor confere o usuário e marca a falha.
        if (!envio.mesmoUsuario()) return true
        var enviado: ComprovanteCifrado? = null
        val gravou = envio.gravarGasto(gasto.id, "syncComprovantes-upload") { atual ->
            enviado = null
            val mudou = FotoGasto(atual) != foto
            var novo = atual.copy(comprovanteUrl = resposta.comprovanteUrl)
            if (atual.comprovanteDataCriptografado == foto.comprovanteDataCriptografado) {
                // O arquivo enviado substituiu o anterior no servidor.
                novo = novo.copy(comprovanteDataCriptografado = null, comprovanteParaRemover = false)
                enviado = foto.comprovanteDataCriptografado
            }
            envio.concluirGasto(novo, mudou)
        }
        // O arquivo só sai depois de a linha estar gravada sem o ponteiro.
        if (gravou) enviado?.let { notas.apagar(envio.userId, it) }
        return true
    }

    private suspend fun remover(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento): Boolean {
        if (!envio.mesmoUsuario()) return false
        try {
            api.deleteComprovante(backendId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 404 com `request_id`: a nota já não está lá. 404 sem `request_id` é falha comum.
            if (PoliticaDeReenvio.classificar(e) != ClasseDoErro.NaoEncontrado) throw e
        }
        // O 404 engolido também passa por aqui: com outra conta logada, ele não prova nada.
        if (!envio.mesmoUsuario()) return true
        envio.gravarGasto(gasto.id, "syncComprovantes-delete") { atual ->
            val mudou = FotoGasto(atual) != foto
            // Um anexo novo feito durante o DELETE continua no ponteiro e sobe depois.
            envio.concluirGasto(atual.copy(comprovanteUrl = null, comprovanteParaRemover = false), mudou)
        }
        return true
    }
}
