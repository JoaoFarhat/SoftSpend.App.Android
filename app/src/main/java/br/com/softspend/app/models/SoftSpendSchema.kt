package br.com.softspend.app.models

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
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
        const val VERSAO = 1

        /** As migrações escritas à mão, da mais velha para a mais nova. Vazia na versão 1. */
        val MIGRACOES: Array<Migration> = emptyArray()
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
