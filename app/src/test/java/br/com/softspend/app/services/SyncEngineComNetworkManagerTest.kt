package br.com.softspend.app.services

import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.ServidorDeTeste
import br.com.softspend.app.network.jsonDaAPI
import br.com.softspend.app.network.managerDeTeste
import br.com.softspend.app.network.resposta
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O motor de envio com o `NetworkManager` de verdade, contra um servidor
 * simulado no `MockWebServer`: criar, editar, estender, encurtar e apagar
 * sobem pelas rotas do iOS e **nenhum pedido é `PUT .../dias/lote`**
 * (docs/sync-android.md §8.4, teste novo).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncEngineComNetworkManagerTest {

    private val servidor = ServidorDeTeste()
    private val proximoId = AtomicLong(100)
    private val inesperados: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val userId = "usuario-teste"
    private val relogio = RelogioDeTeste(Instant.parse("2026-09-01T15:00:00Z"))
    private val banco: SoftSpendDatabase = bancoEmMemoria(ApplicationProvider.getApplicationContext())
    private val engine = SyncEngine(
        banco = banco,
        api = managerDeTeste(servidor),
        relogio = relogio,
        usuarioAtual = { userId },
        sorteio = semSorteio,
        registrar = {},
    )

    @After fun fechar() {
        banco.close()
        servidor.close()
    }

    /** Um servidor mínimo: ids novos, devolve o que recebeu e aceita os `DELETE`. Rota desconhecida: 404 e anota. */
    private fun responder(pedido: RecordedRequest): MockResponse {
        val caminho = pedido.path.orEmpty()
        // `clone`: o corpo continua legível para as conferências do teste.
        val corpo = pedido.body.clone().readUtf8()
        return when {
            pedido.method == "DELETE" -> resposta(204)
            pedido.method == "POST" && caminho == "/ciclos" -> {
                val c = jsonDaAPI.parseToJsonElement(corpo).jsonObject
                resposta(
                    201,
                    """{"id":${proximoId.incrementAndGet()},"client_id":${c["client_id"]},"valor_total":${c["valor_total"]},""" +
                        """"gasto_total":0,"periodo":${c["periodo"]},"diaria":${c["diaria"]},"titulo":${c["titulo"]}}""",
                )
            }
            pedido.method == "PUT" && caminho.matches(Regex("/ciclos/\\d+")) -> {
                val c = jsonDaAPI.parseToJsonElement(corpo).jsonObject
                resposta(
                    200,
                    """{"id":${caminho.substringAfterLast('/')},"valor_total":${c["valor_total"]},"gasto_total":0,""" +
                        """"periodo":${c["periodo"]},"diaria":${c["diaria"]},"titulo":${c["titulo"]}}""",
                )
            }
            pedido.method == "POST" && caminho.matches(Regex("/ciclos/\\d+/dias/lote")) -> {
                val dias = (jsonDaAPI.parseToJsonElement(corpo) as JsonArray).map { it.jsonObject }
                resposta(
                    201,
                    dias.joinToString(",", "[", "]") { d ->
                        """{"id":${proximoId.incrementAndGet()},"client_id":${d["client_id"]},"data":${d["data"]},""" +
                            """"data_local":${d["data_local"]},"saldo":100}"""
                    },
                )
            }
            pedido.method == "POST" && caminho.matches(Regex("/dias/\\d+/gastos")) -> {
                val g = jsonDaAPI.parseToJsonElement(corpo).jsonObject
                resposta(
                    201,
                    """{"id":${proximoId.incrementAndGet()},"client_id":${g["client_id"]},"dia_id":${g["dia_id"]},""" +
                        """"valor":${g["valor"]},"titulo":${g["titulo"]},"categoria":${g["categoria"]}}""",
                )
            }
            pedido.method == "PUT" && caminho.matches(Regex("/gastos/\\d+")) -> {
                val g = jsonDaAPI.parseToJsonElement(corpo).jsonObject
                resposta(
                    200,
                    """{"id":${caminho.substringAfterLast('/')},"valor":${g["valor"]},"titulo":${g["titulo"]},""" +
                        """"categoria":${g["categoria"]}}""",
                )
            }
            else -> {
                inesperados += "${pedido.method} $caminho"
                resposta(404, """{"detail":"Not Found"}""")
            }
        }
    }

    @Test fun nenhumCenarioChamaPutDiasLote() = runTest {
        servidor.rota = ::responder

        // 1. Viagem de 3 dias com um gasto em cada, criada sem internet.
        val ciclo = viagem(qtdDias = 3)
        assertEquals(0, engine.sync(userId))

        // 2. Editar o título, estender um dia e editar um gasto.
        editarCiclo(ciclo) { it.copy(titulo = "Goiânia, GO", periodo = "01/09 - 04/09") }
        dia(ciclo, mais = 3)
        val primeiroDia = banco.diaDao().listarDaViagem(ciclo, userId).first()
        val gasto = banco.gastoDao().listarDoDia(primeiroDia.id, userId).first()
        editarGasto(gasto.id) { it.copy(valor = BigDecimal("12.34")) }
        assertEquals(0, engine.sync(userId))

        // 3. Encurtar (apagar o último dia) e apagar um gasto sozinho.
        editarDia(banco.diaDao().listarDaViagem(ciclo, userId).last().id) { it.copy(deletadoEm = relogio.instant()) }
        editarGasto(gasto.id) { it.copy(deletadoEm = relogio.instant()) }
        assertEquals(0, engine.sync(userId))

        // 4. Apagar a viagem.
        editarCiclo(ciclo) { it.copy(deletadoEm = relogio.instant()) }
        assertEquals(0, engine.sync(userId))

        val rotas = servidor.pedidos.map { "${it.method} ${it.path}" }
        assertFalse("PUT .../dias/lote não pode sair: $rotas", rotas.any { it.startsWith("PUT") && it.endsWith("/dias/lote") })
        assertTrue("rotas fora do contrato: $inesperados", inesperados.isEmpty())
        assertEquals(2, rotas.count { it.startsWith("POST /ciclos/") && it.endsWith("/dias/lote") })
        assertTrue("PUT do título: $rotas", rotas.any { it.startsWith("PUT /ciclos/") })
        assertTrue("PUT do gasto: $rotas", rotas.any { it.startsWith("PUT /gastos/") })
        assertTrue("DELETE do gasto: $rotas", rotas.any { it.startsWith("DELETE /gastos/") })
        assertTrue("DELETE do dia: $rotas", rotas.any { it.startsWith("DELETE /dias/") })
        assertTrue("DELETE da viagem: $rotas", rotas.any { it.startsWith("DELETE /ciclos/") })
        assertEquals(SyncStatus.SYNCED, banco.cicloDao().buscar(ciclo, userId)?.syncStatus)
        // O valor do gasto editado foi como número, com as casas.
        val put = servidor.pedidos.first { it.method == "PUT" && it.path.orEmpty().startsWith("/gastos/") }
        val corpoDoPut = jsonDaAPI.parseToJsonElement(put.body.clone().readUtf8()).jsonObject
        assertEquals("12.34", corpoDoPut["valor"]?.jsonPrimitive?.content)
        assertFalse(corpoDoPut["valor"]?.jsonPrimitive?.isString ?: true)
    }

    // region Escritas "da tela", direto no banco

    private val dataBase = LocalDate.of(2026, 9, 1)

    private suspend fun viagem(qtdDias: Int): UUID {
        val ciclo = CicloSoftex(
            userId = userId,
            valorTotal = BigDecimal(100 * qtdDias),
            gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("100"),
            periodo = "01/09 - 0$qtdDias/09",
            titulo = "Cuiabá, MT",
        )
        check(banco.cicloDao().inserir(ciclo, userId))
        repeat(qtdDias) { i ->
            val diaId = dia(ciclo.id, mais = i)
            val gasto = GastosDia(diaId = diaId, valor = BigDecimal("25.50"), titulo = "Gasto $i", categoria = Categoria.ALIMENTACAO)
            check(banco.gastoDao().inserir(gasto, userId))
        }
        return ciclo.id
    }

    private suspend fun dia(cicloId: UUID, mais: Int): UUID {
        val dia = DiaSoftex(cicloId = cicloId, data = dataBase.plusDays(mais.toLong()), saldo = BigDecimal("100"))
        check(banco.diaDao().inserir(dia, userId))
        return dia.id
    }

    private suspend fun editarCiclo(id: UUID, mudar: (CicloSoftex) -> CicloSoftex) {
        val atual = checkNotNull(banco.cicloDao().buscar(id, userId))
        check(banco.cicloDao().atualizar(mudar(atual).copy(syncStatusRaw = SyncStatus.PENDING.valor), userId))
    }

    private suspend fun editarDia(id: UUID, mudar: (DiaSoftex) -> DiaSoftex) {
        val atual = checkNotNull(banco.diaDao().buscar(id, userId))
        check(banco.diaDao().atualizar(mudar(atual).copy(syncStatusRaw = SyncStatus.PENDING.valor), userId))
    }

    private suspend fun editarGasto(id: UUID, mudar: (GastosDia) -> GastosDia) {
        val atual = checkNotNull(banco.gastoDao().buscar(id, userId))
        check(banco.gastoDao().atualizar(mudar(atual).copy(syncStatusRaw = SyncStatus.PENDING.valor), userId))
    }

    // endregion
}
