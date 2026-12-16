package br.com.softspend.app.services

import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.network.FakeListasAPI
import br.com.softspend.app.network.jsonDaAPI
import java.math.BigDecimal
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Os vetores da §6 de `docs/fuso-horario.md`, na cópia byte a byte do JSON do iPhone. */
@Serializable
private data class Vetores(
    val fonte: String,
    val versao: Int,
    val instanteParaDia: List<InstanteParaDia>,
    val viagemQueCruzaFuso: ViagemQueCruzaFuso,
    val diaNoFio: DiaNoFio,
    val respostaSemDataLocal: InstantesParaDia,
    val migracao: Migracao,
) {
    @Serializable
    data class InstanteParaDia(
        val caso: String,
        val instante: String,
        val fuso: String,
        val dia: String,
    )

    @Serializable
    data class ViagemQueCruzaFuso(
        val criadaEm: String,
        val dias: List<String>,
        val gasto: String,
        val fusoDoGasto: String,
        val diaDoGasto: String,
    )

    @Serializable
    data class DiaNoFio(
        val fusosDoCelular: List<String>,
        val dia: String,
        val dataLocal: String,
        val data: String,
    )

    @Serializable
    data class InstantesParaDia(
        val instantes: List<String>,
        val dia: String,
    )

    @Serializable
    data class Migracao(
        val fusosDoCelular: List<String>,
        val instantes: List<String>,
        val dia: String,
    )
}

