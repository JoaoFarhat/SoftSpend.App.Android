package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.models.contar
import br.com.softspend.app.models.lerTexto
import br.com.softspend.app.models.semearViagem
import br.com.softspend.app.network.CofreEmMemoria
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.ListasAPI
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
 * `gasto.moedaOriginal`, `valorOriginal` e `cotacao` em TEXT, todos só
 * locais até a fase 9e (o servidor e as requisições ainda não conhecem esses
 * campos). O sexto caso, do esquema exportado, ficou no `MigracaoTest`.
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
     * O risco real da §6.2: o servidor ainda não conhece os campos de moeda,
     * e uma leitura que recriasse a linha os zeraria. A viagem e o gasto com
     * os campos preenchidos sobem de verdade pelo `SyncEngine` para a
     * `FakeSyncApi` — que nem os tem, como o servidor — e depois recebem a
     * leitura completa de volta: o resumo das viagens (`atualizar`) e os
     * dias da viagem aberta (`abrirViagem`, que é onde a resposta toca os
     * gastos).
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

    /**
     * A `ListasAPI` que o `RepositorioViagens` lê, servindo o que a
     * [FakeSyncApi] gravou — que responde sem os campos de moeda, como o
     * servidor de verdade hoje. O `gastoTotal` é o somado dos gastos do
     * servidor, e a paginação segue o formato real: resumo por `antes_de`
     * (menor `backendId` da página anterior), dias por `skip`.
     */
    private class ListasDoServidorFalso(private val api: FakeSyncApi) : ListasAPI {
        override suspend fun getCiclosResumo(antesDe: Long?, skip: Int, limit: Int): List<CicloResponse> =
            api.ciclos.sortedByDescending { it.id }
                .filter { antesDe == null || it.id < antesDe }
                .drop(skip).take(limit)
                .map { c ->
                    val idsDias = api.dias.filter { it.cicloId == c.id }.map { it.id }.toSet()
                    CicloResponse(
                        id = c.id, clientId = c.clientId, valorTotal = c.valorTotal,
                        gastoTotal = api.gastos.filter { it.diaId in idsDias }
                            .fold(BigDecimal.ZERO) { total, g -> total + g.valor },
                        periodo = c.periodo, diaria = c.diaria, titulo = c.titulo,
                    )
                }

        override suspend fun getDias(cicloId: Long, skip: Int, limit: Int): List<DiaSoftexResponse> =
            api.dias.filter { it.cicloId == cicloId }.sortedBy { it.id }.drop(skip).take(limit)
                .map { d ->
                    DiaSoftexResponse(
                        id = d.id, clientId = d.clientId, data = d.data,
                        dataLocal = d.dataLocal, saldo = d.saldo,
                        gastos = api.gastos.filter { it.diaId == d.id }.sortedBy { it.id }.map { g ->
                            GastosDiaResponse(
                                id = g.id, clientId = g.clientId, diaId = g.diaId,
                                valor = g.valor, titulo = g.titulo, categoria = g.categoria,
                                comprovanteUrl = api.comprovanteUrl(g.id),
                            )
                        },
                    )
                }
    }
}
