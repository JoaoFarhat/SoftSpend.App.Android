package br.com.softspend.app.services

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.CreditCardTransactionResponse
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeFaturaApi
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.services.ArquivoFatura.Tipo
import br.com.softspend.app.viewmodels.EtapaFatura
import br.com.softspend.app.viewmodels.ImportarFaturaViewModel
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A fatura sobre o [RepositorioViagens] real com Room em memória
 * (docs/comprovante-android.md §9.3 e §12.5): os gastos marcados nascem
 * `pending` no dia certo, com o título da parcela e somados ao total; o selo
 * do Open Finance chega ao gasto pelo `backendId`, também em outra viagem, sem
 * mexer no estado de envio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ImportarFaturaNoBancoTest {
    private val s = CenarioDeSync()
    private var envios = 0
    private val repo = RepositorioViagens(
        banco = s.banco,
        api = FakeListasAPI(),
        usuarioAtual = { s.usuario.id },
        estaConectado = { true },
        semEspaco = { false },
        relogio = s.relogio,
        pedirEnvio = { envios++ },
    )

    @After fun fechar() = s.close()

    private fun inicio(data: LocalDate) = data.atStartOfDay(ZoneId.systemDefault()).toInstant()

    /** Viagem sincronizada de 20 a 22/07 com o gasto 7 (já enviado) no dia 21. */
    private suspend fun viagemComGastoLancado(): UUID {
        val ciclo = s.inserirCiclo()
        s.alterarCiclo(ciclo.id) { it.copy(backendId = 100, syncStatusRaw = SyncStatus.SYNCED.valor) }
        for (n in 20..22) {
            val dia = s.inserirDia(ciclo.id, data = inicio(LocalDate.of(2026, 7, n)))
            if (n == 21) {
                val gasto = s.inserirGasto(dia.id, valor = BigDecimal("150"), titulo = "Padaria")
                s.alterarGasto(gasto.id) { it.copy(backendId = 7, syncStatusRaw = SyncStatus.SYNCED.valor) }
            }
        }
        return ciclo.id
    }

    @Test fun seloChegaAoGastoPeloBackendIdSemMexerNoEnvio() = runTest {
        viagemComGastoLancado()

        val aplicou = repo.aplicarOpenFinanceStatus(7, "AUTO_MATCHED", FakeFaturaApi.match(99, 7, "AUTO_MATCHED"))

        assertTrue(aplicou)
        val gasto = s.gastos().single()
        assertEquals("AUTO_MATCHED", gasto.openFinanceStatusRaw)
        assertEquals(99L, gasto.openFinanceMatchBackendId)
        assertEquals(1L, gasto.openFinanceTransactionBackendId)
        assertEquals(90, gasto.openFinanceMatchScore)
        assertFalse(gasto.openFinanceMatchConfirmed)
        assertEquals(SyncStatus.SYNCED, gasto.syncStatus)
        assertEquals(0, envios)
    }

    @Test fun seloAchaOGastoEmOutraViagem() = runTest {
        viagemComGastoLancado()
        val outra = s.inserirCiclo(titulo = "Recife, PE")
        val dia = s.inserirDia(outra.id)
        val gasto = s.inserirGasto(dia.id)
        s.alterarGasto(gasto.id) { it.copy(backendId = 8, syncStatusRaw = SyncStatus.SYNCED.valor) }

        assertTrue(repo.aplicarOpenFinanceStatus(8, "CONFIRMED", FakeFaturaApi.match(5, 8, "CONFIRMED")))

        val atualizado = s.gasto(gasto.id)!!
        assertEquals("CONFIRMED", atualizado.openFinanceStatusRaw)
        assertTrue(atualizado.openFinanceMatchConfirmed)
    }

    @Test fun limparVoltaAPendenteSemVinculo() = runTest {
        viagemComGastoLancado()
        repo.aplicarOpenFinanceStatus(7, "AUTO_MATCHED", FakeFaturaApi.match(99, 7, "AUTO_MATCHED"))

        repo.aplicarOpenFinanceStatus(7, null, null)

        val gasto = s.gastos().single()
        assertEquals("PENDENTE", gasto.openFinanceStatusRaw)
        assertNull(gasto.openFinanceMatchBackendId)
        assertNull(gasto.openFinanceMatchScore)
    }

    @Test fun backendIdQueNaoExisteNoAparelhoDevolveFalse() = runTest {
        viagemComGastoLancado()
        assertFalse(repo.aplicarOpenFinanceStatus(12345, "AUTO_MATCHED", null))
    }

    /** O "Importar" inteiro com o banco de verdade: gasto `pending` no dia da compra e selo no já lançado. */
    @Test fun importarCriaGastoPendingNoDiaDaCompraEAplicaOSelo() = runTest {
        val cicloId = viagemComGastoLancado()
        val api = FakeFaturaApi().apply {
            lida = FaturaLida(
                vencimento = LocalDate.of(2026, 8, 5),
                compras = listOf(
                    CompraLida(indice = 0, data = LocalDate.of(2026, 7, 21), descricao = "PADARIA", valor = BigDecimal("150"),
                        match = br.com.softspend.app.models.MatchPreviaFatura(7, 90, "AUTO_MATCHED")),
                    CompraLida(indice = 1, data = LocalDate.of(2026, 7, 22), descricao = "LOJA CENTRAL", valor = BigDecimal("200"),
                        parcelaAtual = 2, parcelaTotal = 3),
                ),
            )
            detalhe = CreditCardBillDetailResponse(
                id = 42,
                transacoes = listOf(CreditCardTransactionResponse(id = 1, openFinanceMatch = FakeFaturaApi.match(99, 7, "AUTO_MATCHED"))),
            )
        }
        val vm = ImportarFaturaViewModel(
            repositorio = repo, api = api, sincronizar = { Job().apply { complete() } },
            consentimento = ConsentimentoEmMemoria(), escopoDoApp = this,
            salvo = SavedStateHandle(mapOf(ImportarFaturaViewModel.ARG_CICLO_ID to cicloId.toString())),
        )
        assertTrue(vm.preparar(byteArrayOf(1), Tipo.OFX, "fatura.ofx"))
        vm.ler()
        assertEquals(listOf<Long?>(100L), api.cicloIds.toList())
        assertEquals(listOf(0), vm.estado.value.jaLancadas.map { it.id })
        vm.alternarMarcada(1)

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.estado.value.etapa)
        val novo = s.gastos().single { it.backendId == null }
        assertEquals("Loja Central (parcela 2 de 3)", novo.titulo)
        assertEquals(SyncStatus.PENDING, novo.syncStatus)
        assertEquals(LocalDate.of(2026, 7, 22), s.dia(novo.diaId)!!.data.atZone(ZoneId.systemDefault()).toLocalDate())
        assertEquals(0, BigDecimal("200").compareTo(s.ciclo(cicloId)!!.gastoTotal))
        assertEquals("AUTO_MATCHED", s.gastos().single { it.backendId == 7L }.openFinanceStatusRaw)
        assertTrue(envios > 0)
    }
}
