package br.com.softspend.app.models

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * As migrações 1 → 2 e 2 → 3 no aparelho (docs/fuso-horario.md §5) e a 3 → 4 (quem pagou), com o
 * `MigrationTestHelper` lendo os esquemas de `app/schemas`. O mesmo caso roda
 * no PC pelo `MigracaoTest` do Robolectric (`src/test`); este confere no
 * SQLite de verdade do Android e valida o esquema de cada versão.
 */
@RunWith(AndroidJUnit4::class)
class MigracaoTest {

    @get:Rule
    val ajudante = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SoftSpendDatabase::class.java,
    )

    private val nome = "migracao-fuso-teste.db"

    /**
     * Três dias de 21/07 gravados como meia-noite de São Paulo (03:00Z), de
     * Paris (20/07 22:00Z) e UTC (00:00Z) viram as três 00:00Z de 21/07;
     * viagem e gasto ficam intactos e o status de envio não muda.
     */
    @Test fun versao1ParaVersao2ComODiaEmUtc() {
        ajudante.createDatabase(nome, 1).use { db -> semear(db) }

        val v2 = ajudante.runMigrationsAndValidate(nome, 2, true, MigracaoDiaEmUtc)
        v2.use { db ->
            assertEquals(
                listOf(
                    "d-paris|$VINTE_E_UM_UTC|synced",
                    "d-sp|$VINTE_E_UM_UTC|synced",
                    "d-utc|$VINTE_E_UM_UTC|pending",
                ),
                linhas(db, "SELECT id, data, syncStatusRaw FROM dia ORDER BY id"),
            )
            assertEquals(listOf("c1|Paris|synced"), linhas(db, "SELECT id, titulo, syncStatusRaw FROM ciclo"))
            assertEquals(listOf("g1|d-paris|42.37|synced"), linhas(db, "SELECT id, diaId, valor, syncStatusRaw FROM gasto"))

            // Rodar a migração de novo sobre a versão 2 não muda nada.
            val antes = linhas(db, "SELECT id, data FROM dia ORDER BY id")
            MigracaoDiaEmUtc.migrate(db)
            assertEquals(antes, linhas(db, "SELECT id, data FROM dia ORDER BY id"))
        }
    }

    /**
     * A migração 2 → 3 no SQLite do aparelho (docs/fuso-horario.md §5): os
     * três dias viram o texto `"2026-07-21"`, o gasto continua no dia dele (a
     * tabela é refeita sem a cascata levar os gastos), o status de envio não
     * muda e o esquema bate com o da versão 3.
     */
    @Test fun versao2ParaVersao3ComODiaEmTexto() {
        val nomeV2 = "migracao-dia-texto-teste.db"
        ajudante.createDatabase(nomeV2, 2).use { db -> semear(db) }

        ajudante.runMigrationsAndValidate(nomeV2, 3, true, MigracaoDiaEmTexto).use { db ->
            assertEquals(
                listOf(
                    "d-paris|2026-07-21|synced",
                    "d-sp|2026-07-21|synced",
                    "d-utc|2026-07-21|pending",
                ),
                linhas(db, "SELECT id, data, syncStatusRaw FROM dia ORDER BY id"),
            )
            assertEquals(listOf("text"), linhas(db, "SELECT DISTINCT typeof(data) FROM dia"))
            assertEquals(listOf("c1|Paris|synced"), linhas(db, "SELECT id, titulo, syncStatusRaw FROM ciclo"))
            assertEquals(listOf("g1|d-paris|42.37|synced"), linhas(db, "SELECT id, diaId, valor, syncStatusRaw FROM gasto"))
        }
    }

    /** O banco da versão 1 chega à 3 pelas duas migrações, com o mesmo dia. */
    @Test fun versao1ParaVersao3() {
        val nomeV1 = "migracao-1-a-3-teste.db"
        ajudante.createDatabase(nomeV1, 1).use { db -> semear(db) }

        ajudante.runMigrationsAndValidate(nomeV1, 3, true, *SoftSpendDatabase.MIGRACOES).use { db ->
            assertEquals(List(3) { "2026-07-21" }, linhas(db, "SELECT data FROM dia ORDER BY id"))
            assertEquals(listOf("g1|d-paris"), linhas(db, "SELECT id, diaId FROM gasto"))
        }
    }

    /**
     * A migração 3 → 4 (quem pagou) no SQLite do aparelho: o gasto continua
     * igual, com `pagoPor` nulo e `pagoPorMexido` 0, e o esquema bate com o da
     * versão 4.
     */
    @Test fun versao3ParaVersao4ComQuemPagouVazio() {
        val nomeV3 = "migracao-quem-pagou-teste.db"
        ajudante.createDatabase(nomeV3, 3).use { db ->
            semear(db)
            db.execSQL("UPDATE dia SET data = '2026-07-21'")
        }

        ajudante.runMigrationsAndValidate(nomeV3, 4, true, MigracaoQuemPagou).use { db ->
            assertEquals(
                listOf("g1|d-paris|42.37|synced|null|0"),
                linhas(db, "SELECT id, diaId, valor, syncStatusRaw, pagoPor, pagoPorMexido FROM gasto"),
            )
            assertEquals(listOf("c1|Paris|synced"), linhas(db, "SELECT id, titulo, syncStatusRaw FROM ciclo"))
        }
    }

    private fun semear(db: SupportSQLiteDatabase) {
        db.insert(
            "ciclo", SQLiteDatabase.CONFLICT_ABORT,
            ContentValues().apply {
                put("id", "c1"); put("clientId", "ciclo-1"); put("backendId", 7L); put("userId", "u1")
                put("valorTotal", "300"); put("gastoTotal", "42.37"); put("diaria", "100")
                put("periodo", "21/07 - 21/07"); put("titulo", "Paris"); put("syncStatusRaw", "synced")
                put("criadoEm", 1L); put("atualizadoEm", 1L)
            },
        )
        for ((id, data, status) in listOf(
            Triple("d-sp", 1784602800000L, "synced"), // 2026-07-21T03:00:00Z (São Paulo)
            Triple("d-paris", 1784584800000L, "synced"), // 2026-07-20T22:00:00Z (Paris)
            Triple("d-utc", VINTE_E_UM_UTC, "pending"), // 2026-07-21T00:00:00Z
        )) {
            db.insert(
                "dia", SQLiteDatabase.CONFLICT_ABORT,
                ContentValues().apply {
                    put("id", id); put("cicloId", "c1"); put("clientId", "cli-$id"); put("data", data)
                    put("saldo", "100"); put("syncStatusRaw", status); put("criadoEm", 1L); put("atualizadoEm", 1L)
                },
            )
        }
        db.insert(
            "gasto", SQLiteDatabase.CONFLICT_ABORT,
            ContentValues().apply {
                put("id", "g1"); put("diaId", "d-paris"); put("clientId", "gasto-1"); put("valor", "42.37")
                put("titulo", "Almoço"); put("categoria", "ALIMENTACAO"); put("syncStatusRaw", "synced")
                put("criadoEm", 1L); put("atualizadoEm", 1L)
            },
        )
    }

    private fun linhas(db: SupportSQLiteDatabase, sql: String): List<String> =
        db.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it) })
            }
        }

    private companion object {
        const val VINTE_E_UM_UTC = 1784592000000L // 2026-07-21T00:00:00Z
    }
}
