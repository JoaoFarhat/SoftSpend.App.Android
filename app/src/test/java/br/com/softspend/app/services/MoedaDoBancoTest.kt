package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.models.contar
import br.com.softspend.app.models.lerTexto
import br.com.softspend.app.models.semearViagem
import br.com.softspend.app.network.CofreEmMemoria
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * As colunas de moeda do banco (docs/paridade-android.md §6.2), no lugar do
 * `MigracaoV2Tests` do iOS: o Android nasceu com o formato V2 do SwiftData,
 * então não há migração V1→V2 para testar — o que os testes de lá protegem e
 * vale aqui é o formato: `ciclo.moeda` com padrão `'BRL'` e
 * `gasto.moedaOriginal`, `valorOriginal` e `cotacao` em TEXT. O envio e a
 * leitura desses campos pelo servidor estão no [MoedaSyncTest]. O sexto caso,
 * do esquema exportado, ficou no `MigracaoTest`.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class MoedaDoBancoTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco = bancoEmMemoria(contexto)

    @After fun fechar() = banco.close()

    /** Viagem criada sem informar moeda volta com a padrão: a coluna tem `DEFAULT 'BRL'`. */
    @Test fun instalacaoNovaTemMoedaBRL() = runTest {
        val semeada = banco.semearViagem("u1")
        assertEquals("BRL", banco.cicloDao().buscar(semeada.ciclo.id, "u1")!!.moeda)
    }

    @Test fun gastoSemMoedaTemOsTresCamposNulos() = runTest {
        val semeada = banco.semearViagem("u1")
        val gasto = banco.gastoDao().buscar(semeada.gasto.id, "u1")!!
        assertNull(gasto.moedaOriginal)
        assertNull(gasto.valorOriginal)
        assertNull(gasto.cotacao)
    }

    /** TEXT com `toPlainString()`: `6.0529` volta `6.0529` — nunca REAL/`Double`. */
    @Test fun gastoEmOutraMoedaVoltaIgual() = runTest {
        val semeada = banco.semearViagem("u1")
        val comMoeda = semeada.gasto.copy(
            moedaOriginal = "EUR",
            valorOriginal = BigDecimal("7"),
            cotacao = BigDecimal("6.0529"),
        )
        check(banco.gastoDao().atualizar(comMoeda, "u1"))

        val lido = banco.gastoDao().buscar(semeada.gasto.id, "u1")!!
        assertEquals("EUR", lido.moedaOriginal)
        assertEquals(BigDecimal("7"), lido.valorOriginal)
        assertEquals(BigDecimal("6.0529"), lido.cotacao)
        // A coluna guarda o texto exato, casa decimal por casa decimal.
        assertEquals("6.0529", banco.lerTexto("SELECT cotacao FROM gasto"))
    }

    /**
     * O risco da §6.2: uma leitura que recriasse a linha zeraria a moeda. A
     * viagem e o gasto com os campos preenchidos sobem de verdade pelo
     * `SyncEngine` para a `FakeSyncApi` e depois recebem a leitura completa
     * de volta: o resumo das viagens (`atualizar`) e os dias da viagem aberta
     * (`abrirViagem`, que é onde a resposta toca os gastos). Os casos de
     * envio e leitura da moeda estão no [MoedaSyncTest].
     */
    @Test fun leituraDoServidorNaoApagaAMoedaLocal() = runTest {
        CenarioDeSync().use { s ->
            val ciclo = s.inserirCiclo()
            s.alterarCiclo(ciclo.id) { it.copy(moeda = "EUR") }
            val dia = s.inserirDia(ciclo.id)
            val gasto = s.inserirGasto(dia.id)
            s.alterarGasto(gasto.id) {
                it.copy(moedaOriginal = "EUR", valorOriginal = BigDecimal("7"), cotacao = BigDecimal("6.0529"))
            }
            assertEquals(0, s.sync(forcar = true))
            assertEquals(SyncStatus.SYNCED, s.ciclo(ciclo.id)!!.syncStatus)
            assertEquals(SyncStatus.SYNCED, s.gasto(gasto.id)!!.syncStatus)

            val repo = RepositorioViagens(
                banco = s.banco,
                api = ListasDoServidorFalso(s.api),
                usuarioAtual = { s.usuario.id },
                estaConectado = { true },
                semEspaco = { false },
                relogio = s.relogio,
            )
            repo.atualizar(forcar = true)
            repo.abrirViagem(ciclo.id)

            assertEquals("EUR", s.ciclo(ciclo.id)!!.moeda)
            val depois = s.gasto(gasto.id)!!
            assertEquals("EUR", depois.moedaOriginal)
            assertEquals(BigDecimal("7"), depois.valorOriginal)
            assertEquals(BigDecimal("6.0529"), depois.cotacao)
        }
    }

    /**
     * A moeda mora na linha: apagar a viagem apaga os gastos com moeda pela
     * cascata (nada fica órfão), e o `apagarDadosLocais` da conta leva os
     * mesmos gastos.
     */
    @Test fun exclusaoEmCascataLevaAMoeda() = runTest {
        val primeira = banco.semearViagem("u1")
        banco.gastoDao().atualizar(
            primeira.gasto.copy(
                moedaOriginal = "EUR", valorOriginal = BigDecimal("7"), cotacao = BigDecimal("6.0529"),
            ),
            "u1",
        )
        banco.cicloDao().apagar(primeira.ciclo.id, "u1")
        assertEquals(0, banco.contar("ciclo"))
        assertEquals(0, banco.contar("dia"))
        assertEquals(0, banco.contar("gasto"))

        val segunda = banco.semearViagem("u1")
        banco.gastoDao().atualizar(
            segunda.gasto.copy(
                moedaOriginal = "EUR", valorOriginal = BigDecimal("7"), cotacao = BigDecimal("6.0529"),
            ),
            "u1",
        )
        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) {
            BancoLocal.Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = null)
        }
        assertEquals(0, banco.contar("gasto"))
    }

}
