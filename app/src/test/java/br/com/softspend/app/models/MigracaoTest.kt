package br.com.softspend.app.models

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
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
 * **Versão nova (7):** acrescentar a `Migration(6, 7)` em
 * `SoftSpendDatabase.MIGRACOES`, subir `VERSAO` e copiar o teste da 5 → 6
 * ([bancoV5AbreNaV6SemPerderNada]): monta com `criarBancoNaVersao(6)`, grava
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
     * Versão 1 → 2 → 3 (docs/fuso-horario.md §5): a meia-noite de São Paulo
     * (03:00Z), a de Paris (22:00Z do dia anterior) e a meia-noite UTC viram o
     * mesmo dia 21/07 — o dia que a pessoa via — e nada mais muda: viagem,
     * gastos, status de envio e `backendId` ficam como estavam (dia já
     * enviado não volta a pendente).
     */
    @Test fun bancoV1AbreNaVersaoAtualComODiaCerto() = runTest {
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
            assertEquals(SoftSpendDatabase.VERSAO, banco.openHelper.writableDatabase.version)
            for (id in listOf(diaSaoPaulo, diaParis, diaUtc)) {
                assertEquals(VINTE_E_UM, banco.diaDao().buscar(id, "u1")!!.data)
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

    /** A migração 1 → 2 aplicada duas vezes dá o mesmo resultado (00:00Z fica 00:00Z). */
    @Test fun migracaoDoDiaEmUtcEIdempotente() {
        val cicloId = UUID.randomUUID()
        val ids = List(3) { UUID.randomUUID() }
        criarBancoNaVersao(1).use { db ->
            inserirViagemComTresDias(db, cicloId, ids[0], ids[1], ids[2], UUID.randomUUID())
        }
        fun datas(): List<Long> = consultar("SELECT data FROM dia ORDER BY id") { it.getLong(0) }

        rodarMigracao(versaoDoArquivo = 1, MigracaoDiaEmUtc)
        val depoisDaPrimeira = datas()
        assertEquals(List(3) { VINTE_E_UM_UTC_MS }, depoisDaPrimeira)

        rodarMigracao(versaoDoArquivo = 1, MigracaoDiaEmUtc)
        assertEquals(depoisDaPrimeira, datas())
    }

    /**
     * Versão 2 → 3 (docs/fuso-horario.md §5): `dia.data` deixa de ser o
     * instante da meia-noite UTC e vira o texto `"yyyy-MM-dd"` da mesma data.
     * Uma meia-noite local que tenha sobrado (São Paulo 03:00Z, Paris 22:00Z)
     * também cai no dia certo. Nada mais muda: o gasto continua no dia dele (a
     * tabela é refeita sem a cascata levar os gastos), o status de envio e o
     * `backendId` ficam, e o banco continua gravável.
     */
    @Test fun bancoV2AbreNaV3ComODiaEmTexto() = runTest {
        val cicloId = UUID.randomUUID()
        val diaSaoPaulo = UUID.randomUUID()
        val diaParis = UUID.randomUUID()
        val diaUtc = UUID.randomUUID()
        val gastoId = UUID.randomUUID()

        criarBancoNaVersao(2).use { db ->
            inserirViagemComTresDias(db, cicloId, diaSaoPaulo, diaParis, diaUtc, gastoId)
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(SoftSpendDatabase.VERSAO, banco.openHelper.writableDatabase.version)
            for (id in listOf(diaSaoPaulo, diaParis, diaUtc)) {
                assertEquals(VINTE_E_UM, banco.diaDao().buscar(id, "u1")!!.data)
            }
            assertEquals(
                List(3) { "2026-07-21" },
                banco.openHelper.readableDatabase.query("SELECT data FROM dia").use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(0)) }
                },
            )
            val enviado = banco.diaDao().buscar(diaSaoPaulo, "u1")!!
            assertEquals(SyncStatus.SYNCED, enviado.syncStatus)
            assertEquals(41L, enviado.backendId)
            assertEquals(SyncStatus.PENDING, banco.diaDao().buscar(diaUtc, "u1")!!.syncStatus)

            val gasto = banco.gastoDao().buscar(gastoId, "u1")!!
            assertEquals(diaParis, gasto.diaId)
            assertNull(gasto.deletadoEm)
            assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
            assertEquals("Paris", banco.cicloDao().buscar(cicloId, "u1")!!.titulo)

            // Gravável: um dia novo entra e a ordem por data segue a do calendário.
            assertTrue(banco.diaDao().inserir(DiaSoftex(cicloId = cicloId, data = LocalDate.of(2026, 7, 9), saldo = BigDecimal.ONE), "u1"))
            assertEquals(LocalDate.of(2026, 7, 9), banco.diaDao().listarDaViagem(cicloId, "u1").first().data)
        } finally {
            banco.close()
        }
    }

    /**
     * Versão 3 → 4: o índice de `gasto.criadoEm` entra sem tocar nas linhas.
     * Um gasto pendente continua pendente, no dia dele, e o Room valida o
     * esquema inteiro ao abrir o banco.
     */
    @Test fun bancoV3AbreNaV4ComIndiceDeCriacao() = runTest {
        val cicloId = UUID.randomUUID()
        val diaId = UUID.randomUUID()
        val gastoId = UUID.randomUUID()

        criarBancoNaVersao(3).use { db ->
            db.execSQL(
                "INSERT INTO ciclo (id, clientId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, criadoEm, atualizadoEm) " +
                    "VALUES (?, 'ciclo-v3', 'u1', '700', '42.37', '100', '21/07 - 21/07', 'Lisboa', 1, 1)",
                arrayOf(cicloId.toString()),
            )
            db.execSQL(
                "INSERT INTO dia (id, cicloId, clientId, data, saldo, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, 'dia-v3', '2026-07-21', '100', 1, 1)",
                arrayOf(diaId.toString(), cicloId.toString()),
            )
            db.execSQL(
                "INSERT INTO gasto (id, diaId, clientId, valor, titulo, categoria, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, 'gasto-v3', '42.37', 'Almoço', 'ALIMENTACAO', 1700000000000, 1700000000000)",
                arrayOf(gastoId.toString(), diaId.toString()),
            )
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(SoftSpendDatabase.VERSAO, banco.openHelper.writableDatabase.version)
            val gasto = banco.gastoDao().buscar(gastoId, "u1")!!
            assertEquals(diaId, gasto.diaId)
            assertEquals(BigDecimal("42.37"), gasto.valor)
            assertEquals(SyncStatus.PENDING, gasto.syncStatus)
            assertEquals(LocalDate.of(2026, 7, 21), banco.diaDao().buscar(diaId, "u1")!!.data)

            val indices = banco.openHelper.readableDatabase.query("PRAGMA index_list(gasto)").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            assertTrue("index_gasto_criadoEm" in indices)
        } finally {
            banco.close()
        }
    }

    /**
     * Versão 4 → 6, pelas duas migrações (quem pagou e viagem compartilhada): um banco com gastos (um enviado, um
     * pendente e um apagado ainda não enviado) abre sem perder nenhum; todos
     * ficam "não informado" e sem marca a enviar, o status de envio e o
     * `backendId` não mudam, a viagem fica "dono" e sem membros, e os campos
     * novos das duas gravam juntos e voltam.
     */
    @Test fun bancoV4AbreNaV6ComQuemPagouVazio() = runTest {
        val cicloId = UUID.randomUUID()
        val diaId = UUID.randomUUID()
        val enviado = UUID.randomUUID()
        val pendente = UUID.randomUUID()
        val apagado = UUID.randomUUID()

        criarBancoNaVersao(4).use { db ->
            db.execSQL(
                "INSERT INTO ciclo (id, clientId, backendId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, " +
                    "syncStatusRaw, criadoEm, atualizadoEm) VALUES (?, 'ciclo-1', 7, 'u1', '300', '67.37', '100', " +
                    "'21/07 - 21/07', 'Paris', 'synced', 1, 1)",
                arrayOf(cicloId.toString()),
            )
            db.execSQL(
                "INSERT INTO dia (id, cicloId, clientId, backendId, data, saldo, syncStatusRaw, criadoEm, atualizadoEm) " +
                    "VALUES (?, ?, 'dia-1', 41, '2026-07-21', '32.63', 'synced', 1, 1)",
                arrayOf(diaId.toString(), cicloId.toString()),
            )
            val gastos = listOf(
                arrayOf<Any?>(enviado.toString(), "g-1", 99L, "42.37", "Almoço", "synced", null),
                arrayOf<Any?>(pendente.toString(), "g-2", null, "25", "Táxi", "pending", null),
                arrayOf<Any?>(apagado.toString(), "g-3", null, "10", "Café", "pending", 5L),
            )
            for (g in gastos) {
                db.execSQL(
                    "INSERT INTO gasto (id, diaId, clientId, backendId, valor, titulo, categoria, syncStatusRaw, " +
                        "criadoEm, atualizadoEm, deletadoEm) VALUES (?, ?, ?, ?, ?, ?, 'ALIMENTACAO', ?, 1, 1, ?)",
                    arrayOf(g[0], diaId.toString(), g[1], g[2], g[3], g[4], g[5], g[6]),
                )
            }
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(6, banco.openHelper.writableDatabase.version)
            val ciclo = banco.cicloDao().buscar(cicloId, "u1")!!
            assertEquals(PapelNaViagem.DONO, ciclo.papel)
            assertTrue(ciclo.membros.isEmpty())
            assertEquals(SyncStatus.SYNCED, ciclo.syncStatus)
            assertEquals(BigDecimal("67.37"), ciclo.gastoTotal)
            val lidos = banco.gastoDao().listarDoDia(diaId, "u1").associateBy { it.id }
            assertEquals(setOf(enviado, pendente, apagado), lidos.keys)
            for (gasto in lidos.values) {
                assertNull(gasto.pagoPor)
                assertNull(gasto.quemPagou)
                assertEquals(false, gasto.pagoPorMexido)
                assertNull(gasto.lancadoPor)
            }
            assertEquals(SyncStatus.SYNCED, lidos.getValue(enviado).syncStatus)
            assertEquals(99L, lidos.getValue(enviado).backendId)
            assertEquals(BigDecimal("42.37"), lidos.getValue(enviado).valor)
            assertEquals(SyncStatus.PENDING, lidos.getValue(pendente).syncStatus)
            assertNotNull(lidos.getValue(apagado).deletadoEm)
            assertEquals(diaId, lidos.getValue(enviado).diaId)

            // Gravável: os campos das duas funcionalidades entram e voltam juntos.
            val marcado = lidos.getValue(pendente)
                .copy(pagoPor = QuemPagou.PROPRIO.valorServidor, pagoPorMexido = true, lancadoPor = "u1")
            assertTrue(banco.gastoDao().atualizar(marcado, "u1"))
            val relido = banco.gastoDao().buscar(pendente, "u1")!!
            assertEquals(QuemPagou.PROPRIO, relido.quemPagou)
            assertEquals(true, relido.pagoPorMexido)
            assertEquals("u1", relido.lancadoPor)
        } finally {
            banco.close()
        }
    }

    /**
     * A migração 4 → 5 sozinha (o app abre sempre na versão atual, então aqui
     * ela roda direto no arquivo): só as duas colunas de quem pagou, na ordem
     * e no formato do `5.json`, sem perder o gasto. Rodar duas vezes não quebra
     * nem apaga a marca gravada no meio.
     */
    @Test fun migracaoDeQuemPagouChegaAoEsquemaV5EEIdempotente() {
        criarBancoNaVersao(4).use { db ->
            inserirViagemComTresDias(db, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        }

        rodarMigracao(versaoDoArquivo = 4, MigracaoQuemPagou)
        conferirColunas(versao = 5)
        assertEquals(
            listOf("42.37|99|synced|null|0"),
            consultar("SELECT valor, backendId, syncStatusRaw, pagoPor, pagoPorMexido FROM gasto", ::linha),
        )

        SQLiteDatabase.openDatabase(contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO).path, null, SQLiteDatabase.OPEN_READWRITE)
            .use { it.execSQL("UPDATE gasto SET pagoPor = 'PROPRIO', pagoPorMexido = 1") }
        rodarMigracao(versaoDoArquivo = 4, MigracaoQuemPagou)
        conferirColunas(versao = 5)
        assertEquals(listOf("PROPRIO|1"), consultar("SELECT pagoPor, pagoPorMexido FROM gasto", ::linha))
    }

    /**
     * Versão 5 → 6 (viagem compartilhada): só colunas novas. A viagem que já
     * estava no aparelho fica "dono" e sem membros, o gasto fica sem
     * `lancadoPor`, e nada mais muda — pendente continua pendente (com o erro
     * e o backoff que tinha), enviado continua enviado com o `backendId`, e o
     * banco continua gravável com os campos novos. Quem pagou (versão 5) fica
     * como estava, inclusive a marca ainda não enviada.
     */
    @Test fun bancoV5AbreNaV6SemPerderNada() = runTest {
        val cicloId = UUID.randomUUID()
        val diaSaoPaulo = UUID.randomUUID()
        val diaParis = UUID.randomUUID()
        val diaUtc = UUID.randomUUID()
        val gastoEnviado = UUID.randomUUID()
        val gastoPendente = UUID.randomUUID()

        criarBancoNaVersao(5).use { db ->
            db.execSQL(
                "INSERT INTO ciclo (id, clientId, backendId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, " +
                    "moeda, syncStatusRaw, syncError, tentativas, proximaTentativaEm, criadoEm, atualizadoEm) VALUES " +
                    "(?, 'ciclo-1', 7, 'u1', '300', '67.37', '100', '21/07 - 23/07', 'Paris', 'EUR', 'failed', " +
                    "'Sem conexão', 2, 1784600000000, 1, 1)",
                arrayOf(cicloId.toString()),
            )
            val dias = listOf(
                Triple(diaSaoPaulo, "2026-07-21", 41L),
                Triple(diaParis, "2026-07-22", 42L),
                Triple(diaUtc, "2026-07-23", null),
            )
            for ((id, data, backendId) in dias) {
                db.execSQL(
                    "INSERT INTO dia (id, cicloId, clientId, backendId, data, saldo, syncStatusRaw, criadoEm, atualizadoEm) " +
                        "VALUES (?, ?, ?, ?, ?, '100', ?, 1, 1)",
                    arrayOf(id.toString(), cicloId.toString(), "dia-$id", backendId, data, if (backendId == null) "pending" else "synced"),
                )
            }
            db.execSQL(
                "INSERT INTO gasto (id, diaId, clientId, backendId, valor, titulo, categoria, syncStatusRaw, criadoEm, atualizadoEm, " +
                    "moedaOriginal, valorOriginal, cotacao, pagoPor) VALUES (?, ?, 'gasto-1', 99, '42.37', 'Almoço', 'ALIMENTACAO', 'synced', 1, 1, " +
                    "'EUR', '7', '6.0529', 'EMPRESA')",
                arrayOf(gastoEnviado.toString(), diaParis.toString()),
            )
            db.execSQL(
                "INSERT INTO gasto (id, diaId, clientId, valor, titulo, categoria, syncStatusRaw, deletadoEm, criadoEm, atualizadoEm, " +
                    "pagoPor, pagoPorMexido) VALUES (?, ?, 'gasto-2', '25', 'Táxi', 'TRANSPORTE', 'pending', 5, 1, 1, 'PROPRIO', 1)",
                arrayOf(gastoPendente.toString(), diaUtc.toString()),
            )
        }

        val banco = BancoLocal.construir(contexto)
        try {
            assertEquals(6, banco.openHelper.writableDatabase.version)

            val ciclo = banco.cicloDao().buscar(cicloId, "u1")!!
            assertEquals(PapelNaViagem.DONO, ciclo.papel)
            assertTrue(ciclo.membros.isEmpty())
            assertEquals(7L, ciclo.backendId)
            assertEquals("EUR", ciclo.moeda)
            assertEquals(BigDecimal("67.37"), ciclo.gastoTotal)
            assertEquals(SyncStatus.FAILED, ciclo.syncStatus)
            assertEquals("Sem conexão", ciclo.syncError)
            assertEquals(2, ciclo.tentativas)
            assertEquals(1784600000000L, ciclo.proximaTentativaEm?.toEpochMilli())

            assertEquals(3, banco.diaDao().listarDaViagem(cicloId, "u1").size)
            assertEquals(SyncStatus.SYNCED, banco.diaDao().buscar(diaSaoPaulo, "u1")!!.syncStatus)
            assertEquals(42L, banco.diaDao().buscar(diaParis, "u1")!!.backendId)
            assertEquals(SyncStatus.PENDING, banco.diaDao().buscar(diaUtc, "u1")!!.syncStatus)

            val enviado = banco.gastoDao().buscar(gastoEnviado, "u1")!!
            assertNull(enviado.lancadoPor)
            assertEquals(QuemPagou.EMPRESA, enviado.quemPagou)
            assertEquals(false, enviado.pagoPorMexido)
            assertEquals(99L, enviado.backendId)
            assertEquals(SyncStatus.SYNCED, enviado.syncStatus)
            assertEquals(BigDecimal("6.0529"), enviado.cotacao)
            val pendente = banco.gastoDao().buscar(gastoPendente, "u1")!!
            assertNull(pendente.lancadoPor)
            assertEquals(QuemPagou.PROPRIO, pendente.quemPagou)
            assertEquals(true, pendente.pagoPorMexido)
            assertEquals(SyncStatus.PENDING, pendente.syncStatus)
            assertEquals(5L, pendente.deletadoEm?.toEpochMilli())
            assertEquals(Categoria.TRANSPORTE, pendente.categoria)

            // Gravável com os campos novos.
            val membros = listOf(MembroDaViagem("u-dono", "ana", PapelNaViagem.DONO), MembroDaViagem("u1", "bia", PapelNaViagem.CONVIDADO))
            assertTrue(banco.cicloDao().atualizar(ciclo.copy(papel = PapelNaViagem.CONVIDADO, membros = membros), "u1"))
            assertTrue(banco.gastoDao().atualizar(enviado.copy(lancadoPor = "u-dono"), "u1"))
            val relido = banco.cicloDao().buscar(cicloId, "u1")!!
            assertTrue(relido.ehConvidado)
            assertEquals(membros, relido.membros)
            assertEquals("u-dono", banco.gastoDao().buscar(gastoEnviado, "u1")!!.lancadoPor)
        } finally {
            banco.close()
        }
    }

    /** A migração 5 → 6 rodada duas vezes não quebra nem cria coluna repetida. */
    @Test fun migracaoDaViagemCompartilhadaEIdempotente() {
        criarBancoNaVersao(5).close()

        rodarMigracao(versaoDoArquivo = 5, MigracaoViagemCompartilhada)
        rodarMigracao(versaoDoArquivo = 5, MigracaoViagemCompartilhada)
        conferirColunas(versao = 6)

        val colunasDoCiclo = consultar("PRAGMA table_info(ciclo)") { it.getString(it.getColumnIndexOrThrow("name")) }
        assertEquals(1, colunasDoCiclo.count { it == "papel" })
        assertEquals(1, colunasDoCiclo.count { it == "membros" })
        val colunasDoGasto = consultar("PRAGMA table_info(gasto)") { it.getString(it.getColumnIndexOrThrow("name")) }
        assertEquals(1, colunasDoGasto.count { it == "lancadoPor" })
    }

    /**
     * O esquema exportado da versão 5 tem só quem pagou; o da 6 tem também as
     * três colunas da viagem compartilhada, com os padrões da migração.
     */
    @Test fun esquemaV6TemAsColunasDaViagemCompartilhada() {
        assertEquals(listOf("pagoPor", "pagoPorMexido"), colunasDoSchema(5, "gasto") - colunasDoSchema(4, "gasto").toSet())
        assertEquals(colunasDoSchema(4, "ciclo"), colunasDoSchema(5, "ciclo"))
        assertEquals(listOf("lancadoPor"), colunasDoSchema(6, "gasto") - colunasDoSchema(5, "gasto").toSet())
        assertEquals(listOf("papel", "membros"), colunasDoSchema(6, "ciclo") - colunasDoSchema(5, "ciclo").toSet())

        val entidades = schema(6)["entities"]!!.jsonArray.map { it.jsonObject }
        fun coluna(tabela: String, nome: String) = entidades
            .single { it["tableName"]!!.jsonPrimitive.content == tabela }["fields"]!!.jsonArray
            .map { it.jsonObject }
            .firstOrNull { it["columnName"]!!.jsonPrimitive.content == nome }

        assertEquals("'dono'", coluna("ciclo", "papel")!!["defaultValue"]!!.jsonPrimitive.content)
        assertEquals("'[]'", coluna("ciclo", "membros")!!["defaultValue"]!!.jsonPrimitive.content)
        val lancadoPor = coluna("gasto", "lancadoPor")
        assertNotNull(lancadoPor)
        assertNull(lancadoPor!!["notNull"])
    }

    /**
     * Refazer a tabela `dia` com as chaves estrangeiras ligadas levaria os
     * gastos pela cascata: a migração 2 → 3 recusa antes de mexer em qualquer
     * coisa (o banco vai para a quarentena inteiro, sem perder linha).
     */
    @Test fun migracaoDoDiaEmTextoRecusaComChavesEstrangeirasLigadas() {
        val gastoId = UUID.randomUUID()
        criarBancoNaVersao(2).use { db ->
            inserirViagemComTresDias(db, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), gastoId)
        }
        val erro = runCatching {
            rodarMigracao(versaoDoArquivo = 2, MigracaoDiaEmTexto, chavesEstrangeiras = true)
        }.exceptionOrNull()
        assertTrue("esperava IllegalStateException, veio $erro", erro is IllegalStateException)
        assertEquals(listOf(gastoId.toString()), consultar("SELECT id FROM gasto") { it.getString(0) })
        assertEquals(3, consultar("SELECT data FROM dia") { it.getLong(0) }.size)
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

    /**
     * Roda a [migracao] direto no `softspend.db` (sem o Room), com o arquivo
     * já na [versaoDoArquivo]. [chavesEstrangeiras] liga o `PRAGMA
     * foreign_keys` antes, para o teste da trava da 2 → 3.
     */
    private fun rodarMigracao(versaoDoArquivo: Int, migracao: Migration, chavesEstrangeiras: Boolean = false) {
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(contexto)
                .name(BancoLocal.NOME_ARQUIVO)
                .callback(object : SupportSQLiteOpenHelper.Callback(versaoDoArquivo) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        ).use { helper ->
            val db = helper.writableDatabase
            if (chavesEstrangeiras) db.execSQL("PRAGMA foreign_keys = ON")
            migracao.migrate(db)
        }
    }

    /** As linhas de [sql] no `softspend.db`, lidas com [ler]. */
    private fun <T> consultar(sql: String, ler: (Cursor) -> T): List<T> {
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        return SQLiteDatabase.openDatabase(arquivo.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(sql, emptyArray<String>()).use { c -> buildList { while (c.moveToNext()) add(ler(c)) } }
        }
    }

    /** A linha atual do cursor, com as colunas separadas por `|`. */
    private fun linha(cursor: Cursor): String = (0 until cursor.columnCount).joinToString("|") { cursor.getString(it) ?: "null" }

    /** Os nomes das colunas da [tabela] no schema exportado da [versao], na ordem. */
    private fun colunasDoSchema(versao: Int, tabela: String): List<String> =
        schema(versao)["entities"]!!.jsonArray.map { it.jsonObject }
            .single { it["tableName"]!!.jsonPrimitive.content == tabela }["fields"]!!.jsonArray
            .map { it.jsonObject["columnName"]!!.jsonPrimitive.content }

    /** As tabelas do `softspend.db` têm exatamente as colunas do schema exportado da [versao], sem repetir nem sobrar. */
    private fun conferirColunas(versao: Int) {
        for (tabela in listOf("ciclo", "dia", "gasto")) {
            val noArquivo = consultar("PRAGMA table_info($tabela)") { it.getString(it.getColumnIndexOrThrow("name")) }
            assertEquals("colunas de $tabela na versão $versao", colunasDoSchema(versao, tabela), noArquivo)
        }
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

    private companion object {
        val VINTE_E_UM: LocalDate = LocalDate.of(2026, 7, 21)
        const val VINTE_E_UM_UTC_MS = 1784592000000L // 2026-07-21T00:00:00Z
    }
}
