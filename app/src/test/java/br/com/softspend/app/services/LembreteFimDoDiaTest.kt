package br.com.softspend.app.services

import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Porta dos casos de `LembreteFimDoDiaTests.swift` do iOS, com fuso fixo de
 * São Paulo e viagens de julho de 2026. No Android o `Viagem` de domínio já
 * chega sem viagens/dias/gastos apagados, então o filtro deles não se repete aqui.
 */
class LembreteFimDoDiaTest {
    private val fuso = ZoneId.of("America/Sao_Paulo")

    private fun d(diaDoMes: Int): LocalDate = LocalDate.of(2026, 7, diaDoMes)

    private fun agora(diaDoMes: Int, hora: Int = 10, minuto: Int = 0): Instant =
        LocalDateTime.of(2026, 7, diaDoMes, hora, minuto).atZone(fuso).toInstant()

    private fun viagem(titulo: String = "Cuiabá, MT", de: Int, ate: Int): Viagem =
        viagemDeTeste(titulo = titulo, ida = d(de), volta = d(ate))

    private fun comGastoNoDia(viagem: Viagem, diaDoMes: Int, lancadoPor: String? = null): Viagem {
        val data = d(diaDoMes)
        return viagem.copy(
            dias = viagem.dias.map { dia ->
                if (dia.data == data) {
                    dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id).copy(lancadoPor = lancadoPor)))
                } else {
                    dia
                }
            },
        )
    }

    private fun planejar(
        viagens: List<Viagem>,
        agora: Instant,
        hora: Int = 20,
        maxDias: Int = 14,
    ) = LembreteFimDoDia.planejar(
        viagens = viagens,
        agora = agora,
        fuso = fuso,
        hora = hora,
        maxDias = maxDias,
    )

    private fun id(viagem: Viagem, dia: String) = "lembrete-${viagem.id}-$dia"

    // region Dias e horários

    @Test fun viagemDeCincoDiasNoSegundoDiaDaQuatroLembretes() {
        val v = viagem(de = 20, ate = 24)

        val r = planejar(listOf(v), agora(21, hora = 10))

        assertEquals(
            listOf(id(v, "2026-07-21"), id(v, "2026-07-22"), id(v, "2026-07-23"), id(v, "2026-07-24")),
            r.map { it.id },
        )
        assertEquals(listOf(d(21), d(22), d(23), d(24)), r.map { it.dia })
        assertTrue(r.all { it.hora == 20 })
        assertTrue(r.all { it.titulo == "Você não lançou nada hoje em Cuiabá" })
        assertTrue(r.all { it.corpo == "Lance agora para a diária e o relatório ficarem certos." })
        assertFalse(r.joinToString(" ") { "${it.titulo} ${it.corpo}" }.contains("R$"))
    }

    @Test fun comGastoHojeDaTresLembretes() {
        val v = comGastoNoDia(viagem(de = 20, ate = 24), 21)

        val r = planejar(listOf(v), agora(21, hora = 10))

        assertEquals(
            listOf(id(v, "2026-07-22"), id(v, "2026-07-23"), id(v, "2026-07-24")),
            r.map { it.id },
        )
    }

    /** Na viagem de convidado, o gasto de outra pessoa já marca o dia como lançado. */
    @Test fun gastoDeOutraContaEmViagemDeConvidadoTiraOLembreteDoDia() {
        val convidada = viagem(de = 20, ate = 24).copy(
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
            ),
        )
        val v = comGastoNoDia(convidada, 21, lancadoPor = "dono-1")

        val r = planejar(listOf(v), agora(21, hora = 10))

        assertEquals(
            listOf(id(v, "2026-07-22"), id(v, "2026-07-23"), id(v, "2026-07-24")),
            r.map { it.id },
        )
        assertTrue(r.none { it.dia == d(21) })
    }

    @Test fun gastoEmDiaFuturoTiraSoEsseDia() {
        val v = comGastoNoDia(viagem(de = 20, ate = 24), 22)

        val r = planejar(listOf(v), agora(21, hora = 10))

        assertEquals(
            listOf(id(v, "2026-07-21"), id(v, "2026-07-23"), id(v, "2026-07-24")),
            r.map { it.id },
        )
    }

    @Test fun naHoraExataHojeAindaEntraEDepoisDaHoraSai() {
        val v = viagem(de = 20, ate = 24)

        val naHora = planejar(listOf(v), agora(21, hora = 20, minuto = 0))
        val depois = planejar(listOf(v), agora(21, hora = 20, minuto = 1))

        assertEquals(4, naHora.size)
        assertEquals(d(21), naHora.first().dia)
        assertEquals(
            listOf(id(v, "2026-07-22"), id(v, "2026-07-23"), id(v, "2026-07-24")),
            depois.map { it.id },
        )
    }

    @Test fun horaConfiguravelValeParaOCorte() {
        val v = viagem(de = 20, ate = 24)

        assertEquals(4, planejar(listOf(v), agora(21, hora = 8, minuto = 59), hora = 9).size)
        assertEquals(3, planejar(listOf(v), agora(21, hora = 9, minuto = 1), hora = 9).size)
    }

    // endregion

    // region Viagens fora da regra

    @Test fun viagemFuturaDaListaVazia() {
        val v = viagem(de = 22, ate = 24)
        assertTrue(planejar(listOf(v), agora(21, hora = 10)).isEmpty())
    }

    @Test fun viagemEncerradaDaListaVazia() {
        val v = viagem(de = 18, ate = 20)
        assertTrue(planejar(listOf(v), agora(21, hora = 10)).isEmpty())
    }

    @Test fun listaVaziaDaListaVazia() {
        assertTrue(planejar(emptyList(), agora(21, hora = 10)).isEmpty())
    }

    // endregion

    // region Limites, sobreposição e formato do id

    @Test fun viagemDeTrintaDiasDaNoMaximoQuatorze() {
        val v = viagem(de = 1, ate = 30)

        val r = planejar(listOf(v), agora(1, hora = 10))

        assertEquals(14, r.size)
        assertEquals(d(1), r.first().dia)
        assertEquals(d(14), r.last().dia)
    }

    @Test fun viagensSobrepostasDaoUmLembretePorDiaDaQueComecouPrimeiro() {
        val a = viagem(titulo = "Cuiabá, MT", de = 20, ate = 24)
        val b = viagem(titulo = "Belém, PA", de = 21, ate = 25)

        for (viagens in listOf(listOf(a, b), listOf(b, a))) {
            val r = planejar(viagens, agora(21, hora = 10))

            assertEquals(4, r.size)
            assertEquals(listOf(d(21), d(22), d(23), d(24)), r.map { it.dia })
            assertTrue(r.all { it.id.startsWith("lembrete-${a.id}-") })
            assertTrue(r.none { it.id.startsWith("lembrete-${b.id}-") })
            assertTrue(r.all { it.titulo == "Você não lançou nada hoje em Cuiabá" })
        }
    }

    @Test fun maxDiasZeroEHoraForaDoDiaDaoListaVazia() {
        val v = viagem(de = 20, ate = 24)

        assertTrue(planejar(listOf(v), agora(21, hora = 10), maxDias = 0).isEmpty())
        assertTrue(planejar(listOf(v), agora(21, hora = 10), hora = 24).isEmpty())
    }

    @Test fun idUsaCalendarioIsoMesmoComLocaleNaoGregoriano() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale("th", "TH"))
            val v = viagem(de = 20, ate = 24)

            val r = planejar(listOf(v), agora(21, hora = 10))

            assertEquals("lembrete-${v.id}-2026-07-21", r.first().id)
        } finally {
            Locale.setDefault(original)
        }
    }

    // endregion
}
