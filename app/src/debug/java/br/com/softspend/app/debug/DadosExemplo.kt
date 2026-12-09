package br.com.softspend.app.debug

import androidx.room.withTransaction
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.services.DiaDoCalendario
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * A viagem inventada das capturas (`Debug/DadosExemplo.swift` do iOS): nunca
 * é um usuário, endereço ou estabelecimento de verdade. Tudo com ids fixos
 * para as telas abrirem sempre na mesma viagem e no mesmo dia.
 */
object DadosExemplo {
    const val USER_ID = "00000000-0000-4000-8000-000000000001"
    const val NOME_USUARIO = "João Victor Farhat"
    const val EMAIL_USUARIO = "joao@empresa.com"

    val CICLO_CUIABA: UUID = UUID.fromString("00000000-0000-4000-8000-000000000101")
    val DIA_20: UUID = UUID.fromString("00000000-0000-4000-8000-000000000201")
    val DIA_21: UUID = UUID.fromString("00000000-0000-4000-8000-000000000202")
    val DIA_22: UUID = UUID.fromString("00000000-0000-4000-8000-000000000203")
    val DIA_23: UUID = UUID.fromString("00000000-0000-4000-8000-000000000204")
    val DIA_24: UUID = UUID.fromString("00000000-0000-4000-8000-000000000205")
    val DIA_25: UUID = UUID.fromString("00000000-0000-4000-8000-000000000206")

    val HOJE: LocalDate = LocalDate.of(2026, 7, 23)
    val HOJE_FECHAR: LocalDate = LocalDate.of(2026, 7, 30)
    val IDA_CUIABA: LocalDate = LocalDate.of(2026, 7, 20)
    val VOLTA_CUIABA: LocalDate = LocalDate.of(2026, 7, 25)
    val TOTAL_CUIABA: BigDecimal = BigDecimal("2700.00")
    val DIARIA_CUIABA: BigDecimal = BigDecimal("450.00")
    val VALOR_SPOLETO: BigDecimal = BigDecimal("43.10")

    private fun dia(n: Int): LocalDate = LocalDate.of(2026, 7, n)
    private fun hora(n: Int, hora: Int, minuto: Int): Instant =
        dia(n).atTime(LocalTime.of(hora, minuto)).toInstant(ZoneOffset.UTC)

    private val sincronizado = SyncStatus.SYNCED.valor

