package br.com.softspend.app.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * A viagem (`CicloSoftex` do iOS), tabela `ciclo` (docs/sync-android.md §2.2).
 *
 * - [clientId]: vai no `POST /ciclos` como `client_id` (idempotência no
 *   servidor). Índice **não único** de propósito: o iOS também não impõe, e a
 *   absorção de duplicatas (fase 3d) precisa gravar e depois fundir.
 * - Decimais como [BigDecimal] (coluna TEXT): compare com `compareTo`, nunca
 *   com `equals` (`1.0` e `1.00` são iguais no iOS).
 * - [deletadoEm]: exclusão suave — apagar é marcar; a linha só sai do banco
 *   depois de sincronizada (limpeza da fase 3c) ou no `apagarDadosLocais`.
 * - [moeda]: ISO 4217, padrão "BRL". Vai no POST/PUT da viagem e volta na
 *   leitura do servidor ("BRL" quando a resposta não a traz).
 * - [papel] e [membros]: viagem compartilhada, só leitura (nunca sobem). Toda
 *   leitura do servidor os regrava, mesmo com alteração local pendente.
 */
@Entity(
    tableName = "ciclo",
    indices = [
        // Cobre também o filtro só por `userId` (prefixo do índice).
        Index(value = ["userId", "syncStatusRaw"]),
        Index(value = ["clientId"]),
        Index(value = ["backendId"]),
    ],
)
data class CicloSoftex(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val clientId: String = UUID.randomUUID().toString(),
    val backendId: Long? = null,
    val userId: String,
    val valorTotal: BigDecimal,
    val gastoTotal: BigDecimal,
    val diaria: BigDecimal,
    val periodo: String,
    val titulo: String,
    @ColumnInfo(defaultValue = MOEDA_PADRAO) val moeda: String = MOEDA_PADRAO,
    @ColumnInfo(defaultValue = SYNC_STATUS_PADRAO) val syncStatusRaw: String = SYNC_STATUS_PADRAO,
    val syncError: String? = null,
    @ColumnInfo(defaultValue = "0") val tentativas: Int = 0,
    val proximaTentativaEm: Instant? = null,
    val criadoEm: Instant = agoraNoBanco(),
    val atualizadoEm: Instant = criadoEm,
    val deletadoEm: Instant? = null,
    /** Viagem compartilhada (versão 5 do banco): o papel de quem está logado, do servidor. */
    @ColumnInfo(defaultValue = PapelNaViagem.DONO) val papel: String = PapelNaViagem.DONO,
    /** Quem participa (só leitura, do servidor); vazia na viagem que nunca foi compartilhada. */
    @ColumnInfo(defaultValue = MembrosNoBanco.VAZIO) val membros: List<MembroDaViagem> = emptyList(),
) {
    /** O status lido sem quebrar: texto desconhecido vira `pending` (como no iOS). */
    val syncStatus: SyncStatus get() = SyncStatus.deValor(syncStatusRaw) ?: SyncStatus.PENDING

    /** Entrou por convite: o motor não envia edição nem exclusão da viagem, nem dias. */
    val ehConvidado: Boolean get() = papel == PapelNaViagem.CONVIDADO

    companion object {
        const val MOEDA_PADRAO = "BRL"
    }
}

/** Padrão da coluna `syncStatusRaw` nas três tabelas (o `SyncStatus.pending.rawValue` do iOS). */
const val SYNC_STATUS_PADRAO = "pending"
