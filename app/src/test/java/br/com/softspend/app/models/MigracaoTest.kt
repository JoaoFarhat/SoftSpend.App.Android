package br.com.softspend.app.models

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.math.BigDecimal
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
 * **Versão nova (2):** acrescentar a `Migration(1, 2)` em
 * `SoftSpendDatabase.MIGRACOES`, subir `VERSAO` e copiar o teste abaixo como
 * `bancoV1AbreNoV2SemPerderPendentes`: monta com `criarBancoNaVersao(1)`,
 * grava pendentes, abre com o [BancoLocal] e confere que nada se perdeu e os
 * campos novos têm o padrão.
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
     * gravável. Hoje (versão 1) prova que o JSON no Git é o das entidades;
     * na versão 2 vira o teste da `Migration(1, 2)`.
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
