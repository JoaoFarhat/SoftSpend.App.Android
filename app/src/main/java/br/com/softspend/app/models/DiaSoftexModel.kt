package br.com.softspend.app.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * O dia da viagem (`DiaSoftex` do iOS), tabela `dia` (docs/sync-android.md §2.3).
 *
 * No iOS `dia.ciclo` é opcional (e já deu bug: o SwiftData zerava o vínculo);
 * aqui o vínculo é obrigatório: [cicloId] é chave estrangeira para `ciclo.id`
 * com `ON DELETE CASCADE` — não existe dia sem viagem, e apagar a linha da
 * viagem leva os dias (e, pela cascata do gasto, os gastos).
 *
 * [data] é o dia como data de calendário pura, guardado como texto
 * `"yyyy-MM-dd"` (docs/fuso-horario.md §3; desde a versão 3 do banco). Não é
 * um instante e não depende do fuso do celular: "21/07" gravado em Paris é
 * "21/07" lido em São Paulo. O texto de tamanho fixo mantém `ORDER BY` e
 * `MIN`/`MAX` na ordem das datas.
 */
@Entity(
    tableName = "dia",
    foreignKeys = [
        ForeignKey(
            entity = CicloSoftex::class,
            parentColumns = ["id"],
            childColumns = ["cicloId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["cicloId"]),
        Index(value = ["clientId"]),
        Index(value = ["backendId"]),
    ],
)
data class DiaSoftex(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val cicloId: UUID,
    val clientId: String = UUID.randomUUID().toString(),
    val backendId: Long? = null,
    val data: LocalDate,
    val saldo: BigDecimal,
    @ColumnInfo(defaultValue = SYNC_STATUS_PADRAO) val syncStatusRaw: String = SYNC_STATUS_PADRAO,
    val syncError: String? = null,
    @ColumnInfo(defaultValue = "0") val tentativas: Int = 0,
    val proximaTentativaEm: Instant? = null,
    val criadoEm: Instant = agoraNoBanco(),
    val atualizadoEm: Instant = criadoEm,
    val deletadoEm: Instant? = null,
) {
    /** O status lido sem quebrar: texto desconhecido vira `pending` (como no iOS). */
    val syncStatus: SyncStatus get() = SyncStatus.deValor(syncStatusRaw) ?: SyncStatus.PENDING
}
