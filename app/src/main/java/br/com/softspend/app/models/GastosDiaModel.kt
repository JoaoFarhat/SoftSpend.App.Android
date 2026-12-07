package br.com.softspend.app.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * O gasto (`GastosDia` do iOS), tabela `gasto` (docs/sync-android.md §2.4).
 *
 * - [diaId]: chave estrangeira para `dia.id` com `ON DELETE CASCADE`.
 * - [categoriaRaw]: o texto cru da coluna `categoria`; [categoria] lê sem
 *   quebrar (desconhecida vira [Categoria.OUTROS]) e o texto original não se
 *   perde ao regravar a linha.
 * - Comprovante: [comprovanteDataCriptografado] guarda só o **ponteiro** (16
 *   bytes de um UUID por anexo) do arquivo cifrado em
 *   `noBackupFilesDir/comprovantes/<userId>/` (docs/comprovante-android.md D1:
 *   a nota no BLOB passaria da janela de 2 MB do `CursorWindow`). O
 *   [ComprovanteCifrado] compara pelo conteúdo, então o `equals` do
 *   `data class` funciona (um `ByteArray` solto compararia a referência).
 * - Open Finance: vêm na resposta do servidor (`copiarOpenFinance`, fase 3b).
 * - Moeda ([moedaOriginal], [valorOriginal], [cotacao]): o V2 do iOS, só local
 *   por enquanto.
 */
@Entity(
    tableName = "gasto",
    foreignKeys = [
        ForeignKey(
            entity = DiaSoftex::class,
            parentColumns = ["id"],
            childColumns = ["diaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["diaId"]),
        Index(value = ["clientId"]),
        Index(value = ["backendId"]),
    ],
)
data class GastosDia(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val diaId: UUID,
    val clientId: String = UUID.randomUUID().toString(),
    val backendId: Long? = null,
    val valor: BigDecimal,
    val titulo: String,
    @ColumnInfo(name = "categoria") val categoriaRaw: String,

    val comprovanteUrl: String? = null,
    val comprovanteDataCriptografado: ComprovanteCifrado? = null,
    @ColumnInfo(defaultValue = "0") val comprovanteParaRemover: Boolean = false,
    @ColumnInfo(defaultValue = MIME_PADRAO) val comprovanteMime: String = MIME_PADRAO,

    @ColumnInfo(defaultValue = SYNC_STATUS_PADRAO) val syncStatusRaw: String = SYNC_STATUS_PADRAO,
    val syncError: String? = null,
    @ColumnInfo(defaultValue = "0") val tentativas: Int = 0,
    val proximaTentativaEm: Instant? = null,
    val criadoEm: Instant = agoraNoBanco(),
    val atualizadoEm: Instant = criadoEm,
    val deletadoEm: Instant? = null,

    @ColumnInfo(defaultValue = OPEN_FINANCE_STATUS_PADRAO) val openFinanceStatusRaw: String = OPEN_FINANCE_STATUS_PADRAO,
    val openFinanceMatchBackendId: Long? = null,
    val openFinanceTransactionBackendId: Long? = null,
    val openFinanceProviderTransactionId: String? = null,
    val openFinanceTransactionDescription: String? = null,
    val openFinanceTransactionAmount: BigDecimal? = null,
    val openFinanceTransactionDate: Instant? = null,
    val openFinanceMatchScore: Int? = null,
    @ColumnInfo(defaultValue = "0") val openFinanceMatchConfirmed: Boolean = false,

    val moedaOriginal: String? = null,
    val valorOriginal: BigDecimal? = null,
    val cotacao: BigDecimal? = null,
) {
    /** Cria com a categoria do enum (o caso de sempre). */
    @Ignore
    constructor(
        diaId: UUID,
        valor: BigDecimal,
        titulo: String,
        categoria: Categoria,
        id: UUID = UUID.randomUUID(),
        clientId: String = UUID.randomUUID().toString(),
        criadoEm: Instant = agoraNoBanco(),
    ) : this(
        id = id,
        diaId = diaId,
        clientId = clientId,
        valor = valor,
        titulo = titulo,
        categoriaRaw = categoria.valorServidor,
        criadoEm = criadoEm,
    )

    /** A categoria lida sem quebrar: texto desconhecido vira [Categoria.OUTROS]. */
    val categoria: Categoria get() = Categoria.deValorServidor(categoriaRaw) ?: Categoria.OUTROS

    /** O status lido sem quebrar: texto desconhecido vira `pending` (como no iOS). */
    val syncStatus: SyncStatus get() = SyncStatus.deValor(syncStatusRaw) ?: SyncStatus.PENDING

    /** O status do Open Finance lido sem quebrar: desconhecido vira `PENDENTE` (como no iOS). */
    val openFinanceStatus: OpenFinanceMatchStatus
        get() = OpenFinanceMatchStatus.deValor(openFinanceStatusRaw) ?: OpenFinanceMatchStatus.PENDENTE

    companion object {
        const val MIME_PADRAO = "image/jpeg"
        const val OPEN_FINANCE_STATUS_PADRAO = "PENDENTE"
    }
}

/**
 * Os bytes do comprovante cifrado (coluna BLOB). Embrulho com `equals` e
 * `hashCode` pelo conteúdo (`contentEquals`) — é o que a "foto" do sync
 * (fase 3b) compara — e um `toString` que não despeja os bytes em log.
 */
class ComprovanteCifrado(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ComprovanteCifrado && bytes.contentEquals(other.bytes))

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "ComprovanteCifrado(${bytes.size} bytes)"
}
