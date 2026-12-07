package br.com.softspend.app.services

import br.com.softspend.app.models.GastosDia
import java.time.Instant
import java.util.UUID

/**
 * O passo `syncComprovantes` do motor de envio (docs/sync-android.md §4.8).
 * A fase 3 só deixa o encaixe, na ordem certa (depois dos gastos, antes das
 * exclusões), com [NADA_A_ENVIAR]; a fase 5 implementa com o
 * `ComprovanteCrypto` e as regras do `sincronizarComprovante` do iOS:
 *
 * 1. nota que abre → upload;
 * 2. remoção pendente → `DELETE` (não precisa da chave; vem antes dos ramos de "não abre");
 * 3. bytes que a chave atual não abre → [SyncEngine.ERRO_NOTA_NAO_ABRE] + backoff, bytes ficam;
 * 4. só limpa o comprovante local se ele ainda é o que foi enviado (anexo novo
 *    durante o upload fica para a próxima passada).
 *
 * Sem o ramo "chave indisponível" do iOS: no Android a chave não depende da
 * tela destravada.
 */
interface EnvioDeComprovante {

    /**
     * Envia ou apaga o comprovante de [gasto] (que já tem [backendId] e tem
     * bytes cifrados ou remoção pendente). [foto] é o gasto como estava antes
     * da chamada. Erro da API sobe: o motor trata a troca de conta, o 429 por
     * minuto e a falha com backoff.
     */
    suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento)

    companion object {
        /** Fase 3: nada a enviar. O gasto com nota guardada segue pendente até a fase 5. */
        val NADA_A_ENVIAR: EnvioDeComprovante = object : EnvioDeComprovante {
            override suspend fun sincronizar(gasto: GastosDia, backendId: Long, foto: FotoGasto, envio: EnvioEmAndamento) = Unit
        }
    }
}

/** O que o motor oferece ao [EnvioDeComprovante] durante um `sync`. */
interface EnvioEmAndamento {
    /** O "agora" deste `sync`. */
    val agora: Instant

    /** O logado ainda é o dono do `sync`? Chamar antes e depois de cada chamada à API (§4.7). */
    suspend fun mesmoUsuario(): Boolean

    /** Relê o gasto [id] numa transação nova e grava o que [alterar] devolver (`null`: nada a gravar). */
    suspend fun gravarGasto(id: UUID, etapa: String, alterar: suspend (GastosDia) -> GastosDia?)

    /**
     * `concluirGasto`: mudou → "mudou durante o envio"; senão, sem comprovante a
     * mexer → sucesso; com nota a enviar ou a apagar → `pending`, sem erro,
     * tentativa nem backoff (§4.10 item 2).
     */
    fun concluirGasto(atual: GastosDia, mudou: Boolean): GastosDia

    /** `marcarFalha` com o texto [erro] (por exemplo [SyncEngine.ERRO_NOTA_NAO_ABRE]). */
    fun marcarFalha(atual: GastosDia, erro: String): GastosDia
}
