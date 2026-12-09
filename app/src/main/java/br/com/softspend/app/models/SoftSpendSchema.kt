package br.com.softspend.app.models

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import br.com.softspend.app.services.DiaDoCalendario
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * O banco no aparelho (`softspend.db`), o `SoftSpendSchema.swift` do iOS
 * (docs/sync-android.md §2). A versão 1 já nasce com o formato do SwiftData
 * V2 (com `moeda`).
 *
 * Regras de mudança (as do `docs/migracao-banco-local-ios.md` §5 do iOS):
 * - o schema de cada versão é exportado para `app/schemas/` e vai no Git;
 * - **proibido** `fallbackToDestructiveMigration`: versão nova = [VERSAO] +1,
 *   uma `Migration` em [MIGRACOES] e um teste no `MigracaoTest` provando que o
 *   banco da versão anterior abre sem perder o que ainda não subiu.
 *
 * Abrir o banco é com o [BancoLocal] (uma vez só, com falta de espaço e
 * quarentena), nunca com `Room.databaseBuilder` solto.
 */
@Database(
    entities = [CicloSoftex::class, DiaSoftex::class, GastosDia::class],
    version = SoftSpendDatabase.VERSAO,
    exportSchema = true,
)
@TypeConverters(Conversores::class)
abstract class SoftSpendDatabase : RoomDatabase() {
    abstract fun cicloDao(): CicloDao
    abstract fun diaDao(): DiaDao
    abstract fun gastoDao(): GastoDao

    companion object {
        const val VERSAO = 2

        /** As migrações escritas à mão, da mais velha para a mais nova. */
        val MIGRACOES: Array<Migration> = arrayOf(MigracaoDiaEmUtc)
    }
}

/**
 * Versão 1 → 2 (docs/fuso-horario.md §4.1, item 7): `dia.data` deixa de ser a
 * meia-noite do fuso do celular na hora da gravação e passa a ser a
 * **meia-noite UTC** da data de calendário. O esquema não muda; só o valor da
 * coluna. A data de cada linha sai de [DiaDoCalendario.diaDeCalendario], que
 * não precisa saber o fuso antigo e deixa 00:00Z como está (rodar de novo não
 * muda nada). Não mexe no `syncStatusRaw`: dia já enviado não volta a pendente
 * (a próxima sincronização manda o mesmo `data_local` de antes).
 */
object MigracaoDiaEmUtc : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val novos = mutableListOf<Pair<String, Long>>()
        db.query("SELECT id, data FROM dia").use { cursor ->
            while (cursor.moveToNext()) {
                val antigo = cursor.getLong(1)
                val novo = DiaDoCalendario.instanteDoDia(
                    DiaDoCalendario.diaDeCalendario(Instant.ofEpochMilli(antigo)),
                ).toEpochMilli()
                if (novo != antigo) novos += cursor.getString(0) to novo
            }
        }
        for ((id, data) in novos) {
            db.execSQL("UPDATE dia SET data = ? WHERE id = ?", arrayOf<Any>(data, id))
        }
    }
}

/**
 * Conversores das colunas (docs/sync-android.md §2.1):
 * - `UUID` ↔ TEXT minúsculo;
 * - `BigDecimal` ↔ TEXT com `toPlainString()` — nunca `Double`/REAL, e sem
 *   notação científica; a escala volta igual (`1.10` volta `1.10`);
 * - `Instant` ↔ INTEGER em milissegundos UTC;
 * - [ComprovanteCifrado] ↔ BLOB.
 *
 * Os enums não passam por aqui: as colunas guardam o texto cru
 * (`syncStatusRaw`, `categoria`, `openFinanceStatusRaw`) e as entidades leem
 * sem quebrar quando o valor é desconhecido.
 */
class Conversores {
    @TypeConverter fun deUuid(valor: UUID?): String? = valor?.toString()

    @TypeConverter fun paraUuid(valor: String?): UUID? = valor?.let(UUID::fromString)

    @TypeConverter fun deDecimal(valor: BigDecimal?): String? = valor?.toPlainString()

    @TypeConverter fun paraDecimal(valor: String?): BigDecimal? = valor?.let(::BigDecimal)

    @TypeConverter fun deInstante(valor: Instant?): Long? = valor?.toEpochMilli()

    @TypeConverter fun paraInstante(valor: Long?): Instant? = valor?.let(Instant::ofEpochMilli)

    @TypeConverter fun deComprovante(valor: ComprovanteCifrado?): ByteArray? = valor?.bytes

    @TypeConverter fun paraComprovante(valor: ByteArray?): ComprovanteCifrado? = valor?.let(::ComprovanteCifrado)
}

/**
 * "Agora" já na precisão do banco (milissegundos): um `Instant.now()` com
 * nanossegundos voltaria diferente da leitura e uma comparação de "foto"
 * (fase 3b) acusaria mudança que ninguém fez.
 */
fun agoraNoBanco(): Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)
