package br.com.softspend.app.models

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Migração do banco (docs/sync-android.md §8.1, o padrão do
 * `bancoV1AbreNoV2SemPerderPendentes` do iOS), com Robolectric no
 * `testDebugUnitTest` — roda no PC e no GitHub, sem emulador.
 *
 * O banco "antigo" é montado só com o schema exportado em `app/schemas/`
 * (o SQL que o Room gravou no JSON, como faz o `MigrationTestHelper`), sem
 * passar pelas entidades de hoje; depois o app abre com o [BancoLocal] de
 * verdade. O Room confere o `identityHash` do JSON com o das entidades e,
 * depois de uma migração, valida tabela por tabela: entidade mudada sem
 * versão nova, ou migração que não chega ao schema novo, quebra aqui.
 *
 * **Versão nova (3):** acrescentar a `Migration(2, 3)` em
 * `SoftSpendDatabase.MIGRACOES`, subir `VERSAO` e copiar o teste da 1 → 2
 * ([bancoV1AbreNoV2ComODiaEmUtc]): monta com `criarBancoNaVersao(2)`, grava
 * pendentes, abre com o [BancoLocal] e confere que nada se perdeu. O teste da
 * mesma migração no aparelho, com o `MigrationTestHelper`, fica em
 * `src/androidTest/.../models/MigracaoTest.kt`.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class MigracaoTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()

    /** Toda versão de 1 até a atual tem o schema exportado no Git. */
    @Test fun todaVersaoTemSchemaExportado() {
        for (versao in 1..SoftSpendDatabase.VERSAO) {
            assertTrue("falta app/schemas/.../$versao.json", arquivoDoSchema(versao).isFile)
            assertEquals(versao, schema(versao)["version"]!!.jsonPrimitive.content.toInt())
        }
    }

    /**
     * Um banco gravado com o schema exportado da versão 1 (com viagem, dia e
     * gasto pendentes) abre com o app de hoje sem perder nada e continua
     * gravável (o dia já estava em 00:00Z, então a `Migration(1, 2)` não o muda).
     */
    @Test fun bancoV1AbreSemPerderPendentes() = runTest {
        val cicloId = UUID.randomUUID()
        val diaId = UUID.randomUUID()
        val gastoId = UUID.randomUUID()
        val cicloClientId = UUID.randomUUID().toString()

        criarBancoNaVersao(1).use { db ->
            db.execSQL(
                "INSERT INTO ciclo (id, clientId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, " +
                    "criadoEm, atualizadoEm) VALUES (?, ?, 'u1', '700', '42.37', '100', '13/11 - 19/11', 'Lisboa', 1, 1)",
                arrayOf(cicloId.toString(), cicloClientId),
            )
            db.execSQL(
                "INSERT INTO dia (id, cicloId, clientId, data, saldo, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, 'dia-1', 1784592000000, '57.63', 1, 1)",
                arrayOf(diaId.toString(), cicloId.toString()),
            )
            db.execSQL(
                "INSERT INTO gasto (id, diaId, clientId, valor, titulo, categoria, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, 'gasto-1', '42.37', 'Almoço', 'ALIMENTACAO', 1, 1)",
                arrayOf(gastoId.toString(), diaId.toString()),
            )
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(SoftSpendDatabase.VERSAO, banco.openHelper.writableDatabase.version)

            val ciclo = banco.cicloDao().buscar(cicloId, "u1")!!
            assertEquals(cicloClientId, ciclo.clientId)
            assertEquals(SyncStatus.PENDING, ciclo.syncStatus)
            assertEquals(BigDecimal("42.37"), ciclo.gastoTotal)
            assertEquals("BRL", ciclo.moeda)

            val dia = banco.diaDao().buscar(diaId, "u1")!!
            assertEquals("dia-1", dia.clientId)
            assertEquals(cicloId, dia.cicloId)
            assertEquals(SyncStatus.PENDING, dia.syncStatus)

            val gasto = banco.gastoDao().buscar(gastoId, "u1")!!
            assertEquals("gasto-1", gasto.clientId)
            assertEquals(BigDecimal("42.37"), gasto.valor)
            assertEquals(Categoria.ALIMENTACAO, gasto.categoria)
            assertEquals(SyncStatus.PENDING, gasto.syncStatus)
            assertNull(gasto.cotacao)
            assertNull(gasto.moedaOriginal)
            assertNull(gasto.valorOriginal)

            // O banco aberto continua gravável.
            val comMoeda = gasto.copy(moedaOriginal = "EUR", valorOriginal = BigDecimal("7"), cotacao = BigDecimal("6.0529"))
            assertTrue(banco.gastoDao().atualizar(comMoeda, "u1"))
            assertEquals(BigDecimal("6.0529"), banco.gastoDao().buscar(gastoId, "u1")!!.cotacao)
        } finally {
            banco.close()
        }
    }

    /**
     * Versão 1 → 2 (docs/fuso-horario.md §4.1, item 7): cada `dia.data` vira a
     * meia-noite UTC da data de calendário — a meia-noite de São Paulo
     * (03:00Z), a de Paris (22:00Z do dia anterior) e a meia-noite UTC dão as
     * três 00:00Z do dia 21/07 — e nada mais muda: viagem, gastos, status de
     * envio e `backendId` ficam como estavam (dia já enviado não volta a pendente).
     */
    @Test fun bancoV1AbreNoV2ComODiaEmUtc() = runTest {
        val cicloId = UUID.randomUUID()
        val diaSaoPaulo = UUID.randomUUID()
        val diaParis = UUID.randomUUID()
        val diaUtc = UUID.randomUUID()
        val gastoId = UUID.randomUUID()

        criarBancoNaVersao(1).use { db ->
            inserirViagemComTresDias(db, cicloId, diaSaoPaulo, diaParis, diaUtc, gastoId)
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(2, banco.openHelper.writableDatabase.version)
            val vinteEUm = Instant.parse("2026-07-21T00:00:00Z")
            for (id in listOf(diaSaoPaulo, diaParis, diaUtc)) {
                assertEquals(vinteEUm, banco.diaDao().buscar(id, "u1")!!.data)
            }
            // Os já enviados continuam enviados, com o id do servidor.
            val enviado = banco.diaDao().buscar(diaSaoPaulo, "u1")!!
            assertEquals(SyncStatus.SYNCED, enviado.syncStatus)
            assertEquals(41L, enviado.backendId)
            assertEquals(SyncStatus.SYNCED, banco.diaDao().buscar(diaParis, "u1")!!.syncStatus)
            assertEquals(SyncStatus.PENDING, banco.diaDao().buscar(diaUtc, "u1")!!.syncStatus)

            val ciclo = banco.cicloDao().buscar(cicloId, "u1")!!
            assertEquals("Paris", ciclo.titulo)
            assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
            val gasto = banco.gastoDao().buscar(gastoId, "u1")!!
            assertEquals(diaParis, gasto.diaId)
            assertEquals(BigDecimal("42.37"), gasto.valor)
            assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        } finally {
            banco.close()
        }
    }

    /** A migração aplicada de novo sobre o banco já migrado não muda nada (00:00Z fica 00:00Z). */
    @Test fun migracaoDoDiaEmUtcEIdempotente() {
        val cicloId = UUID.randomUUID()
        val ids = List(3) { UUID.randomUUID() }
        criarBancoNaVersao(1).use { db ->
            inserirViagemComTresDias(db, cicloId, ids[0], ids[1], ids[2], UUID.randomUUID())
        }
        BancoLocal.construir(contexto).close()

        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        fun datas(): List<Long> = SQLiteDatabase.openDatabase(arquivo.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT data FROM dia ORDER BY id", emptyArray<String>()).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }
        }
        val depoisDaPrimeira = datas()
        assertEquals(List(3) { 1784592000000L }, depoisDaPrimeira)

        // Roda a mesma Migration de novo, direto no arquivo já na versão 2.
        androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(contexto)
                .name(BancoLocal.NOME_ARQUIVO)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        ).use { helper -> MigracaoDiaEmUtc.migrate(helper.writableDatabase) }

        assertEquals(depoisDaPrimeira, datas())
    }

    /**
     * As 4 colunas de moeda do formato V2 do iOS estão no esquema exportado
     * (docs/paridade-android.md §6.2): `moeda` com padrão `'BRL'` na `ciclo`
     * e `moedaOriginal`/`valorOriginal`/`cotacao` na `gasto`. Guarda contra
     * tirar uma por engano — o que o iOS faz com o teste de fidelidade do V1
     * congelado.
     */
    @Test fun esquemaExportadoTemAsQuatroColunas() {
        val entidades = schema(1)["entities"]!!.jsonArray.map { it.jsonObject }
        fun coluna(tabela: String, nome: String) = entidades
            .single { it["tableName"]!!.jsonPrimitive.content == tabela }["fields"]!!.jsonArray
            .map { it.jsonObject }
            .firstOrNull { it["columnName"]!!.jsonPrimitive.content == nome }

        val moeda = coluna("ciclo", "moeda")
        assertNotNull("coluna ciclo.moeda no esquema", moeda)
        assertEquals("TEXT", moeda!!["affinity"]!!.jsonPrimitive.content)
        assertEquals(true, moeda["notNull"]!!.jsonPrimitive.boolean)
        assertEquals("'BRL'", moeda["defaultValue"]!!.jsonPrimitive.content)

        for (nome in listOf("moedaOriginal", "valorOriginal", "cotacao")) {
            val coluna = coluna("gasto", nome)
            assertNotNull("coluna gasto.$nome no esquema", coluna)
            assertEquals("TEXT", coluna!!["affinity"]!!.jsonPrimitive.content)
            assertNull("gasto.$nome é opcional (§6.1)", coluna["notNull"])
        }
    }

    // MARK: - Ajudantes

    /**
     * Uma viagem já enviada com 3 dias do formato da versão 1: a meia-noite de
     * 21/07 em São Paulo (03:00Z, enviado com `backendId` 41), em Paris
     * (20/07 22:00Z, enviado) e em UTC (00:00Z, pendente), e um gasto no de Paris.
     */
    private fun inserirViagemComTresDias(
        db: SQLiteDatabase,
        cicloId: UUID,
        diaSaoPaulo: UUID,
        diaParis: UUID,
        diaUtc: UUID,
        gastoId: UUID,
    ) {
        db.execSQL(
            "INSERT INTO ciclo (id, clientId, backendId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, " +
                "syncStatusRaw, criadoEm, atualizadoEm) VALUES (?, 'ciclo-1', 7, 'u1', '300', '42.37', '100', " +
                "'21/07 - 21/07', 'Paris', 'synced', 1, 1)",
            arrayOf(cicloId.toString()),
        )
        val dias = listOf(
            Triple(diaSaoPaulo, 1784602800000L, "41"), // 2026-07-21T03:00:00Z
            Triple(diaParis, 1784584800000L, "42"), // 2026-07-20T22:00:00Z
            Triple(diaUtc, 1784592000000L, null), // 2026-07-21T00:00:00Z
        )
        for ((id, data, backendId) in dias) {
            db.execSQL(
                "INSERT INTO dia (id, cicloId, clientId, backendId, data, saldo, syncStatusRaw, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, ?, ?, ?, '100', ?, 1, 1)",
                arrayOf(
                    id.toString(), cicloId.toString(), "dia-$id", backendId, data,
                    if (backendId == null) "pending" else "synced",
                ),
            )
        }
        db.execSQL(
            "INSERT INTO gasto (id, diaId, clientId, backendId, valor, titulo, categoria, syncStatusRaw, criadoEm, atualizadoEm) " +
                "VALUES (?, ?, 'gasto-1', 99, '42.37', 'Almoço', 'ALIMENTACAO', 'synced', 1, 1)",
            arrayOf(gastoId.toString(), diaParis.toString()),
        )
    }

    /** O JSON que o Room exportou para a [versao] (a pasta é o nome da classe do banco). */
    private fun arquivoDoSchema(versao: Int): File =
        File("schemas/${SoftSpendDatabase::class.java.name}/$versao.json")

    private fun schema(versao: Int): JsonObject =
        Json.parseToJsonElement(arquivoDoSchema(versao).readText()).jsonObject["database"]!!.jsonObject

    /**
     * Cria `softspend.db` só com o SQL do schema exportado da [versao]
     * (tabelas, índices e a `room_master_table` com o `identityHash`), como o
     * `MigrationTestHelper.createDatabase`.
     */
    private fun criarBancoNaVersao(versao: Int): SQLiteDatabase {
        val schema = schema(versao)
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        arquivo.parentFile!!.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(arquivo, null)
        db.execSQL("PRAGMA foreign_keys = ON")
        for (entidade in schema["entities"]!!.jsonArray.map { it.jsonObject }) {
            val tabela = entidade["tableName"]!!.jsonPrimitive.content
            db.execSQL(entidade["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", tabela))
            for (indice in entidade["indices"]?.jsonArray.orEmpty().map { it.jsonObject }) {
                db.execSQL(
                    indice["createSql"]!!.jsonPrimitive.content
                        .replace("\${TABLE_NAME}", tabela)
                        .replace("\${INDEX_NAME}", indice["name"]!!.jsonPrimitive.content),
                )
            }
        }
        for (consulta in schema["setupQueries"]!!.jsonArray) db.execSQL(consulta.jsonPrimitive.content)
        db.version = versao
        return db
    }
}