/**
 * Prova a paridade com o `VetoresFusoHorarioTests.swift` do iPhone: os dois
 * apps leem o mesmo arquivo e põem cada caso no mesmo dia. Todo fuso vem do
 * arquivo; o fuso do celular simulado é restaurado depois de cada teste.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class VetoresFusoHorarioTest {
    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val vetores: Vetores by lazy { carregar() }

    @After fun restaurarFuso() = TimeZone.setDefault(fusoOriginal)

    private fun carregar(): Vetores {
        val carregador = requireNotNull(javaClass.classLoader) { "sem classloader nos testes" }
        val recurso = requireNotNull(carregador.getResource("vetores-fuso-horario.json")) {
            "vetores-fuso-horario.json não está nos recursos de teste"
        }
        return jsonDaAPI.decodeFromString(Vetores.serializer(), recurso.readText(Charsets.UTF_8))
    }

    private fun instante(iso: String): Instant = try {
        Instant.parse(iso)
    } catch (e: DateTimeException) {
        throw IllegalArgumentException("instante inválido no arquivo: $iso", e)
    }

    private fun fuso(id: String): ZoneId = try {
        ZoneId.of(id)
    } catch (e: DateTimeException) {
        throw IllegalArgumentException("fuso inválido no arquivo: $id", e)
    }

    private fun mudarFusoDoCelular(id: String) = TimeZone.setDefault(TimeZone.getTimeZone(fuso(id)))

    private fun dia(texto: String): LocalDate =
        requireNotNull(DiaDoCalendario.data(texto)) { "dia inválido no arquivo: $texto" }

    // MARK: Formato do arquivo

    /** O arquivo carregou e tem todos os casos da §6: um arquivo vazio ou cortado não passa como "tudo certo". */
    @Test fun arquivoTemOsCasosDaTabela() {
        assertTrue(vetores.fonte.contains("docs/fuso-horario.md"))
        assertEquals(1, vetores.versao)
        assertEquals(6, vetores.instanteParaDia.size)
        assertEquals(3, vetores.viagemQueCruzaFuso.dias.size)
        assertEquals(5, vetores.diaNoFio.fusosDoCelular.size)
        assertEquals(5, vetores.diaNoFio.fusosDoCelular.distinct().size)
        assertEquals(3, vetores.respostaSemDataLocal.instantes.size)
        assertEquals(3, vetores.migracao.instantes.size)
        assertEquals(5, vetores.migracao.fusosDoCelular.size)
        assertEquals(5, vetores.migracao.fusosDoCelular.distinct().size)
    }

    // MARK: Os casos

    /** Gasto às 23h30 em São Paulo, Lisboa e Tóquio, e o mesmo instante em fusos diferentes. */
    @Test fun instanteParaDia() {
        for (v in vetores.instanteParaDia) {
            val caiu = DiaDoCalendario.diaDoInstante(instante(v.instante), fuso(v.fuso))
            assertEquals(v.caso, dia(v.dia), caiu)
        }
    }

    /** Viagem criada num fuso; o celular vai para outro. Os dias da viagem não se mexem em fuso nenhum. */
    @Test fun viagemQueCruzaFuso() = runTest {
        val v = vetores.viagemQueCruzaFuso
        val cenario = CenarioDeSync()
        try {
            val repo = RepositorioViagens(
                banco = cenario.banco,
                api = FakeListasAPI(),
                usuarioAtual = { cenario.usuario.id },
                estaConectado = { false },
                semEspaco = { false },
                relogio = cenario.relogio,
            )

            mudarFusoDoCelular(v.criadaEm)
            repo.criarViagem("Viagem", dia(v.dias.first()), dia(v.dias.last()), BigDecimal("300"))
            val viagem = repo.observarViagens().first().single()
            assertEquals(v.dias, viagem.dias.map { DiaDoCalendario.texto(it.data) })

            val fusoDoGasto = fuso(v.fusoDoGasto)
            mudarFusoDoCelular(v.fusoDoGasto)
            val dataDoGasto = DiaDoCalendario.diaDoInstante(instante(v.gasto), fusoDoGasto)
            val destino = ViagemDoDia.viagemEDia(dataDoGasto, repo.observarViagens().first(), fusoDoGasto)
            assertEquals(viagem.id, destino?.viagem?.id)
            assertEquals(v.diaDoGasto, destino?.dia?.data?.let(DiaDoCalendario::texto))

            val fusosDoArquivo = (
                listOf(v.criadaEm, v.fusoDoGasto) +
                    vetores.diaNoFio.fusosDoCelular +
                    vetores.migracao.fusosDoCelular
                ).distinct()
            for (id in fusosDoArquivo) {
                mudarFusoDoCelular(id)
                val relida = repo.observarViagem(viagem.id).first()
                assertEquals(id, v.dias, relida?.dias?.map { DiaDoCalendario.texto(it.data) })
            }
        } finally {
            cenario.close()
        }
    }

    /** O pedido leva `data_local` = a data e `data` = `…T00:00:00Z`, com o celular em qualquer um dos 5 fusos. */
    @Test fun diaNoFio() {
        val v = vetores.diaNoFio
        val diaEscolhido = dia(v.dia)
        val esperado = instante(v.data)
        assertEquals(v.dia, v.dataLocal)
        assertEquals("${v.dia}T00:00:00Z", v.data)

        for (id in v.fusosDoCelular) {
            mudarFusoDoCelular(id)
            val pedido = DiaLoteRequest.de("c1", diaEscolhido)
            assertEquals(id, v.dataLocal, pedido.dataLocal)
            assertEquals(id, esperado, pedido.data)

            val json = jsonDaAPI.encodeToString(DiaLoteRequest.serializer(), pedido)
            assertTrue(id, json.contains("\"data_local\":\"${v.dataLocal}\""))
            assertTrue(id, json.contains("\"data\":\"${v.data}\""))
        }
    }

    /** Resposta do servidor antigo, sem `data_local`, decodificada do JSON como chega da rede. */
    @Test fun respostaSemDataLocal() {
        val v = vetores.respostaSemDataLocal
        for (iso in v.instantes) {
            val corpo = """{"id":1,"client_id":"c1","data":"$iso","saldo":100}"""
            val dto = jsonDaAPI.decodeFromString(DiaSoftexResponse.serializer(), corpo)
            assertNull(dto.dataLocal)
            assertEquals(iso, dia(v.dia), dto.dataDoDia())
        }
    }

    /** Os instantes do banco antigo viram o mesmo dia com o celular em qualquer fuso do arquivo. */
    @Test fun migracao() {
        val v = vetores.migracao
        for (id in v.fusosDoCelular) {
            mudarFusoDoCelular(id)
            for (iso in v.instantes) {
                assertEquals(
                    "$iso com o celular em $id",
                    dia(v.dia),
                    DiaDoCalendario.diaDeCalendario(instante(iso)),
                )
            }
        }
    }
}
