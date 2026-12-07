package br.com.softspend.app.models

import android.content.Context
import androidx.room.Room
import java.math.BigDecimal
import java.time.Instant

// Ferramentas dos testes do banco: banco em memória, uma viagem com um dia e
// um gasto, e contagem crua por tabela (sem passar pelos DAOs, que filtram
// por `userId`).

internal fun bancoEmMemoria(contexto: Context): SoftSpendDatabase =
    Room.inMemoryDatabaseBuilder(contexto, SoftSpendDatabase::class.java).build()

internal data class ViagemDeTeste(val ciclo: CicloSoftex, val dia: DiaSoftex, val gasto: GastosDia)

/** Viagem → dia → gasto de [userId], com um comprovante cifrado no gasto (o blob mora na linha do gasto). */
internal suspend fun SoftSpendDatabase.semearViagem(
    userId: String,
    valor: BigDecimal = BigDecimal("30"),
): ViagemDeTeste {
    val ciclo = CicloSoftex(
        userId = userId,
        valorTotal = BigDecimal("700"),
        gastoTotal = valor,
        diaria = BigDecimal("100"),
        periodo = "13/11 - 15/11",
        titulo = "Cuiabá, MT",
    )
    check(cicloDao().inserir(ciclo, userId))
    val dia = DiaSoftex(
        cicloId = ciclo.id,
        data = Instant.parse("2026-11-13T03:00:00Z"),
        saldo = BigDecimal("100").subtract(valor),
    )
    check(diaDao().inserir(dia, userId))
    val gasto = GastosDia(diaId = dia.id, valor = valor, titulo = "Padaria", categoria = Categoria.ALIMENTACAO)
        .copy(comprovanteDataCriptografado = ComprovanteCifrado(byteArrayOf(1, 2, 3)))
    check(gastoDao().inserir(gasto, userId))
    return ViagemDeTeste(ciclo, dia, gasto)
}

/** Linhas da [tabela], de todos os usuários. */
internal fun SoftSpendDatabase.contar(tabela: String): Int =
    openHelper.writableDatabase.query("SELECT COUNT(*) FROM $tabela").use { cursor ->
        cursor.moveToFirst()
        cursor.getInt(0)
    }

/** O primeiro valor da primeira linha de [sql], como texto. */
internal fun SoftSpendDatabase.lerTexto(sql: String): String? =
    openHelper.writableDatabase.query(sql).use { cursor ->
        cursor.moveToFirst()
        cursor.getString(0)
    }
