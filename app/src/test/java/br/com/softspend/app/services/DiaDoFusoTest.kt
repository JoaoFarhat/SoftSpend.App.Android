package br.com.softspend.app.services

import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import br.com.softspend.app.models.gruposViagens
import br.com.softspend.app.network.FakeListasAPI
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O dia da viagem não depende do fuso do celular (docs/fuso-horario.md §3):
 * gravado como a data de calendário (`"yyyy-MM-dd"` no Room), lido de volta
 * como a mesma data em São Paulo, Paris, Auckland ou Honolulu — inclusive
 * quando o fuso muda depois de gravar.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class DiaDoFusoTest {
    private val fusoOriginal: TimeZone = TimeZone.getDefault()
    private val fusos = listOf("America/Sao_Paulo", "Europe/Paris", "Pacific/Auckland", "Pacific/Honolulu")

    private val s = CenarioDeSync()
    private val repo = RepositorioViagens(
        banco = s.banco,
        api = FakeListasAPI(),
        usuarioAtual = { s.usuario.id },
        estaConectado = { false },
        semEspaco = { false },
        relogio = s.relogio,
    )

    @After fun fechar() {
        TimeZone.setDefault(fusoOriginal)
        s.close()
    }

    private fun mudarFuso(fuso: String) = TimeZone.setDefault(TimeZone.getTimeZone(fuso))
    private fun fusoAtual(): ZoneId = ZoneId.systemDefault()
    private fun julho(n: Int): LocalDate = LocalDate.of(2026, 7, n)

    private suspend fun criar(destino: String, ida: Int, volta: Int): UUID {
        repo.criarViagem(destino, julho(ida), julho(volta), BigDecimal("300"))
        return repo.observarViagens().first().single { it.titulo == destino }.id
    }

    private suspend fun datas(cicloId: UUID): List<LocalDate> = repo.observarViagem(cicloId).first()!!.dias.map { it.data }

    /** O texto cru da coluna `dia.data` dos dias vivos, sem passar pelo conversor do Room. */
    private fun textosNoBanco(cicloId: UUID): List<String> =
        s.banco.openHelper.readableDatabase.query(
            "SELECT data FROM dia WHERE cicloId = ? AND deletadoEm IS NULL ORDER BY data",
            arrayOf<Any>(cicloId.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    // region Gravar e ler

    @Test fun criarViagemGravaADataDeCalendarioEmQualquerFuso() = runTest {
        for (fuso in fusos) {
            mudarFuso(fuso)
            val id = criar("Viagem $fuso", 21, 23)
            assertEquals(fuso, listOf("2026-07-21", "2026-07-22", "2026-07-23"), textosNoBanco(id))
            assertEquals(fuso, listOf(julho(21), julho(22), julho(23)), datas(id))
        }
    }

    /** Grava em Paris e lê em São Paulo e em Honolulu: o dia não volta para 20/07. */
    @Test fun gravaEmParisELeEmOutrosFusos() = runTest {
        mudarFuso("Europe/Paris")
        val id = criar("Paris", 21, 23)
        for (fuso in fusos) {
            mudarFuso(fuso)
            assertEquals(fuso, listOf(julho(21), julho(22), julho(23)), datas(id))
        }
    }

    // endregion

    // region Viagem que cruza fuso

    /**
     * Viagem 21–23/07 criada em São Paulo; a pessoa voa para Tóquio. Um gasto
     * às 23h30 de 22/07 em Tóquio (14:30Z) vai para o dia 22 da viagem, e os
     * dias da viagem continuam 21–23 com o celular em Tóquio. O mesmo instante
     * lido em São Paulo seria 22/07 às 11h30 — também dia 22 —, e um gasto às
     * 23h30 de 21/07 em São Paulo (02:30Z do dia 22) fica no dia 21.
     */
    @Test fun viagemQueCruzaFusoPoeCadaGastoNoDiaCerto() = runTest {
        mudarFuso("America/Sao_Paulo")
        val id = criar("Tóquio", 21, 23)

        val noBrasil = Instant.parse("2026-07-22T02:30:00Z")
        val viagensNoBrasil = repo.observarViagens().first()
        val destinoNoBrasil = ViagemDoDia.viagemEDia(DiaDoCalendario.diaDoInstante(noBrasil, fusoAtual()), viagensNoBrasil, fusoAtual())
        assertEquals(julho(21), destinoNoBrasil?.dia?.data)

        mudarFuso("Asia/Tokyo")
        assertEquals(listOf(julho(21), julho(22), julho(23)), datas(id))
        val noJapao = Instant.parse("2026-07-22T14:30:00Z")
        val viagens = repo.observarViagens().first()
        val destino = ViagemDoDia.viagemEDia(DiaDoCalendario.diaDoInstante(noJapao, fusoAtual()), viagens, fusoAtual())
        assertEquals(id, destino?.viagem?.id)
        assertEquals(julho(22), destino?.dia?.data)
    }

    // endregion

    // region Editar depois de trocar de fuso

    /** Mesmas datas depois de trocar de fuso: nenhum dia apagado, nenhum gasto apagado, nenhum dia novo. */
    @Test fun editarComAsMesmasDatasDepoisDeTrocarOFusoNaoApagaNada() = runTest {
        mudarFuso("Europe/Paris")
        val id = criar("Paris", 21, 23)
        val dia21 = s.banco.diaDao().listarDaViagem(id, s.userId).single { it.data == julho(21) }
        s.inserirGasto(dia21.id)

        for (fuso in listOf("America/Sao_Paulo", "Pacific/Honolulu", "Pacific/Auckland")) {
            mudarFuso(fuso)
            repo.editarViagem(id, "Paris", julho(21), julho(23), BigDecimal("300"))

            val dias = s.banco.diaDao().listarDaViagem(id, s.userId)
            assertEquals(fuso, 3, dias.size)
            assertEquals(fuso, 0, dias.count { it.deletadoEm != null })
            assertNull(fuso, s.gastos().single().deletadoEm)
            assertEquals(fuso, listOf(julho(21), julho(22), julho(23)), datas(id))
        }
    }

    /** Encurtar (21–22 em vez de 21–23) depois de trocar o fuso apaga só o dia 23. */
    @Test fun encurtarDepoisDeTrocarOFusoApagaSoOUltimoDia() = runTest {
        mudarFuso("Europe/Paris")
        val id = criar("Paris", 21, 23)
        val porData = s.banco.diaDao().listarDaViagem(id, s.userId).associateBy { it.data }
        s.inserirGasto(porData.getValue(julho(21)).id, titulo = "No 21")
        s.inserirGasto(porData.getValue(julho(23)).id, titulo = "No 23")

        mudarFuso("America/Sao_Paulo")
        repo.editarViagem(id, "Paris", julho(21), julho(22), BigDecimal("200"))

        val apagados = s.banco.diaDao().listarDaViagem(id, s.userId).filter { it.deletadoEm != null }
        assertEquals(listOf(julho(23)), apagados.map { it.data })
        assertEquals(listOf("No 23"), s.gastos().filter { it.deletadoEm != null }.map { it.titulo })
        assertEquals(listOf(julho(21), julho(22)), datas(id))
    }

    // endregion

    // region Telas

    /** Resumo, viagem do início e grupos da viagem 21–23 com hoje = 22/07: iguais nos 4 fusos. */
    @Test fun resumoInicioEGruposIguaisEmQualquerFuso() = runTest {
        mudarFuso("Europe/Paris")
        criar("Agora", 21, 23)
        criar("Depois", 25, 27)
        criar("Antes", 10, 12)

        for (fuso in fusos) {
            mudarFuso(fuso)
            val viagens: List<Viagem> = repo.observarViagens().first()
            val inicio = cicloDoInicio(viagens, julho(22), fusoAtual())
            assertEquals(fuso, "Agora", inicio?.titulo)
            assertEquals(fuso, EstadoViagem.Durante(dia = 2, de = 3), ResumoViagem(inicio, julho(22)).estado)
            val grupos = gruposViagens(viagens, inicio, julho(22), fusoAtual())
            assertEquals(fuso, listOf("Depois"), grupos.proximas.map { it.titulo })
            assertEquals(fuso, listOf("Antes"), grupos.anteriores.map { it.titulo })
        }
    }

    // endregion

    // region diaDeCalendario

    /** A heurística de `docs/data-do-dia.md` §4: hora UTC ≥ 11 → dia seguinte. */
    @Test fun diaDeCalendarioPelaHoraUtc() {
        fun dia(instante: String) = DiaDoCalendario.diaDeCalendario(Instant.parse(instante))
        assertEquals(julho(21), dia("2026-07-21T00:00:00Z"))
        assertEquals(julho(21), dia("2026-07-21T03:00:00Z")) // meia-noite de São Paulo
        assertEquals(julho(21), dia("2026-07-21T10:00:00Z")) // meia-noite de Honolulu
        assertEquals(julho(22), dia("2026-07-21T11:00:00Z"))
        assertEquals(julho(22), dia("2026-07-21T22:00:00Z")) // meia-noite de Paris
        assertEquals(julho(22), dia("2026-07-21T18:30:00Z")) // meia-noite da Índia
    }

    // endregion
}
