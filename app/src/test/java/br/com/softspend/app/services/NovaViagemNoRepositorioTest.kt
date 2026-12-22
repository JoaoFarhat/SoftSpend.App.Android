package br.com.softspend.app.services

import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.cicloDoInicio
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Os casos do `FormularioViagemTests` e do `EncurtarViagemTests` do iOS que
 * gravam ou leem pelo repositório (Room em memória): criar pelo formulário,
 * o teto de valor, criar no período de outra viagem e os gastos/dias já
 * apagados, que não chegam ao domínio e por isso não entram no aviso.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class NovaViagemNoRepositorioTest {

    private val s = CenarioDeSync()
    private val repo = RepositorioViagens(
        banco = s.banco,
        api = br.com.softspend.app.network.FakeListasAPI(),
        usuarioAtual = { s.usuario.id },
        estaConectado = { false },
        semEspaco = { false },
        relogio = s.relogio,
    )
    private val fuso: ZoneId = ZoneId.systemDefault()
    private val hoje: LocalDate = LocalDate.ofInstant(s.relogio.instant(), fuso)

    @After fun fechar() = s.close()

    /** O `dia.data` do Room para a data [d]: a própria data de calendário (docs/fuso-horario.md §3). */
    private fun inst(d: LocalDate): LocalDate = d
    private fun setembro(dia: Int): LocalDate = LocalDate.of(2026, 9, dia)

    // region FormularioViagemTests (os que salvam)

    @Test fun criarViagemDeSeisDiasDigitandoSoADiariaSalvaTotal2700() = runTest {
        val f = FormularioViagem.novo(ida = hoje, volta = hoje.plusDays(5), hoje = hoje)
            .copy(destino = "Cuiabá, MT")
            .editarDiaria("450")
        assertNull(f.erro)
        repo.criarViagem(f.destino, f.ida, f.volta, f.total!!)

        val viagem = repo.observarViagens().first().single()
        assertValor("2700", viagem.valorTotal)
        assertValor("450", viagem.diaria)
        assertEquals(6, viagem.dias.size)
    }

    /** R$ 99.999.999,99 ainda salva (o teto do servidor). */
    @Test fun totalNoTetoDoServidorSalva() = runTest {
        val f = FormularioViagem.novo(ida = hoje, volta = hoje.plusDays(5), hoje = hoje)
            .copy(destino = "Cuiabá, MT")
            .editarTotal("99.999.999,99")
        assertNull(f.erro)
        repo.criarViagem(f.destino, f.ida, f.volta, f.total!!)

        assertValor("99999999.99", repo.observarViagens().first().single().valorTotal)
    }

    /** Criar uma viagem no período de outra em andamento não tira a atual do início. */
    @Test fun criarViagemNoPeriodoDeOutraMantemAAtiva() = runTest {
        repo.criarViagem("Em andamento", hoje.minusDays(2), hoje.plusDays(3), BigDecimal("600"))
        repo.criarViagem("Nova", hoje, hoje.plusDays(5), BigDecimal("600"))

        val viagens = repo.observarViagens().first()
        assertEquals(2, viagens.size)
        assertEquals("Em andamento", cicloDoInicio(viagens, hoje, fuso)?.titulo)
    }

    // endregion

    // region EncurtarViagemTests (o que já foi apagado)

    @Test fun gastoJaApagadoNaoConta() = runTest {
        val ciclo = s.inserirCiclo()
        val fora = s.inserirDia(ciclo.id, data = inst(setembro(6)))
        s.inserirGasto(fora.id)
        val apagado = s.inserirGasto(fora.id)
        s.alterarGasto(apagado.id) { it.copy(deletadoEm = s.agora) }

        val viagem = repo.observarViagem(ciclo.id).first()
        assertNotNull(viagem)
        assertEquals(1, EncurtarViagem.gastosForaDoPeriodo(viagem!!.dias, setembro(1), setembro(4)))
    }

    @Test fun diaJaApagadoNaoContaGastosDele() = runTest {
        val ciclo = s.inserirCiclo()
        val fora = s.inserirDia(ciclo.id, data = inst(setembro(6)))
        s.inserirGasto(fora.id)
        s.alterarDia(fora.id) { it.copy(deletadoEm = s.agora) }

        val viagem = repo.observarViagem(ciclo.id).first()
        assertNotNull(viagem)
        assertEquals(0, EncurtarViagem.gastosForaDoPeriodo(viagem!!.dias, setembro(1), setembro(4)))
    }

    /** O aviso conta exatamente o que o `editarViagem` apaga ao encurtar. */
    @Test fun avisoContaOQueEditarViagemApaga() = runTest {
        val ciclo = s.inserirCiclo()
        for (n in 1..6) {
            val dia = s.inserirDia(ciclo.id, data = inst(setembro(n)))
            if (n >= 4) s.inserirGasto(dia.id)
        }
        val antes = repo.observarViagem(ciclo.id).first()!!
        val emRisco = EncurtarViagem.gastosForaDoPeriodo(antes.dias, setembro(1), setembro(4))
        assertEquals(2, emRisco)

        repo.editarViagem(ciclo.id, "Cuiabá, MT", setembro(1), setembro(4), BigDecimal("400"))

        val vivosDepois = s.gastos().count { it.deletadoEm == null }
        assertEquals(3 - emRisco, vivosDepois)
    }

    @Test fun editarViagemApagadaLancaENaoMudaNada() = runTest {
        val ciclo = s.inserirCiclo()
        s.inserirDia(ciclo.id, data = inst(setembro(1)))
        s.alterarCiclo(ciclo.id) {
            it.copy(deletadoEm = s.agora, syncStatusRaw = SyncStatus.SYNCED.valor)
        }
        val diasAntes = s.dias()

        val erro = esperarViagemApagada {
            repo.editarViagem(ciclo.id, "Recife, PE", setembro(1), setembro(4), BigDecimal("400"))
        }

        assertEquals(ViagemApagada.MENSAGEM, erro.message)
        val atual = s.ciclo(ciclo.id)!!
        assertEquals("Cuiabá, MT", atual.titulo)
        assertEquals(SyncStatus.SYNCED, atual.syncStatus)
        assertEquals(diasAntes, s.dias())
    }

    @Test fun editarViagemQueSumiuDoBancoTambemLanca() = runTest {
        val ciclo = s.inserirCiclo()
        s.inserirDia(ciclo.id, data = inst(setembro(1)))
        check(s.banco.cicloDao().apagar(ciclo.id, s.userId) == 1)

        val erro = esperarViagemApagada {
            repo.editarViagem(ciclo.id, "Recife, PE", setembro(1), setembro(4), BigDecimal("400"))
        }

        assertEquals(ViagemApagada.MENSAGEM, erro.message)
        assertTrue(s.ciclos().isEmpty())
        assertTrue(s.dias().isEmpty())
    }

    // endregion

    private suspend fun esperarViagemApagada(bloco: suspend () -> Unit): ViagemApagada {
        try {
            bloco()
        } catch (e: ViagemApagada) {
            return e
        }
        fail("esperava ViagemApagada")
        throw IllegalStateException()
    }
}