    /** Grava a viagem de Cuiabá (com todos os dias e gastos) e as duas viagens anteriores. */
    suspend fun carregar(banco: SoftSpendDatabase) {
        banco.withTransaction {
            check(banco.cicloDao().inserir(cuiaba(), USER_ID))
            val dias = listOf(
                DiaSoftex(id = DIA_20, cicloId = CICLO_CUIABA, backendId = 1201, data = instanteDoDia(20), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(20, 8, 0), atualizadoEm = hora(20, 8, 0)),
                DiaSoftex(id = DIA_21, cicloId = CICLO_CUIABA, backendId = 1202, data = instanteDoDia(21), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(21, 8, 0), atualizadoEm = hora(21, 8, 0)),
                DiaSoftex(id = DIA_22, cicloId = CICLO_CUIABA, backendId = 1203, data = instanteDoDia(22), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(22, 8, 0), atualizadoEm = hora(22, 8, 0)),
                DiaSoftex(id = DIA_23, cicloId = CICLO_CUIABA, backendId = 1204, data = instanteDoDia(23), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(23, 8, 0), atualizadoEm = hora(23, 8, 0)),
                DiaSoftex(id = DIA_24, cicloId = CICLO_CUIABA, backendId = 1205, data = instanteDoDia(24), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(20, 8, 0), atualizadoEm = hora(20, 8, 0)),
                DiaSoftex(id = DIA_25, cicloId = CICLO_CUIABA, backendId = 1206, data = instanteDoDia(25), saldo = DIARIA_CUIABA, syncStatusRaw = sincronizado, criadoEm = hora(20, 8, 0), atualizadoEm = hora(20, 8, 0)),
            )
            for (d in dias) check(banco.diaDao().inserir(d, USER_ID))

            var ordem = 0
            suspend fun gasto(
                diaId: UUID,
                titulo: String,
                valor: String,
                categoria: Categoria,
                data: Int,
                horaDoGasto: Int,
                minuto: Int,
                comFoto: Boolean = true,
            ) {
                ordem += 1
                val criado = hora(data, horaDoGasto, minuto)
                check(
                    banco.gastoDao().inserir(
                        GastosDia(
                            id = UUID.fromString(String.format("00000000-0000-4000-8000-%012x", 0x300 + ordem)),
                            diaId = diaId,
                            backendId = 1300L + ordem,
                            valor = BigDecimal(valor),
                            titulo = titulo,
                            categoriaRaw = categoria.valorServidor,
                            comprovanteUrl = if (comFoto) "https://exemplo.invalid/comprovante-$ordem.jpg" else null,
                            syncStatusRaw = sincronizado,
                            criadoEm = criado,
                            atualizadoEm = criado,
                        ),
                        USER_ID,
                    ),
                )
            }

            gasto(DIA_20, "Táxi até o hotel", "88.00", Categoria.TRANSPORTE, 20, 10, 15)
            gasto(DIA_20, "Almoço", "162.00", Categoria.ALIMENTACAO, 20, 12, 30)
            gasto(DIA_20, "Jantar", "180.00", Categoria.ALIMENTACAO, 20, 20, 5)

            gasto(DIA_21, "Almoço", "72.40", Categoria.ALIMENTACAO, 21, 12, 20)
            gasto(DIA_21, "Uber", "100.00", Categoria.TRANSPORTE, 21, 15, 10)
            gasto(DIA_21, "Jantar com a equipe", "315.60", Categoria.ALIMENTACAO, 21, 20, 40)

            gasto(DIA_22, "Almoço", "55.70", Categoria.ALIMENTACAO, 22, 12, 5)
            gasto(DIA_22, "Farmácia", "36.30", Categoria.OUTROS, 22, 16, 30, comFoto = false)
            gasto(DIA_22, "Jantar com cliente", "320.00", Categoria.ALIMENTACAO, 22, 20, 50)

            gasto(DIA_23, "Táxi aeroporto", "104.60", Categoria.TRANSPORTE, 23, 9, 20, comFoto = false)
            gasto(DIA_23, "Spoleto", "43.10", Categoria.ALIMENTACAO, 23, 13, 42)

            for (anterior in viagensAnteriores()) {
                check(banco.cicloDao().inserir(anterior, USER_ID))
            }
        }
    }

    private fun instanteDoDia(n: Int): Instant = DiaDoCalendario.instanteDoDia(dia(n))

    private fun cuiaba(): CicloSoftex = CicloSoftex(
        id = CICLO_CUIABA,
        backendId = 1101,
        userId = USER_ID,
        valorTotal = TOTAL_CUIABA,
        gastoTotal = BigDecimal("1477.70"),
        diaria = DIARIA_CUIABA,
        periodo = "20/07 - 25/07",
        titulo = "Cuiabá, MT",
        syncStatusRaw = sincronizado,
        criadoEm = hora(19, 18, 0),
        atualizadoEm = hora(23, 13, 42),
    )

    /** As viagens fechadas que aparecem na aba Viagens (os mesmos totais do iOS). */
    private fun viagensAnteriores(): List<CicloSoftex> = listOf(
        CicloSoftex(
            id = UUID.fromString("00000000-0000-4000-8000-000000000102"),
            backendId = 1102,
            userId = USER_ID,
            valorTotal = BigDecimal("2250.00"),
            gastoTotal = BigDecimal("1640.00"),
            diaria = BigDecimal("450.00"),
            periodo = "02/06 - 06/06",
            titulo = "Porto Alegre, RS",
            syncStatusRaw = sincronizado,
            criadoEm = Instant.parse("2026-06-01T18:00:00Z"),
            atualizadoEm = Instant.parse("2026-06-06T18:00:00Z"),
        ),
        CicloSoftex(
            id = UUID.fromString("00000000-0000-4000-8000-000000000103"),
            backendId = 1103,
            userId = USER_ID,
            valorTotal = BigDecimal("2700.00"),
            gastoTotal = BigDecimal("2115.00"),
            diaria = BigDecimal("450.00"),
            periodo = "14/04 - 19/04",
            titulo = "Recife, PE",
            syncStatusRaw = sincronizado,
            criadoEm = Instant.parse("2026-04-13T18:00:00Z"),
            atualizadoEm = Instant.parse("2026-04-19T18:00:00Z"),
        ),
    )
}
