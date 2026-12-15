package br.com.softspend.app.network

import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.ExpenseTransactionMatchResponse
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.services.ArquivoFatura
import java.time.Instant
import java.util.Collections
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/**
 * A `FakeFaturaAPI.swift` do iOS: devolve a prévia e o detalhe configurados,
 * grava as chamadas na ordem e falha sob comando. [marcar] deixa o teste
 * anotar outros passos (a criação de gasto) na mesma linha do tempo.
 */
class FakeFaturaApi : FaturaApi {
    val chamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val senhas: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    val cicloIds: MutableList<Long?> = Collections.synchronizedList(mutableListOf())
    val confirmados: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val removidos: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    @Volatile var enviada: FaturaLida? = null
    @Volatile var conciliacoes = 0

    @Volatile var lida: FaturaLida = FaturaLida()
    @Volatile var detalhe: CreditCardBillDetailResponse = CreditCardBillDetailResponse(id = 42, cartaoId = 1, billId = "fatura:teste")
    @Volatile var erroAoLer: Exception? = null
    @Volatile var erroAoGravar: Exception? = null
    @Volatile var erroAoConfirmar: Exception? = null
    @Volatile var erroAoRemover: Exception? = null

    /** Atraso antes de responder a leitura (servidor lento, para testar o cancelamento). */
    @Volatile var atrasoLeitura: Duration? = null

    /** Com valor, o `gravarFatura` espera ele completar (para testar o toque duplo e a saída da tela). */
    @Volatile var segurarGravacao: CompletableDeferred<Unit>? = null

    fun marcar(passo: String) {
        chamadas += passo
    }

    override suspend fun lerFatura(
        arquivo: ByteArray,
        nomeArquivo: String,
        tipo: ArquivoFatura.Tipo,
        senha: String?,
        cicloId: Long?,
    ): FaturaLida {
        chamadas += "ler"
        senhas += senha
        cicloIds += cicloId
        erroAoLer?.let { throw it }
        atrasoLeitura?.let { delay(it) }
        return lida
    }

    override suspend fun gravarFatura(lida: FaturaLida): CreditCardBillDetailResponse {
        chamadas += "gravar"
        segurarGravacao?.await()
        erroAoGravar?.let { throw it }
        enviada = lida
        return detalhe
    }

    /** Com valor, o `conciliarFatura` falha (a fatura já está gravada no servidor). */
    @Volatile var erroAoConciliar: Exception? = null

    override suspend fun conciliarFatura(faturaId: Long): CreditCardBillDetailResponse {
        chamadas += "conciliar"
        conciliacoes++
        erroAoConciliar?.let { throw it }
        return detalhe
    }

    /** O `gastoId` do match configurado no [detalhe] (0 se não houver), como o servidor devolveria. */
    private fun gastoIdDoMatch(matchId: Long): Long =
        detalhe.transacoes.firstOrNull { it.openFinanceMatch?.id == matchId }?.openFinanceMatch?.gastoId ?: 0

    override suspend fun confirmarMatchFatura(matchId: Long): ExpenseTransactionMatchResponse {
        chamadas += "confirmar"
        confirmados += matchId
        erroAoConfirmar?.let { throw it }
        return match(matchId, gastoIdDoMatch(matchId), "CONFIRMED", confirmado = true)
    }

    override suspend fun removerMatchFatura(matchId: Long): ExpenseTransactionMatchResponse {
        chamadas += "remover"
        removidos += matchId
        erroAoRemover?.let { throw it }
        return match(matchId, gastoIdDoMatch(matchId), "PENDENTE", confirmado = false)
    }

    companion object {
        fun match(id: Long, gastoId: Long, status: String, confirmado: Boolean = status == "CONFIRMED") =
            ExpenseTransactionMatchResponse(
                id = id, gastoId = gastoId, cartaoTransacaoId = 1, status = status, score = 90,
                method = "RULES", confirmedByUser = confirmado, matchedAt = Instant.parse("2026-07-25T12:00:00Z"),
            )
    }
}
