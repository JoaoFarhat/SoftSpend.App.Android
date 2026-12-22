package br.com.softspend.app.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O formato do banco (docs/sync-android.md §2 e §8.1; `MigracaoV2Tests` do
 * iOS): versão, nomes de tabela, tipos de coluna, chaves estrangeiras com
 * cascata, índices, conversores (decimal, data, UUID, blob), enums que não
 * quebram com valor desconhecido e DAOs que só enxergam o dono.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class SoftSpendSchemaTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco = bancoEmMemoria(contexto)

    @After fun fechar() = banco.close()

    // MARK: - Versão, tabelas, colunas

    /** `instalacaoNovaAbreDiretoNoV2` do iOS: instalação nova abre direto na versão atual, no arquivo de verdade. */
    @Test fun instalacaoNovaAbreDiretoNaVersaoAtual() = runTest {
        val noArquivo = BancoLocal.construir(contexto)
        try {
            assertEquals(SoftSpendDatabase.VERSAO, noArquivo.openHelper.writableDatabase.version)
            assertEquals(5, SoftSpendDatabase.VERSAO)
            assertTrue(contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO).exists())

            val ciclo = CicloSoftex(
                userId = "u1", valorTotal = BigDecimal("100"), gastoTotal = BigDecimal.ZERO,
                diaria = BigDecimal("50"), periodo = "01/12 - 02/12", titulo = "Recife",
            )
            assertTrue(noArquivo.cicloDao().inserir(ciclo, "u1"))
            assertEquals("BRL", noArquivo.cicloDao().buscar(ciclo.id, "u1")?.moeda)
        } finally {
            noArquivo.close()
        }
    }

    /** `entidadesDoV1TemONomeDoBanco` do iOS: as entidades têm os nomes de tabela do documento. */
    @Test fun entidadesTemOsNomesDeTabelaEsperados() {
        val tabelas = mutableSetOf<String>()
        banco.openHelper.writableDatabase.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT IN ('room_master_table', 'android_metadata', 'sqlite_sequence')",
        ).use { cursor -> while (cursor.moveToNext()) tabelas += cursor.getString(0) }

        assertEquals(setOf("ciclo", "dia", "gasto"), tabelas)
    }

    /** Os tipos do §2.1: decimal em TEXT (nunca REAL), data em INTEGER, blob em BLOB. */
    @Test fun colunasTemOsTiposDoDocumento() {
        val ciclo = tiposDasColunas("ciclo")
        assertEquals("TEXT", ciclo["id"])
        assertEquals("TEXT", ciclo["clientId"])
        assertEquals("INTEGER", ciclo["backendId"])
        assertEquals("TEXT", ciclo["userId"])
        assertEquals("TEXT", ciclo["valorTotal"])
        assertEquals("TEXT", ciclo["gastoTotal"])
        assertEquals("TEXT", ciclo["diaria"])
        assertEquals("TEXT", ciclo["moeda"])
        assertEquals("TEXT", ciclo["syncStatusRaw"])
        assertEquals("INTEGER", ciclo["tentativas"])
        assertEquals("INTEGER", ciclo["proximaTentativaEm"])
        assertEquals("INTEGER", ciclo["criadoEm"])
        assertEquals("INTEGER", ciclo["deletadoEm"])

        val dia = tiposDasColunas("dia")
        assertEquals("TEXT", dia["cicloId"])
        // O dia da viagem é a data de calendário em texto "yyyy-MM-dd" (docs/fuso-horario.md §3).
        assertEquals("TEXT", dia["data"])
        assertEquals("TEXT", dia["saldo"])

        val gasto = tiposDasColunas("gasto")
        assertEquals("TEXT", gasto["diaId"])
        assertEquals("TEXT", gasto["valor"])
        assertEquals("TEXT", gasto["categoria"])
        assertEquals("BLOB", gasto["comprovanteDataCriptografado"])
        assertEquals("INTEGER", gasto["comprovanteParaRemover"])
        assertEquals("TEXT", gasto["openFinanceStatusRaw"])
        assertEquals("TEXT", gasto["openFinanceTransactionAmount"])
        assertEquals("INTEGER", gasto["openFinanceTransactionDate"])
        assertEquals("INTEGER", gasto["openFinanceMatchConfirmed"])
        assertEquals("TEXT", gasto["valorOriginal"])
        assertEquals("TEXT", gasto["cotacao"])

        for (tabela in listOf("ciclo", "dia", "gasto")) {
            assertFalse("REAL em $tabela", tiposDasColunas(tabela).containsValue("REAL"))
        }
    }

    /** Os padrões das colunas valem também para quem grava sem passar pela entidade (como uma migração). */
    @Test fun padroesDasColunasSaoOsDoIos() {
        val id = UUID.randomUUID().toString()
        banco.openHelper.writableDatabase.execSQL(
            "INSERT INTO ciclo (id, clientId, userId, valorTotal, gastoTotal, diaria, periodo, titulo, " +
                "criadoEm, atualizadoEm) VALUES ('$id', 'c', 'u1', '1', '0', '1', 'p', 't', 0, 0)",
        )
        assertEquals("BRL", banco.lerTexto("SELECT moeda FROM ciclo"))
        assertEquals("pending", banco.lerTexto("SELECT syncStatusRaw FROM ciclo"))
        assertEquals("0", banco.lerTexto("SELECT tentativas FROM ciclo"))

        val diaId = UUID.randomUUID().toString()
        banco.openHelper.writableDatabase.execSQL(
            "INSERT INTO dia (id, cicloId, clientId, data, saldo, criadoEm, atualizadoEm) " +
                "VALUES ('$diaId', '$id', 'd', '2026-07-21', '1', 0, 0)",
        )
        banco.openHelper.writableDatabase.execSQL(
            "INSERT INTO gasto (id, diaId, clientId, valor, titulo, categoria, criadoEm, atualizadoEm) " +
                "VALUES ('${UUID.randomUUID()}', '$diaId', 'g', '1', 't', 'OUTROS', 0, 0)",
        )
        assertEquals("image/jpeg", banco.lerTexto("SELECT comprovanteMime FROM gasto"))
        assertEquals("0", banco.lerTexto("SELECT comprovanteParaRemover FROM gasto"))
        assertEquals("PENDENTE", banco.lerTexto("SELECT openFinanceStatusRaw FROM gasto"))
        assertEquals("0", banco.lerTexto("SELECT openFinanceMatchConfirmed FROM gasto"))
        assertEquals("pending", banco.lerTexto("SELECT syncStatusRaw FROM gasto"))
    }

    /** §2.3 e §2.4: dia → ciclo e gasto → dia com `ON DELETE CASCADE`. */
    @Test fun chavesEstrangeirasComCascata() {
        assertEquals(listOf("ciclo|cicloId|id|CASCADE"), chavesEstrangeiras("dia"))
        assertEquals(listOf("dia|diaId|id|CASCADE"), chavesEstrangeiras("gasto"))
        assertEquals(emptyList<String>(), chavesEstrangeiras("ciclo"))
    }

    /** §2.6: os índices do documento, nenhum único (o `clientId` não é único de propósito). */
    @Test fun indicesDoDocumento() {
        assertEquals(
            mapOf(
                "index_ciclo_userId_syncStatusRaw" to false,
                "index_ciclo_clientId" to false,
                "index_ciclo_backendId" to false,
            ),
            indices("ciclo"),
        )
        assertEquals(
            mapOf("index_dia_cicloId" to false, "index_dia_clientId" to false, "index_dia_backendId" to false),
            indices("dia"),
        )
        assertEquals(
            mapOf(
                "index_gasto_diaId" to false,
                "index_gasto_clientId" to false,
                "index_gasto_backendId" to false,
                "index_gasto_criadoEm" to false,
            ),
            indices("gasto"),
        )
    }

    // MARK: - Cascata

    /** Apagar a linha da viagem leva os dias e os gastos dela; a do outro usuário fica. */
    @Test fun apagarCicloApagaDiasEGastos() = runTest {
        val viagem = banco.semearViagem("u1")
        banco.semearViagem("u2")

        assertEquals(1, banco.cicloDao().apagar(viagem.ciclo.id, "u1"))

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
        assertNull(banco.diaDao().buscar(viagem.dia.id, "u1"))
        assertNull(banco.gastoDao().buscar(viagem.gasto.id, "u1"))
    }

    @Test fun apagarDiaApagaOsGastosDele() = runTest {
        val viagem = banco.semearViagem("u1")

        assertEquals(1, banco.diaDao().apagar(viagem.dia.id, "u1"))

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(0, banco.contar("dia"))
        assertEquals(0, banco.contar("gasto"))
    }

    // MARK: - Conversores

    /** Decimal em TEXT com `toPlainString()`: `0.1 + 0.2` fica `0.3` e `1.10` volta `1.10` (escala inteira). */
    @Test fun decimaisFazemIdaEVoltaSemPerderCasas() = runTest {
        val soma = BigDecimal("0.1").add(BigDecimal("0.2"))
        val viagem = banco.semearViagem("u1", valor = BigDecimal("1.10"))
        val ciclo = viagem.ciclo.copy(
            valorTotal = soma,
            diaria = BigDecimal("12345678901234567890.123456789"),
        )
        assertTrue(banco.cicloDao().atualizar(ciclo, "u1"))

        val lido = banco.cicloDao().buscar(ciclo.id, "u1")!!
        assertEquals(BigDecimal("0.3"), lido.valorTotal)
        assertEquals("0.3", banco.lerTexto("SELECT valorTotal FROM ciclo"))
        assertEquals(BigDecimal("12345678901234567890.123456789"), lido.diaria)

        val gasto = banco.gastoDao().buscar(viagem.gasto.id, "u1")!!
        // `equals` do BigDecimal compara a escala: só passa se `1.10` voltou `1.10`, não `1.1`.
        assertEquals(BigDecimal("1.10"), gasto.valor)
        assertEquals("1.10", gasto.valor.toPlainString())
        assertEquals("1.10", banco.lerTexto("SELECT valor FROM gasto"))
        assertEquals("TEXT", banco.lerTexto("SELECT typeof(valor) FROM gasto")?.uppercase())
    }

    /** Sem notação científica no banco: `1E+3` vira `1000` e `1E-8` vira `0.00000001`. */
    @Test fun decimalNaoViraNotacaoCientifica() = runTest {
        val viagem = banco.semearViagem("u1", valor = BigDecimal("1E+3"))
        assertTrue(
            banco.gastoDao().atualizar(viagem.gasto.copy(cotacao = BigDecimal("1E-8")), "u1"),
        )

        assertEquals("1000", banco.lerTexto("SELECT valor FROM gasto"))
        assertEquals("0.00000001", banco.lerTexto("SELECT cotacao FROM gasto"))
        val lido = banco.gastoDao().buscar(viagem.gasto.id, "u1")!!
        assertEquals(0, lido.valor.compareTo(BigDecimal("1000")))
        assertEquals(0, lido.cotacao!!.compareTo(BigDecimal("0.00000001")))
    }

    /** Datas em INTEGER, milissegundos UTC: o número no banco é o `toEpochMilli` e volta igual. */
    @Test fun datasEmMilissegundosUtc() = runTest {
        val instante = Instant.parse("2026-07-21T01:30:00.123Z")
        val viagem = banco.semearViagem("u1")
        assertTrue(
            banco.cicloDao().atualizar(
                viagem.ciclo.copy(proximaTentativaEm = instante, deletadoEm = instante),
                "u1",
            ),
        )

        assertEquals("1784597400123", banco.lerTexto("SELECT proximaTentativaEm FROM ciclo"))
        val lido = banco.cicloDao().buscar(viagem.ciclo.id, "u1")!!
        assertEquals(instante, lido.proximaTentativaEm)
        assertEquals(instante, lido.deletadoEm)
    }

    /** O dia da viagem em TEXT `"yyyy-MM-dd"`, sem fuso: volta a mesma data, e a ordem do texto é a das datas. */
    @Test fun diaDaViagemEmTextoSemFuso() = runTest {
        val viagem = banco.semearViagem("u1")
        assertEquals("2026-11-13", banco.lerTexto("SELECT data FROM dia"))
        assertEquals("text", banco.lerTexto("SELECT typeof(data) FROM dia"))
        assertEquals(LocalDate.of(2026, 11, 13), banco.diaDao().buscar(viagem.dia.id, "u1")!!.data)

        // Um dia de outro mês e outro ano: o `ORDER BY dia.data` (texto) segue o calendário.
        for (data in listOf(LocalDate.of(2027, 1, 2), LocalDate.of(2026, 9, 30))) {
            assertTrue(banco.diaDao().inserir(DiaSoftex(cicloId = viagem.ciclo.id, data = data, saldo = BigDecimal.ONE), "u1"))
        }
        assertEquals(
            listOf(LocalDate.of(2026, 9, 30), LocalDate.of(2026, 11, 13), LocalDate.of(2027, 1, 2)),
            banco.diaDao().listarDaViagem(viagem.ciclo.id, "u1").map { it.data },
        )
    }

    /** UUID em TEXT minúsculo. */
    @Test fun uuidEmTextoMinusculo() = runTest {
        val viagem = banco.semearViagem("u1")
        val texto = banco.lerTexto("SELECT id FROM ciclo")!!
        assertEquals(viagem.ciclo.id.toString(), texto)
        assertEquals(texto.lowercase(), texto)
        assertEquals(viagem.ciclo.id.toString(), banco.lerTexto("SELECT cicloId FROM dia"))
    }

    /** O blob do comprovante volta com os mesmos bytes, e a igualdade é pelo conteúdo (não pela referência). */
    @Test fun comprovanteVoltaIgualEComparaPeloConteudo() = runTest {
        val viagem = banco.semearViagem("u1")

        val lido = banco.gastoDao().buscar(viagem.gasto.id, "u1")!!
        assertEquals(ComprovanteCifrado(byteArrayOf(1, 2, 3)), lido.comprovanteDataCriptografado)
        assertEquals(viagem.gasto, lido)
        assertNotEquals(ComprovanteCifrado(byteArrayOf(1, 2, 4)), lido.comprovanteDataCriptografado)
        assertFalse(lido.comprovanteDataCriptografado.toString().contains("1, 2, 3"))
    }

    /** Enum com valor desconhecido não derruba a leitura e o texto original fica no banco. */
    @Test fun valorDesconhecidoNaoDerrubaALeitura() = runTest {
        val viagem = banco.semearViagem("u1")
        val db = banco.openHelper.writableDatabase
        db.execSQL("UPDATE ciclo SET syncStatusRaw = 'arquivado'")
        db.execSQL("UPDATE dia SET syncStatusRaw = 'arquivado'")
        db.execSQL("UPDATE gasto SET categoria = 'VIAGEM', syncStatusRaw = 'arquivado', openFinanceStatusRaw = 'NOVO'")

        val ciclo = banco.cicloDao().buscar(viagem.ciclo.id, "u1")!!
        val dia = banco.diaDao().buscar(viagem.dia.id, "u1")!!
        val gasto = banco.gastoDao().buscar(viagem.gasto.id, "u1")!!

        assertEquals(SyncStatus.PENDING, ciclo.syncStatus)
        assertEquals(SyncStatus.PENDING, dia.syncStatus)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        assertEquals(Categoria.OUTROS, gasto.categoria)
        assertEquals(OpenFinanceMatchStatus.PENDENTE, gasto.openFinanceStatus)
        assertEquals("VIAGEM", gasto.categoriaRaw)
        assertEquals("arquivado", gasto.syncStatusRaw)
        assertEquals("NOVO", gasto.openFinanceStatusRaw)

        // Regravar a linha não perde o texto que este app não conhece.
        assertTrue(banco.gastoDao().atualizar(gasto.copy(titulo = "Outro"), "u1"))
        assertEquals("VIAGEM", banco.lerTexto("SELECT categoria FROM gasto"))
    }

    @Test fun enumsTemOsValoresDoIos() {
        assertEquals(
            listOf("ALIMENTACAO", "TRANSPORTE", "LAZER", "COMPRAS", "OUTROS"),
            Categoria.entries.map { it.valorServidor },
        )
        assertEquals(listOf("pending", "syncing", "synced", "failed"), SyncStatus.entries.map { it.valor })
        assertEquals(
            listOf("PENDENTE", "AUTO_MATCHED", "REVIEW", "CONFIRMED"),
            OpenFinanceMatchStatus.entries.map { it.valor },
        )
        assertEquals(Categoria.LAZER, Categoria.deValorServidor("LAZER"))
        assertNull(Categoria.deValorServidor("lazer"))
        assertEquals(SyncStatus.SYNCED, SyncStatus.deValor("synced"))
    }

    // MARK: - Filtro por usuário

    /** Nenhum DAO enxerga ou grava dado de outra conta. */
    @Test fun daosSoEnxergamODono() = runTest {
        val viagem = banco.semearViagem("u1")

        assertNull(banco.cicloDao().buscar(viagem.ciclo.id, "u2"))
        assertNull(banco.diaDao().buscar(viagem.dia.id, "u2"))
        assertNull(banco.gastoDao().buscar(viagem.gasto.id, "u2"))
        assertEquals(emptyList<CicloSoftex>(), banco.cicloDao().listar("u2"))
        assertEquals(emptyList<DiaSoftex>(), banco.diaDao().listarDaViagem(viagem.ciclo.id, "u2"))
        assertEquals(emptyList<GastosDia>(), banco.gastoDao().listarDoDia(viagem.dia.id, "u2"))
        assertEquals(listOf(viagem.ciclo), banco.cicloDao().listar("u1"))
        assertEquals(listOf(viagem.dia), banco.diaDao().listarDaViagem(viagem.ciclo.id, "u1"))
        assertEquals(listOf(viagem.gasto), banco.gastoDao().listarDoDia(viagem.dia.id, "u1"))

        // Escrita com o login de outra conta: nada grava.
        assertFalse(banco.cicloDao().atualizar(viagem.ciclo.copy(titulo = "X"), "u2"))
        assertFalse(banco.cicloDao().atualizar(viagem.ciclo.copy(userId = "u2"), "u1"))
        assertFalse(banco.cicloDao().inserir(viagem.ciclo.copy(id = UUID.randomUUID()), "u2"))
        assertFalse(banco.diaDao().inserir(viagem.dia.copy(id = UUID.randomUUID()), "u2"))
        assertFalse(banco.diaDao().atualizar(viagem.dia.copy(saldo = BigDecimal.ONE), "u2"))
        assertFalse(banco.gastoDao().inserir(viagem.gasto.copy(id = UUID.randomUUID()), "u2"))
        assertFalse(banco.gastoDao().atualizar(viagem.gasto.copy(titulo = "X"), "u2"))
        assertEquals(0, banco.cicloDao().apagar(viagem.ciclo.id, "u2"))
        assertEquals(0, banco.diaDao().apagar(viagem.dia.id, "u2"))
        assertEquals(0, banco.gastoDao().apagar(viagem.gasto.id, "u2"))

        // Mover o gasto para um dia de outra conta também não grava.
        val outra = banco.semearViagem("u2")
        assertFalse(banco.gastoDao().atualizar(viagem.gasto.copy(diaId = outra.dia.id), "u1"))

        assertEquals(viagem.ciclo, banco.cicloDao().buscar(viagem.ciclo.id, "u1"))
        assertEquals(viagem.dia, banco.diaDao().buscar(viagem.dia.id, "u1"))
        assertEquals(viagem.gasto, banco.gastoDao().buscar(viagem.gasto.id, "u1"))
        assertEquals(2, banco.contar("ciclo"))
    }

    // MARK: - Ajudantes

    private fun tiposDasColunas(tabela: String): Map<String, String> {
        val tipos = mutableMapOf<String, String>()
        banco.openHelper.writableDatabase.query("PRAGMA table_info(`$tabela`)").use { cursor ->
            val nome = cursor.getColumnIndexOrThrow("name")
            val tipo = cursor.getColumnIndexOrThrow("type")
            while (cursor.moveToNext()) tipos[cursor.getString(nome)] = cursor.getString(tipo)
        }
        return tipos
    }

    private fun chavesEstrangeiras(tabela: String): List<String> {
        val chaves = mutableListOf<String>()
        banco.openHelper.writableDatabase.query("PRAGMA foreign_key_list(`$tabela`)").use { cursor ->
            while (cursor.moveToNext()) {
                chaves += listOf("table", "from", "to", "on_delete")
                    .joinToString("|") { cursor.getString(cursor.getColumnIndexOrThrow(it)) }
            }
        }
        return chaves
    }

    private fun indices(tabela: String): Map<String, Boolean> {
        val indices = mutableMapOf<String, Boolean>()
        banco.openHelper.writableDatabase.query("PRAGMA index_list(`$tabela`)").use { cursor ->
            val nome = cursor.getColumnIndexOrThrow("name")
            val unico = cursor.getColumnIndexOrThrow("unique")
            while (cursor.moveToNext()) {
                val n = cursor.getString(nome)
                // O índice automático da chave primária TEXT não é dos que o documento pede.
                if (!n.startsWith("sqlite_autoindex_")) indices[n] = cursor.getInt(unico) == 1
            }
        }
        return indices
    }
}
