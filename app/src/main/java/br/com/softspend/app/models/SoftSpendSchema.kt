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
import java.time.LocalDate
import java.time.ZoneOffset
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
        const val VERSAO = 6

        /** As migrações escritas à mão, da mais velha para a mais nova. */
        val MIGRACOES: Array<Migration> = arrayOf(
            MigracaoDiaEmUtc,
            MigracaoDiaEmTexto,
            MigracaoIndiceCriadoEmGasto,
            MigracaoQuemPagou,
            MigracaoViagemCompartilhada,
        )
    }
}

/**
 * Versão 5 → 6 (viagem compartilhada, docs/viagem-compartilhada-android.md §2):
 * só colunas novas, sem refazer tabela —
 * - `ciclo.papel` (TEXT, padrão `'dono'`): toda viagem que já está no
 *   aparelho foi criada por quem a vê;
 * - `ciclo.membros` (TEXT com JSON, padrão `'[]'`);
 * - `gasto.lancadoPor` (TEXT anulável).
 *
 * Nenhuma outra coluna muda: nada pendente se perde e nada já enviado volta a
 * pendente. A coluna que já existir não é criada de novo (rodar duas vezes
 * não quebra).
 */
object MigracaoViagemCompartilhada : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val doCiclo = colunas(db, "ciclo")
        if ("papel" !in doCiclo) {
            db.execSQL("ALTER TABLE `ciclo` ADD COLUMN `papel` TEXT NOT NULL DEFAULT '${PapelNaViagem.DONO}'")
        }
        if ("membros" !in doCiclo) {
            db.execSQL("ALTER TABLE `ciclo` ADD COLUMN `membros` TEXT NOT NULL DEFAULT '${MembrosNoBanco.VAZIO}'")
        }
        if ("lancadoPor" !in colunas(db, "gasto")) {
            db.execSQL("ALTER TABLE `gasto` ADD COLUMN `lancadoPor` TEXT")
        }
    }

    private fun colunas(db: SupportSQLiteDatabase, tabela: String): Set<String> =
        db.query("PRAGMA table_info(`$tabela`)").use { cursor ->
            val nome = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(nome)) }
        }
}

/**
 * Versão 1 → 2 (docs/fuso-horario.md §5): `dia.data` deixa de ser a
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
                val novo = DiaDoCalendario.diaDeCalendario(Instant.ofEpochMilli(antigo))
                    .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                if (novo != antigo) novos += cursor.getString(0) to novo
            }
        }
        for ((id, data) in novos) {
            db.execSQL("UPDATE dia SET data = ? WHERE id = ?", arrayOf<Any>(data, id))
        }
    }
}

/**
 * Versão 2 → 3 (docs/fuso-horario.md §5): `dia.data` deixa de ser um instante
 * (INTEGER, milissegundos da meia-noite UTC) e passa a ser a data de
 * calendário pura, TEXT `"yyyy-MM-dd"` — o mesmo texto do `data_local` do fio
 * e do iOS. A data de cada linha sai de [DiaDoCalendario.diaDeCalendario]
 * (00:00Z é o próprio dia; uma meia-noite local que tenha sobrado também cai
 * no dia certo), então o dia que a pessoa vê não muda. Não mexe em mais
 * nenhuma coluna: dia já enviado não volta a pendente.
 *
 * O SQLite não troca o tipo de uma coluna: a tabela é refeita (cria
 * `dia_novo`, copia, apaga `dia`, renomeia e recria os índices — o mesmo
 * roteiro das migrações automáticas do Room). Apagar `dia` com as chaves
 * estrangeiras ligadas levaria os gastos pela cascata; o Room só as liga
 * depois das migrações (no `onOpen`), e a migração confere isso antes de
 * começar e confere as referências no fim.
 */
object MigracaoDiaEmTexto : Migration(2, 3) {

    private const val COLUNAS =
        "id, cicloId, clientId, backendId, data, saldo, syncStatusRaw, syncError, " +
            "tentativas, proximaTentativaEm, criadoEm, atualizadoEm, deletadoEm"

    /** O `createSql` da tabela `dia` da versão 3 (`app/schemas/.../3.json`), com `data` TEXT. */
    private const val CRIAR_DIA_NOVO =
        "CREATE TABLE IF NOT EXISTS `dia_novo` (`id` TEXT NOT NULL, `cicloId` TEXT NOT NULL, " +
            "`clientId` TEXT NOT NULL, `backendId` INTEGER, `data` TEXT NOT NULL, `saldo` TEXT NOT NULL, " +
            "`syncStatusRaw` TEXT NOT NULL DEFAULT 'pending', `syncError` TEXT, " +
            "`tentativas` INTEGER NOT NULL DEFAULT 0, `proximaTentativaEm` INTEGER, " +
            "`criadoEm` INTEGER NOT NULL, `atualizadoEm` INTEGER NOT NULL, `deletadoEm` INTEGER, " +
            "PRIMARY KEY(`id`), FOREIGN KEY(`cicloId`) REFERENCES `ciclo`(`id`) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE )"

