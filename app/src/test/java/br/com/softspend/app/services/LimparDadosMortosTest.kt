package br.com.softspend.app.services

import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.contar
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O `limparDadosMortos` do `SyncManager` (docs/sync-android.md §5 e §8.10,
 * `LimparDadosMortosTests` do iOS): apaga de vez o que foi marcado como
 * apagado há mais de 7 dias E já está `synced` — o `DELETE` já subiu e o
 * servidor não devolve o item de novo. A viagem leva dias e gastos pela
 * cascata; o dia leva os gastos dele.
 *
 * O que foi apagado e **não enviado** fica por mais velho que seja: apagar
 * aqui impediria o `DELETE` de subir e o registro voltaria na próxima leitura.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LimparDadosMortosTest {

    private val cenario = CenarioDeSync()
    private val banco = cenario.banco
    private val agora = Instant.parse("2026-09-01T15:00:00Z")

    @After fun fechar() = cenario.close()

    /** [dias] atrás no relógio da limpeza. */
    private fun ha(dias: Long): Instant = agora.minus(Duration.ofDays(dias))

    private suspend fun limpar() =
        SyncManager(
            escopo = CoroutineScope(Dispatchers.Unconfined),
            estaConectado = { true },
            usuarioAtual = { cenario.usuario.id },
            registrar = { cenario.registros.add(it) },
        ).limparDadosMortos(banco, agora)

    // region Montagem: item já enviado (`synced` + `backendId`), `deletadoEm` quando morto.

    private suspend fun semearCiclo(deletadoEm: Instant? = null, titulo: String = "Cuiabá, MT"): CicloSoftex =
        cenario.inserirCiclo(titulo = titulo).also { ciclo ->
            cenario.alterarCiclo(ciclo.id) {
                it.copy(backendId = 1, syncStatusRaw = SyncStatus.SYNCED.valor, deletadoEm = deletadoEm)
            }
        }

    private suspend fun semearDia(ciclo: CicloSoftex, deletadoEm: Instant? = null): DiaSoftex =
        cenario.inserirDia(ciclo.id).also { dia ->
            cenario.alterarDia(dia.id) {
                it.copy(backendId = 1, syncStatusRaw = SyncStatus.SYNCED.valor, deletadoEm = deletadoEm)
            }
        }

    private suspend fun semearGasto(
        dia: DiaSoftex,
        valor: BigDecimal = BigDecimal("25"),
        deletadoEm: Instant? = null,
        status: SyncStatus = SyncStatus.SYNCED,
    ): GastosDia =
        cenario.inserirGasto(dia.id, valor = valor).also { gasto ->
            cenario.alterarGasto(gasto.id) {
                it.copy(backendId = 1, syncStatusRaw = status.valor, deletadoEm = deletadoEm)
            }
        }

    // endregion

    /** (a) O apagado e enviado com mais de 7 dias sai do aparelho. */
    @Test fun gastoApagadoHaMaisDeSeteDiasSai() = runTest {
        val ciclo = semearCiclo()
        val dia = semearDia(ciclo)
        semearGasto(dia, deletadoEm = ha(8))

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(0, banco.contar("gasto"))
    }

    /** (b) O apagado e enviado com menos de 7 dias fica — pode ser que ainda se desfaça a exclusão. */
    @Test fun gastoApagadoHaMenosDeSeteDiasFica() = runTest {
        val ciclo = semearCiclo()
        val dia = semearDia(ciclo)
        semearGasto(dia, deletadoEm = ha(6))

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
    }

    /** (c) Apagado e não enviado fica por mais velho que seja — senão o `DELETE` nunca subiria. */
    @Test fun gastoApagadoNaoEnviadoFicaPorMaisVelhoQueSeja() = runTest {
        val ciclo = semearCiclo()
        val dia = semearDia(ciclo)
        semearGasto(dia, deletadoEm = ha(30), status = SyncStatus.PENDING)
        semearGasto(dia, valor = BigDecimal("40"), deletadoEm = ha(30), status = SyncStatus.FAILED)

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(2, banco.contar("gasto"))
    }

    /** (d) O item vivo e sincronizado não é da limpeza. */
    @Test fun gastoVivoSincronizadoFica() = runTest {
        val ciclo = semearCiclo()
        val dia = semearDia(ciclo)
        semearGasto(dia)

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
    }

    /** (e) A viagem morta leva dias e gastos pela cascata (filhos nem precisam estar marcados). */
    @Test fun viagemApagadaSaiComDiasEGastos() = runTest {
        val morta = semearCiclo(deletadoEm = ha(8), titulo = "Morta")
        for (i in 0 until 2) {
            val dia = semearDia(morta)
            semearGasto(dia)
        }
        val viva = semearCiclo(titulo = "Viva")
        val diaVivo = semearDia(viva)
        semearGasto(diaVivo)

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
        assertEquals("Viva", cenario.ciclos().single().titulo)
    }

    /** (f) O dia morto numa viagem viva sai com os gastos dele; o resto da viagem fica. */
    @Test fun diaApagadoNumaViagemVivaSaiComOsGastosDele() = runTest {
        val ciclo = semearCiclo()
        cenario.alterarCiclo(ciclo.id) { it.copy(gastoTotal = BigDecimal("90")) }
        val diaMorto = semearDia(ciclo, deletadoEm = ha(8))
        semearGasto(diaMorto, valor = BigDecimal("10"), deletadoEm = ha(8))
        semearGasto(diaMorto, valor = BigDecimal("20"), deletadoEm = ha(8))
        val diaVivo = semearDia(ciclo)
        semearGasto(diaVivo, valor = BigDecimal("60"))

        limpar()

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
        // A limpeza não acerta o gastoTotal: a edição que apagou o dia já o fez.
        assertValor("90", cenario.ciclo().gastoTotal)
    }
}
