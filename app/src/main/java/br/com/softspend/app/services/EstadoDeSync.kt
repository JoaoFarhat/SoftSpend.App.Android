package br.com.softspend.app.services

import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SyncStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.Objects
import java.util.UUID

// O que o motor de envio grava em cada item (o protocolo `Syncavel` do iOS e
// os `marcar*` do `SyncActor`) e as "fotos" do que foi enviado (T2,
// docs/sync-android.md §4.2 e §4.4). As entidades são imutáveis: cada marca
// devolve o [EstadoSync] novo, que a releitura dentro da transação aplica.

/** As quatro colunas de sync de viagem, dia e gasto. */
data class EstadoSync(
    val syncStatusRaw: String,
    val syncError: String?,
    val tentativas: Int,
    val proximaTentativaEm: Instant?,
) {
    val syncStatus: SyncStatus get() = SyncStatus.deValor(syncStatusRaw) ?: SyncStatus.PENDING

    /**
     * P4 (docs/tratamento-erros-rede.md §6): o gasto parou de ser tentado
     * depois de 3 erros de conteúdo. O `proximaTentativaEm` dele é `null`
     * (que quer dizer "tentar já"), então o motor o filtra fora de todas as
     * etapas, inclusive com `forcar`. Só "Tentar de novo", editar, trocar ou
     * remover a nota, ou apagar o tiram daqui.
     */
    val parou: Boolean
        get() = syncStatus == SyncStatus.FAILED && syncError == SyncEngine.ERRO_PAROU_DE_ENVIAR

    /**
     * T7 (§4.6): um item **sem `backendId`** pode já existir no servidor — o
     * POST foi processado e a resposta se perdeu. Sinal disso: já houve
     * tentativa, falha ou erro registrado. Ficam de fora os dois marcadores em
     * que o servidor sabidamente não tem o item: "apagado em outro aparelho"
     * (o pai não existe lá) e "assinatura necessária" (o 403 só vem quando o
     * `client_id` não existe), mesmo com `tentativas > 0`.
     */
    val podeTerSidoCriadoNoServidor: Boolean
        get() {
            if (syncError == SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO) return false
            if (syncError == SyncEngine.ERRO_ASSINATURA_NECESSARIA) return false
            return tentativas > 0 || syncStatus == SyncStatus.FAILED || syncError != null
        }

    companion object {
        /** Espera fixa do 429 por minuto e da nota indisponível agora. */
        val ESPERA_LIMITE: Duration = PoliticaDeReenvio.ESPERA_SEM_FALHA

        /** `marcarSucesso`: chegou e nada mudou. */
        fun sucesso() = EstadoSync(SyncStatus.SYNCED.valor, null, 0, null)

        /** O envio deu certo, mas o usuário mudou o item no meio: `pending`, sem tentativa nem backoff. */
        fun mudouDuranteEnvio() = EstadoSync(SyncStatus.PENDING.valor, null, 0, null)

        /** O gasto subiu, mas a nota guardada ainda não (§4.10 item 2): `pending`, sem erro, tentativa nem backoff. */
        fun aguardandoComprovante() = EstadoSync(SyncStatus.PENDING.valor, null, 0, null)

        /**
         * `marcarFalha`: conta a tentativa e agenda o backoff a partir de [agora].
         * Com [erroDeConteudo] (só gastos, [PoliticaDeReenvio.ehErroDeConteudo])
         * e a contagem nova em [PoliticaDeReenvio.FALHAS_ATE_PARAR] ou mais, o
         * item para: [SyncEngine.ERRO_PAROU_DE_ENVIAR], sem prazo ([parou]).
         */
        fun falha(
            atual: EstadoSync,
            erro: String,
            agora: Instant,
            sorteio: () -> Double,
            erroDeConteudo: Boolean = false,
        ): EstadoSync {
            val tentativas = atual.tentativas + 1
            if (erroDeConteudo && tentativas >= PoliticaDeReenvio.FALHAS_ATE_PARAR) {
                return EstadoSync(SyncStatus.FAILED.valor, SyncEngine.ERRO_PAROU_DE_ENVIAR, tentativas, null)
            }
            return EstadoSync(SyncStatus.FAILED.valor, erro, tentativas, agora.plus(backoff(tentativas, sorteio)))
        }

        /** "Tentar de novo" de um gasto parado: `pending`, sem erro, sem tentativa e sem prazo. */
        fun tentarDeNovo() = EstadoSync(SyncStatus.PENDING.valor, null, 0, null)

        /**
         * 429 por minuto ou nota indisponível agora (Keystore ocupado): não é
         * falha. `pending`, sem erro na tela, sem contar tentativa, de novo em
         * 60 s a partir de [agora] (o início do `sync`).
         */
        fun aguardandoLimite(atual: EstadoSync, agora: Instant) =
            EstadoSync(SyncStatus.PENDING.valor, null, atual.tentativas, agora.plus(ESPERA_LIMITE))

        /** 403 `subscription_required` no POST da viagem: espera a compra, sem backoff e sem contar tentativa. */
        fun aguardandoAssinatura(atual: EstadoSync) =
            EstadoSync(SyncStatus.PENDING.valor, SyncEngine.ERRO_ASSINATURA_NECESSARIA, atual.tentativas, null)

        /** A espera da falha nº [tentativas] ([PoliticaDeReenvio.espera]), com o [sorteio] de 0 a 0,2. */
        fun backoff(tentativas: Int, sorteio: () -> Double): Duration =
            PoliticaDeReenvio.espera(tentativas, sorteio())
    }
}

