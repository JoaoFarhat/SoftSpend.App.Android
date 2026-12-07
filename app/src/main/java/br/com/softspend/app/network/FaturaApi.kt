package br.com.softspend.app.network

import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.ExpenseTransactionMatchResponse
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.services.ArquivoFatura

/**
 * As chamadas da importação de fatura por arquivo (`Network/FaturaAPI.swift`
 * do iOS; docs/comprovante-android.md §9.1), usadas pelo
 * `ImportarFaturaViewModel`. Em produção quem implementa é o
 * [NetworkManager]; nos testes, a `FakeFaturaApi`.
 *
 * A senha do PDF só existe na requisição de [lerFatura]: nunca vai para log.
 */
interface FaturaApi {
    /**
     * `POST /api/faturas/ler` (multipart, cliente de upload): só leitura — o
     * servidor não grava nada. [senha] só para PDF protegido; [cicloId] liga a
     * prévia da conciliação (`dentro_da_viagem`, `dia_id`, `match`).
     */
    suspend fun lerFatura(
        arquivo: ByteArray,
        nomeArquivo: String,
        tipo: ArquivoFatura.Tipo,
        senha: String?,
        cicloId: Long?,
    ): FaturaLida

    /** `POST /api/faturas`: grava a fatura e as compras mantidas na conferência, e já concilia. */
    suspend fun gravarFatura(lida: FaturaLida): CreditCardBillDetailResponse

    /** `POST /api/faturas/{id}/conciliar`: concilia de novo, depois que os gastos novos subiram. */
    suspend fun conciliarFatura(faturaId: Long): CreditCardBillDetailResponse

    /** `POST /api/faturas/matches/{id}/confirm`: o "Confirmar" decidido na conferência. */
    suspend fun confirmarMatchFatura(matchId: Long): ExpenseTransactionMatchResponse

    /** `DELETE /api/faturas/matches/{id}`: o "Desvincular" decidido na conferência. */
    suspend fun removerMatchFatura(matchId: Long): ExpenseTransactionMatchResponse
}
