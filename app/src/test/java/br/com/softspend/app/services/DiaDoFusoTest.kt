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
 * O dia da viagem não depende do fuso do celular (docs/fuso-horario.md §4.2):
 * gravado como meia-noite UTC, lido de volta como a mesma data em São Paulo,
 * Paris, Auckland ou Honolulu — inclusive quando o fuso muda depois de gravar.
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
    private fun julho(n: Int): LocalDate = LocalDate.of(2026, 7, n)
    private fun meiaNoiteUtc(n: Int): Instant = Instant.parse("2026-07-%02dT00:00:00Z".format(n))

    private suspend fun criar(destino: String, ida: Int, volta: Int): UUID {
        repo.criarViagem(destino, julho(ida), julho(volta), BigDecimal("300"))
        return repo.observarViagens().first().single { it.titulo == destino }.id
    }

    private suspend fun datas(cicloId: UUID): List<LocalDate> = repo.observarViagem(cicloId).first()!!.dias.map { it.data }

    private suspend fun instantesNoBanco(cicloId: UUID): List<Instant> =
        s.banco.diaDao().listarDaViagem(cicloId, s.userId).filter { it.deletadoEm == null }.map { it.data }.sorted()

    // region Gravar e ler

    @Test fun criarViagemGravaAMeiaNoiteUtcEmQualquerFuso() = runTest {
        for (fuso in fusos) {
            mudarFuso(fuso)
            val id = criar("Viagem $fuso", 21, 23)
            assertEquals(fuso, listOf(meiaNoiteUtc(21), meiaNoiteUtc(22), meiaNoiteUtc(23)), instantesNoBanco(id))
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

    // region Editar depois de trocar de fuso

    /** Mesmas datas depois de trocar de fuso: nenhum dia apagado, nenhum gasto apagado, nenhum dia novo. */
    @Test fun editarComAsMesmasDatasDepoisDeTrocarOFusoNaoApagaNada() = runTest {
        mudarFuso("Europe/Paris")
        val id = criar("Paris", 21, 23)
        val dia21 = s.banco.diaDao().listarDaViagem(id, s.userId).single { it.data == meiaNoiteUtc(21) }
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
        s.inserirGasto(porData.getValue(meiaNoiteUtc(21)).id, titulo = "No 21")
        s.inserirGasto(porData.getValue(meiaNoiteUtc(23)).id, titulo = "No 23")

        mudarFuso("America/Sao_Paulo")
        repo.editarViagem(id, "Paris", julho(21), julho(22), BigDecimal("200"))

        val apagados = s.banco.diaDao().listarDaViagem(id, s.userId).filter { it.deletadoEm != null }
        assertEquals(listOf(meiaNoiteUtc(23)), apagados.map { it.data })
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
            val inicio = cicloDoInicio(viagens, julho(22))
            assertEquals(fuso, "Agora", inicio?.titulo)
            assertEquals(fuso, EstadoViagem.Durante(dia = 2, de = 3), ResumoViagem(inicio, julho(22)).estado)
            val grupos = gruposViagens(viagens, inicio, julho(22))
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
