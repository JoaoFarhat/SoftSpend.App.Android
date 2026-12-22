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
 * As migrações 1 → 2, 2 → 3, 3 → 4, 4 → 5 (quem pagou) e 5 → 6 (viagem
 * compartilhada) no aparelho, com o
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

    /** A migração 3 → 4 cria o índice de `gasto.criadoEm` sem mexer no gasto. */
    @Test fun versao3ParaVersao4ComIndiceDeCriacao() {
        val nomeV3 = "migracao-gasto-criadoem-teste.db"
        ajudante.createDatabase(nomeV3, 3).use { db -> semearV3(db) }

        ajudante.runMigrationsAndValidate(nomeV3, 4, true, MigracaoIndiceCriadoEmGasto).use { db ->
            assertEquals(
                listOf("g-v3|d-v3|42.37|pending"),
                linhas(db, "SELECT id, diaId, valor, syncStatusRaw FROM gasto"),
            )
            assertEquals(
                listOf("index_gasto_criadoEm"),
                linhas(db, "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_gasto_criadoEm'"),
            )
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
     * A migração 4 → 5 (quem pagou) no SQLite do aparelho: o gasto continua
     * igual, com `pagoPor` nulo e `pagoPorMexido` 0, e o esquema bate com o da
     * versão 5.
     */
    @Test fun versao4ParaVersao5ComQuemPagouVazio() {
        val nomeV4 = "migracao-quem-pagou-teste.db"
        ajudante.createDatabase(nomeV4, 4).use { db -> semearV3(db) }

        ajudante.runMigrationsAndValidate(nomeV4, 5, true, MigracaoQuemPagou).use { db ->
            assertEquals(
                listOf("g-v3|d-v3|42.37|pending|null|0"),
                linhas(db, "SELECT id, diaId, valor, syncStatusRaw, pagoPor, pagoPorMexido FROM gasto"),
            )
            assertEquals(listOf("c-v3|Lisboa|synced"), linhas(db, "SELECT id, titulo, syncStatusRaw FROM ciclo"))
        }
    }

    /**
     * A migração 5 → 6 (viagem compartilhada): a viagem fica "dono" e sem
     * membros, o gasto fica sem `lancadoPor` e com a marca de quem pagou que
     * tinha. Rodar de novo não muda nada.
     */
    @Test fun versao5ParaVersao6ComViagemCompartilhada() {
        val nomeV5 = "migracao-viagem-compartilhada-teste.db"
        ajudante.createDatabase(nomeV5, 5).use { db ->
            semearV3(db)
            db.execSQL("UPDATE gasto SET pagoPor = 'PROPRIO', pagoPorMexido = 1")
        }

        ajudante.runMigrationsAndValidate(nomeV5, 6, true, MigracaoViagemCompartilhada).use { db ->
            MigracaoViagemCompartilhada.migrate(db)
            assertEquals(
                listOf("g-v3|d-v3|42.37|pending|PROPRIO|1|null"),
                linhas(db, "SELECT id, diaId, valor, syncStatusRaw, pagoPor, pagoPorMexido, lancadoPor FROM gasto"),
            )
            assertEquals(
                listOf("c-v3|Lisboa|synced|dono|[]"),
                linhas(db, "SELECT id, titulo, syncStatusRaw, papel, membros FROM ciclo"),
            )
        }
    }

    /** O banco publicado (versão 4) chega à 6 pelas duas migrações, sem perder nada. */
    @Test fun versao4ParaVersao6() {
        val nomeV4 = "migracao-4-a-6-teste.db"
        ajudante.createDatabase(nomeV4, 4).use { db -> semearV3(db) }

        ajudante.runMigrationsAndValidate(nomeV4, 6, true, *SoftSpendDatabase.MIGRACOES).use { db ->
            assertEquals(
                listOf("g-v3|d-v3|42.37|pending|null|0|null"),
                linhas(db, "SELECT id, diaId, valor, syncStatusRaw, pagoPor, pagoPorMexido, lancadoPor FROM gasto"),
            )
            assertEquals(listOf("c-v3|dono|[]"), linhas(db, "SELECT id, papel, membros FROM ciclo"))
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

    private fun semearV3(db: SupportSQLiteDatabase) {
        db.insert(
            "ciclo", SQLiteDatabase.CONFLICT_ABORT,
            ContentValues().apply {
                put("id", "c-v3"); put("clientId", "ciclo-v3"); put("userId", "u1")
                put("valorTotal", "300"); put("gastoTotal", "42.37"); put("diaria", "100")
                put("periodo", "21/07 - 21/07"); put("titulo", "Lisboa"); put("syncStatusRaw", "synced")
                put("criadoEm", 1L); put("atualizadoEm", 1L)
            },
        )
        db.insert(
            "dia", SQLiteDatabase.CONFLICT_ABORT,
            ContentValues().apply {
                put("id", "d-v3"); put("cicloId", "c-v3"); put("clientId", "dia-v3"); put("data", "2026-07-21")
                put("saldo", "100"); put("syncStatusRaw", "synced"); put("criadoEm", 1L); put("atualizadoEm", 1L)
            },
        )
        db.insert(
            "gasto", SQLiteDatabase.CONFLICT_ABORT,
            ContentValues().apply {
                put("id", "g-v3"); put("diaId", "d-v3"); put("clientId", "gasto-v3"); put("valor", "42.37")
                put("titulo", "Almoço"); put("categoria", "ALIMENTACAO"); put("syncStatusRaw", "pending")
                put("criadoEm", 1700000000000L); put("atualizadoEm", 1700000000000L)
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