val CicloSoftex.estadoSync: EstadoSync get() = EstadoSync(syncStatusRaw, syncError, tentativas, proximaTentativaEm)
val DiaSoftex.estadoSync: EstadoSync get() = EstadoSync(syncStatusRaw, syncError, tentativas, proximaTentativaEm)
val GastosDia.estadoSync: EstadoSync get() = EstadoSync(syncStatusRaw, syncError, tentativas, proximaTentativaEm)

fun CicloSoftex.com(estado: EstadoSync): CicloSoftex = copy(
    syncStatusRaw = estado.syncStatusRaw,
    syncError = estado.syncError,
    tentativas = estado.tentativas,
    proximaTentativaEm = estado.proximaTentativaEm,
)

fun DiaSoftex.com(estado: EstadoSync): DiaSoftex = copy(
    syncStatusRaw = estado.syncStatusRaw,
    syncError = estado.syncError,
    tentativas = estado.tentativas,
    proximaTentativaEm = estado.proximaTentativaEm,
)

fun GastosDia.com(estado: EstadoSync): GastosDia = copy(
    syncStatusRaw = estado.syncStatusRaw,
    syncError = estado.syncError,
    tentativas = estado.tentativas,
    proximaTentativaEm = estado.proximaTentativaEm,
)

val CicloSoftex.podeTerSidoCriadoNoServidor: Boolean get() = estadoSync.podeTerSidoCriadoNoServidor
val DiaSoftex.podeTerSidoCriadoNoServidor: Boolean get() = estadoSync.podeTerSidoCriadoNoServidor
val GastosDia.podeTerSidoCriadoNoServidor: Boolean get() = estadoSync.podeTerSidoCriadoNoServidor

/** O gasto parou de ser tentado (P4): ver [EstadoSync.parou]. */
val GastosDia.parou: Boolean get() = estadoSync.parou

/** Decimais iguais pelo valor (`1.0` e `1.00` são o mesmo, como no iOS). */
private fun mesmoValor(a: BigDecimal?, b: BigDecimal?): Boolean =
    if (a == null || b == null) a == b else a.compareTo(b) == 0

/** O que o servidor recebeu de uma viagem (inclusive a [moeda]); comparada com a releitura depois da resposta. */
class FotoCiclo(
    val titulo: String,
    val valorTotal: BigDecimal,
    val diaria: BigDecimal,
    val periodo: String,
    val moeda: String,
    val deletadoEm: Instant?,
) {
    constructor(ciclo: CicloSoftex) :
        this(ciclo.titulo, ciclo.valorTotal, ciclo.diaria, ciclo.periodo, ciclo.moeda, ciclo.deletadoEm)

    override fun equals(other: Any?): Boolean = other is FotoCiclo &&
        titulo == other.titulo && mesmoValor(valorTotal, other.valorTotal) && mesmoValor(diaria, other.diaria) &&
        periodo == other.periodo && moeda == other.moeda && deletadoEm == other.deletadoEm

    // Os decimais ficam fora: `1.0` e `1.00` são iguais e teriam hash diferente.
    override fun hashCode(): Int = Objects.hash(titulo, periodo, moeda, deletadoEm)
}

/** O que o servidor recebeu de um dia. */
data class FotoDia(val data: LocalDate, val cicloId: UUID, val deletadoEm: Instant?) {
    constructor(dia: DiaSoftex) : this(dia.data, dia.cicloId, dia.deletadoEm)
}

/**
 * O que o servidor recebeu de um gasto, inclusive o comprovante (bytes
 * cifrados comparados pelo conteúdo: um anexo novo, mesmo da mesma imagem,
 * sai com outro nonce e conta como mudança) e a moeda: trocar a cotação
 * durante o envio deixa o gasto pendente. Quem pagou entra com a marca e com
 * o "mexeu": marcar durante o envio (mesmo repetindo o valor) deixa pendente,
 * e o `pagoPorMexido` só volta a `false` quando a foto não mudou.
 */
class FotoGasto(
    val titulo: String,
    val valor: BigDecimal,
    val categoria: String,
    val diaId: UUID,
    val deletadoEm: Instant?,
    val comprovanteDataCriptografado: ComprovanteCifrado?,
    val comprovanteParaRemover: Boolean,
    val moedaOriginal: String?,
    val valorOriginal: BigDecimal?,
    val cotacao: BigDecimal?,
    val pagoPor: String? = null,
    val pagoPorMexido: Boolean = false,
) {
    constructor(gasto: GastosDia) : this(
        gasto.titulo,
        gasto.valor,
        gasto.categoriaRaw,
        gasto.diaId,
        gasto.deletadoEm,
        gasto.comprovanteDataCriptografado,
        gasto.comprovanteParaRemover,
        gasto.moedaOriginal,
        gasto.valorOriginal,
        gasto.cotacao,
        gasto.pagoPor,
        gasto.pagoPorMexido,
    )

    override fun equals(other: Any?): Boolean = other is FotoGasto &&
        titulo == other.titulo && mesmoValor(valor, other.valor) && categoria == other.categoria &&
        diaId == other.diaId && deletadoEm == other.deletadoEm &&
        comprovanteDataCriptografado == other.comprovanteDataCriptografado &&
        comprovanteParaRemover == other.comprovanteParaRemover &&
        moedaOriginal == other.moedaOriginal &&
        mesmoValor(valorOriginal, other.valorOriginal) && mesmoValor(cotacao, other.cotacao) &&
        pagoPor == other.pagoPor && pagoPorMexido == other.pagoPorMexido

    override fun hashCode(): Int = Objects.hash(
        titulo, categoria, diaId, deletadoEm, comprovanteDataCriptografado, comprovanteParaRemover, moedaOriginal,
        pagoPor, pagoPorMexido,
    )
}