    override fun migrate(db: SupportSQLiteDatabase) {
        check(!chavesEstrangeirasLigadas(db)) {
            "Migração 2 → 3 com chaves estrangeiras ligadas: apagar a tabela dia levaria os gastos"
        }
        val datas = mutableListOf<Pair<String, String>>()
        db.query("SELECT id, data FROM dia").use { cursor ->
            while (cursor.moveToNext()) {
                val dia = DiaDoCalendario.diaDeCalendario(Instant.ofEpochMilli(cursor.getLong(1)))
                datas += cursor.getString(0) to DiaDoCalendario.texto(dia)
            }
        }
        db.execSQL("DROP TABLE IF EXISTS `dia_novo`")
        db.execSQL(CRIAR_DIA_NOVO)
        db.execSQL("INSERT INTO `dia_novo` ($COLUNAS) SELECT $COLUNAS FROM `dia`")
        for ((id, texto) in datas) {
            db.execSQL("UPDATE `dia_novo` SET data = ? WHERE id = ?", arrayOf<Any>(texto, id))
        }
        db.execSQL("DROP TABLE `dia`")
        db.execSQL("ALTER TABLE `dia_novo` RENAME TO `dia`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_dia_cicloId` ON `dia` (`cicloId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_dia_clientId` ON `dia` (`clientId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_dia_backendId` ON `dia` (`backendId`)")
        // Nenhum gasto ficou sem dia e nenhum dia sem viagem.
        for (tabela in listOf("dia", "gasto")) {
            db.query("PRAGMA foreign_key_check($tabela)").use { cursor ->
                check(!cursor.moveToFirst()) { "Migração 2 → 3 deixou referência quebrada em $tabela" }
            }
        }
    }

    private fun chavesEstrangeirasLigadas(db: SupportSQLiteDatabase): Boolean =
        db.query("PRAGMA foreign_keys").use { it.moveToFirst() && it.getInt(0) == 1 }
}

/**
 * Versão 3 → 4: índice de `gasto.criadoEm`, da janela curta do registro
 * rápido (`GastoDao.listarCriadosDepois`). Nenhuma linha muda.
 */
object MigracaoIndiceCriadoEmGasto : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_gasto_criadoEm` ON `gasto` (`criadoEm`)")
    }
}

/**
 * Versão 4 → 5 (quem pagou, `docs/quem-pagou.md` do servidor): duas colunas
 * novas na tabela `gasto`, sem refazer a tabela — `pagoPor` (TEXT anulável,
 * o `pago_por` cru) e `pagoPorMexido` (INTEGER, padrão 0). Gasto antigo fica
 * "não informado" e sem marca a enviar; nenhuma outra coluna muda, então
 * gasto já enviado não volta a pendente. Rodar de novo não é necessário (o
 * Room só chama uma vez), mas as colunas já existentes não são recriadas.
 */
object MigracaoQuemPagou : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val existentes = db.query("PRAGMA table_info(`gasto`)").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
        }
        if ("pagoPor" !in existentes) db.execSQL("ALTER TABLE `gasto` ADD COLUMN `pagoPor` TEXT")
        if ("pagoPorMexido" !in existentes) {
            db.execSQL("ALTER TABLE `gasto` ADD COLUMN `pagoPorMexido` INTEGER NOT NULL DEFAULT 0")
        }
    }
}

/**
 * Conversores das colunas (docs/sync-android.md §2.1):
 * - `UUID` ↔ TEXT minúsculo;
 * - `BigDecimal` ↔ TEXT com `toPlainString()` — nunca `Double`/REAL, e sem
 *   notação científica; a escala volta igual (`1.10` volta `1.10`);
 * - `Instant` ↔ INTEGER em milissegundos UTC;
 * - `LocalDate` (o dia da viagem, `dia.data`) ↔ TEXT `"yyyy-MM-dd"`, sem fuso
 *   (docs/fuso-horario.md §3);
 * - [ComprovanteCifrado] ↔ BLOB.
 *
 * Os enums não passam por aqui: as colunas guardam o texto cru
 * (`syncStatusRaw`, `categoria`, `openFinanceStatusRaw`, `pagoPor`) e as entidades leem
 * sem quebrar quando o valor é desconhecido.
 */
class Conversores {
    @TypeConverter fun deUuid(valor: UUID?): String? = valor?.toString()

    @TypeConverter fun paraUuid(valor: String?): UUID? = valor?.let(UUID::fromString)

    @TypeConverter fun deDecimal(valor: BigDecimal?): String? = valor?.toPlainString()

    @TypeConverter fun paraDecimal(valor: String?): BigDecimal? = valor?.let(::BigDecimal)

    @TypeConverter fun deInstante(valor: Instant?): Long? = valor?.toEpochMilli()

    @TypeConverter fun paraInstante(valor: Long?): Instant? = valor?.let(Instant::ofEpochMilli)

    @TypeConverter fun deDiaDoCalendario(valor: LocalDate?): String? = valor?.let(DiaDoCalendario::texto)

    /** Texto fora do formato não vira outra data: falha alto (só o app e a migração gravam a coluna). */
    @TypeConverter fun paraDiaDoCalendario(valor: String?): LocalDate? =
        valor?.let { requireNotNull(DiaDoCalendario.data(it)) { "dia.data fora do formato yyyy-MM-dd" } }

    @TypeConverter fun deComprovante(valor: ComprovanteCifrado?): ByteArray? = valor?.bytes

    @TypeConverter fun paraComprovante(valor: ByteArray?): ComprovanteCifrado? = valor?.let(::ComprovanteCifrado)

    /** `ciclo.membros` (versão 6): JSON em TEXT; ilegível vira lista vazia ([MembrosNoBanco]). */
    @TypeConverter fun deMembros(valor: List<MembroDaViagem>): String = MembrosNoBanco.paraTexto(valor)

    @TypeConverter fun paraMembros(valor: String?): List<MembroDaViagem> = MembrosNoBanco.deTexto(valor)
}

/**
 * "Agora" já na precisão do banco (milissegundos): um `Instant.now()` com
 * nanossegundos voltaria diferente da leitura e uma comparação de "foto"
 * (fase 3b) acusaria mudança que ninguém fez.
 */
fun agoraNoBanco(): Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)
