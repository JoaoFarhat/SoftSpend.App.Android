package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * As preferências dos avisos nas SharedPreferences `avisos`
 * (`preferenciaLigadaPorPadraoEChavesGuardadas` e
 * `registrarGuardaSoAs120MaisRecentes` do iOS).
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class AvisosSalvosTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val preferencias get() = contexto.getSharedPreferences(AvisosSalvos.ARQUIVO, Context.MODE_PRIVATE)
    private val ciclo = "11111111-2222-3333-4444-555555555555"

    @Before fun limpar() {
        preferencias.edit().clear().commit()
    }

    @Test fun preferenciaLigadaPorPadraoEChavesGuardadas() {
        val guarda = AvisosSalvos(contexto)
        assertTrue(guarda.ativos.value)

        guarda.gravarAtivos(false)
        assertFalse(guarda.ativos.value)
        assertFalse("lido de novo do arquivo", AvisosSalvos(contexto).ativos.value)

        assertTrue(guarda.avisados().isEmpty())
        guarda.registrar(setOf("80-$ciclo-2025-07-21"))
        guarda.registrar(setOf("passou-$ciclo-2025-07-21"))
        assertEquals(setOf("80-$ciclo-2025-07-21", "passou-$ciclo-2025-07-21"), AvisosSalvos(contexto).avisados())
        assertEquals(
            setOf("80-$ciclo-2025-07-21", "passou-$ciclo-2025-07-21"),
            preferencias.getStringSet(AvisoDiaria.CHAVE_ENVIADOS, null),
        )
    }

    @Test fun registrarGuardaSoAs120MaisRecentes() {
        val guarda = AvisosSalvos(contexto)
        val base = LocalDate.of(2025, 1, 1)
        guarda.registrar((0L until 130L).map { "80-$ciclo-${base.plusDays(it)}" }.toSet())

        val guardadas = AvisosSalvos(contexto).avisados()
        assertEquals(120, guardadas.size)
        assertFalse("80-$ciclo-2025-01-10" in guardadas)
        assertTrue("80-$ciclo-2025-01-11" in guardadas)
        assertTrue("80-$ciclo-2025-05-10" in guardadas)
    }

    @Test fun esquecerTiraSoAsChavesPassadas() {
        val guarda = AvisosSalvos(contexto)
        val manter = "80-$ciclo-2025-07-20"
        val esquecer1 = "80-$ciclo-2025-07-21"
        val esquecer2 = "passou-$ciclo-2025-07-21"
        guarda.registrar(setOf(manter, esquecer1, esquecer2))

        guarda.esquecer(setOf(esquecer1, esquecer2, "passou-$ciclo-2025-07-22"))

        assertEquals(setOf(manter), AvisosSalvos(contexto).avisados())
        assertEquals(setOf(manter), preferencias.getStringSet(AvisoDiaria.CHAVE_ENVIADOS, null))
    }

    @Test fun permissaoPedidaComecaFalsaEFicaGravada() {
        val guarda = AvisosSalvos(contexto)
        assertFalse(guarda.permissaoPedida)
        guarda.permissaoPedida = true
        assertTrue(AvisosSalvos(contexto).permissaoPedida)
    }
}
