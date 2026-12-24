package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.FakeListasAPI
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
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
 * `ComparacaoViagensTests.swift` do iOS sobre `services/ComparacaoViagens.kt`:
 * quais viagens entram na comparação, a ordem, os totais e a sugestão de
 * diária da próxima viagem.
 *
 * Diferença com o iOS: lá `comparar` filtra `deletadoEm` dentro da função;
 * aqui a lista já chega só com o que está vivo (`observarViagens`), então os
 * testes de filtragem rodam com Room em memória e o [RepositorioViagens] —
 * viagem, dia e gasto apagados saem no repositório, não na função. Os testes
 * de desempate chamam `comparar` direto, com a lista em duas ordens.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ComparacaoViagensTest {

    private val userId = "u1"
    private val idEmpateA = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val idEmpateB = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val idEmpateC = UUID.fromString("00000000-0000-0000-0000-00000000000c")
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val contexto: Context get() = ApplicationProvider.getApplicationContext()
    private var banco: SoftSpendDatabase? = null

    @After fun fechar() { banco?.close() }

    private fun banco(): SoftSpendDatabase = banco ?: bancoEmMemoria(contexto).also { banco = it }

    private fun repositorio() = RepositorioViagens(
        banco = banco(),
        api = FakeListasAPI(),
        usuarioAtual = { userId },
        estaConectado = { true },
        semEspaco = { false },
    )

    // region Montagem (os mesmos helpers do teste do iOS)

    /** "20/07" vira 2026-07-20. */
    private fun d(s: String): LocalDate {
        val p = s.split("/").map { it.toInt() }
        return LocalDate.of(2026, p[1], p[0])
    }

    private fun dec(s: String) = BigDecimal(s)

    /** O `deletadoEm` dos marcados (20/07, como no iOS). */
    private val apagadoEm: Instant get() = d("20/07").atStartOfDay(fuso).toInstant()

    /** Ciclo com um dia por data entre [de] e [ate] (dias do mês [mes]). */
    private suspend fun ciclo(
        titulo: String = "Cuiabá, MT",
        de: Int,
        ate: Int,
        mes: Int = 7,
        diaria: BigDecimal = dec("450"),
        papel: String = PapelNaViagem.DONO,
        membros: List<MembroDaViagem> = emptyList(),
    ): CicloSoftex {
        val c = CicloSoftex(
            userId = userId,
            valorTotal = diaria.multiply(BigDecimal(ate - de + 1)),
            gastoTotal = BigDecimal.ZERO,
            diaria = diaria,
            periodo = "",
            titulo = titulo,
            papel = papel,
            membros = membros,
        )
        check(banco().cicloDao().inserir(c, userId))
        for (n in de..ate) {
            val data = LocalDate.of(2026, mes, n)
            check(banco().diaDao().inserir(DiaSoftex(cicloId = c.id, data = data, saldo = diaria), userId))
        }
        return c
    }

    private suspend fun dia(c: CicloSoftex, n: Int, mes: Int = 7): DiaSoftex =
        banco().diaDao().listarDaViagem(c.id, userId).first {
            it.data == LocalDate.of(2026, mes, n)
        }

    private suspend fun gasto(
        valor: String,
        em: DiaSoftex,
        categoria: Categoria = Categoria.ALIMENTACAO,
        deletado: Boolean = false,
        lancadoPor: String? = null,
    ): GastosDia {
        var g = GastosDia(diaId = em.id, valor = dec(valor), titulo = "x", categoria = categoria)
        if (deletado) g = g.copy(deletadoEm = apagadoEm)
        if (lancadoPor != null) g = g.copy(lancadoPor = lancadoPor)
        check(banco().gastoDao().inserir(g, userId))
        return g
    }

    /** Viagem encerrada com [total] gasto no primeiro dia, terminando em [fimDia]/[mes]. */
    private suspend fun viagemComTotal(
        total: String,
        fimDia: Int,
        mes: Int = 7,
        dias: Int = 2,
        diaria: BigDecimal = dec("100"),
        titulo: String = "V",
    ): CicloSoftex {
        val c = ciclo(titulo = titulo, de = fimDia - dias + 1, ate = fimDia, mes = mes, diaria = diaria)
        gasto(total, em = dia(c, fimDia - dias + 1, mes))
        return c
    }

    private fun idFixo(n: Int) = UUID.fromString(
        "00000000-0000-0000-0000-" + n.toString(16).padStart(12, '0'),
    )

    private fun viagemComparavel(id: UUID, fimDia: Int, mes: Int = 7, titulo: String = "V"): Viagem {
        val fim = LocalDate.of(2026, mes, fimDia)
        val base = viagemDeTeste(
            titulo = titulo, ida = fim.minusDays(1), volta = fim,
            total = dec("200"), diaria = dec("100"),
        ).copy(id = id)
        return base.copy(
            dias = base.dias.mapIndexed { indice, dia ->
                if (indice == 0) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id))) else dia
            },
        )
    }

    private suspend fun comparar(hoje: String = "20/07"): List<ComparacaoViagens.ViagemComparada> =
        ComparacaoViagens.comparar(repositorio().observarViagens().first(), d(hoje))

    // endregion

    @Test fun entraSoAEncerradaComGastoVivo() = runTest {
        val andamento = ciclo(titulo = "Andamento", de = 18, ate = 25)
        gasto("10", em = dia(andamento, 20))
        val futura = ciclo(titulo = "Futura", de = 1, ate = 3, mes = 8)
        gasto("10", em = dia(futura, 1, 8))
        val apagada = ciclo(titulo = "Apagada", de = 1, ate = 3, mes = 6)
        gasto("10", em = dia(apagada, 1, 6))
        check(banco().cicloDao().atualizar(apagada.copy(deletadoEm = apagadoEm), userId))
        ciclo(titulo = "Sem gasto", de = 5, ate = 8, mes = 6)
        val soApagado = ciclo(titulo = "Só apagado", de = 10, ate = 12, mes = 6)
        gasto("10", em = dia(soApagado, 10, 6), deletado = true)
        val valida = ciclo(titulo = "Válida", de = 1, ate = 4)
        gasto("10", em = dia(valida, 2))

        val lista = comparar()
        assertEquals(listOf(valida.id), lista.map { it.cicloId })
        assertEquals("Válida", lista.first().titulo)
    }

    /** Viagem de convidado não entra na comparação, mesmo com gastos de outras contas. */
    @Test fun viagemDeConvidadoFicaForaDaComparacaoMesmoComGastosDeOutrasContas() = runTest {
        val convidada = ciclo(
            titulo = "Convidada",
            de = 1,
            ate = 4,
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
                MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO),
            ),
        )
        gasto("100", em = dia(convidada, 1), categoria = Categoria.ALIMENTACAO, lancadoPor = "dono-1")
        gasto("50", em = dia(convidada, 2), categoria = Categoria.TRANSPORTE, lancadoPor = "conv-2")
        val propria = viagemComTotal("300", fimDia = 7, dias = 3, titulo = "Própria")

        val viagens = repositorio().observarViagens().first()
        val lida = viagens.single { it.id == convidada.id }
        assertEquals(PapelNaViagem.CONVIDADO, lida.papel)
        assertEquals(
            setOf("dono-1", "conv-2"),
            lida.dias.flatMap { it.gastos }.mapNotNull { it.lancadoPor }.toSet(),
        )

        val lista = ComparacaoViagens.comparar(viagens, d("20/07"))
        assertEquals(listOf(propria.id), lista.map { it.cicloId })
        val v = lista.single()
        assertEquals(3, v.dias)
        assertValor("300", v.gastoTotal)
        assertValor("100", v.mediaPorDia)
    }

    @Test fun ordemDoFimMaisRecenteParaAMaisAntiga() = runTest {
        val antiga = ciclo(titulo = "Antiga", de = 1, ate = 3, mes = 6)
        gasto("10", em = dia(antiga, 1, 6))
        val recente = ciclo(titulo = "Recente", de = 10, ate = 12)
        gasto("10", em = dia(recente, 10))
        val meio = ciclo(titulo = "Meio", de = 20, ate = 22, mes = 6)
        gasto("10", em = dia(meio, 20, 6))

        val lista = comparar()
        assertEquals(listOf("Recente", "Meio", "Antiga"), lista.map { it.titulo })
        assertEquals(LocalDate.of(2026, 7, 12), lista.first().fim)
    }

    @Test fun empateNoFimOrdenaPelosIdsEmMinusculas() {
        val a = viagemComparavel(idEmpateA, fimDia = 10, titulo = "A")
        val b = viagemComparavel(idEmpateB, fimDia = 10, titulo = "B")
        val c = viagemComparavel(idEmpateC, fimDia = 10, titulo = "C")

        val primeira = ComparacaoViagens.comparar(listOf(c, a, b), d("20/07"))
        val segunda = ComparacaoViagens.comparar(listOf(b, c, a), d("20/07"))

        assertEquals(primeira, segunda)
        assertEquals(listOf(idEmpateA, idEmpateB, idEmpateC), primeira.map { it.cicloId })
    }

    @Test fun empateNaDecimaPosicaoCortaSempreAsMesmas() {
        val recentes = (11..19).map { n ->
            viagemComparavel(idFixo(0x100 + n), fimDia = n, titulo = "R$n")
        }
        val empatadas = listOf(
            viagemComparavel(idEmpateC, fimDia = 10, titulo = "C"),
            viagemComparavel(idEmpateA, fimDia = 10, titulo = "A"),
            viagemComparavel(idEmpateB, fimDia = 10, titulo = "B"),
        )

        val primeira = ComparacaoViagens.comparar(recentes + empatadas, d("25/07"))
        val segunda = ComparacaoViagens.comparar(recentes.reversed() + empatadas.reversed(), d("25/07"))

        assertEquals(primeira, segunda)
        assertEquals(10, primeira.size)
        assertEquals((19 downTo 11).map { idFixo(0x100 + it) } + idEmpateA, primeira.map { it.cicloId })
    }

    @Test fun gastoApagadoNaoEntraNoTotalNemNaCategoria() = runTest {
        val c = ciclo(de = 1, ate = 4)
        gasto("100", em = dia(c, 1))
        gasto("50", em = dia(c, 2), categoria = Categoria.TRANSPORTE, deletado = true)
        val v = comparar().first()
        assertValor("100", v.gastoTotal)
        assertValor("100", v.porCategoria[Categoria.ALIMENTACAO])
        assertNull(v.porCategoria[Categoria.TRANSPORTE])
    }

    @Test fun mediaDividePorTodosOsDiasMesmoComDiaSemGasto() = runTest {
        val c = ciclo(de = 1, ate = 4)  // 4 dias
        gasto("200", em = dia(c, 1))
        gasto("200", em = dia(c, 2))
        gasto("200", em = dia(c, 4))  // dia 3 sem gasto
        val v = comparar().first()
        assertEquals(4, v.dias)
        assertValor("600", v.gastoTotal)
        assertValor("150", v.mediaPorDia)
    }

    @Test fun mediaArredondaEm2Casas() = runTest {
        val c = ciclo(de = 1, ate = 3)
        gasto("100", em = dia(c, 1))
        assertValor("33.33", comparar().first().mediaPorDia)
    }

    @Test fun somaDasCategoriasDaOGastoTotal() = runTest {
        val c = ciclo(de = 1, ate = 3)
        gasto("100.50", em = dia(c, 1), categoria = Categoria.ALIMENTACAO)
        gasto("40.25", em = dia(c, 1), categoria = Categoria.TRANSPORTE)
        gasto("9.25", em = dia(c, 2), categoria = Categoria.LAZER)
        val v = comparar().first()
        assertValor("150", v.gastoTotal)
        assertValor("150", v.porCategoria.values.fold(BigDecimal.ZERO) { acc, x -> acc.add(x) })
        assertValor("9.25", v.porCategoria[Categoria.LAZER])
    }

    @Test fun diasAcimaDaDiariaBateComOResumoViagem() = runTest {
        val c = ciclo(de = 1, ate = 4, diaria = dec("100"))
        gasto("150", em = dia(c, 1))   // estourou
        gasto("50", em = dia(c, 2))
        gasto("300", em = dia(c, 3))   // estourou
        // dia 4 sem gasto
        val v = comparar().first()
        val viagem = repositorio().observarViagens().first().first { it.id == c.id }
        val resumo = ResumoViagem(viagem, d("20/07"))
        assertEquals(resumo.diasEstourados, v.diasAcimaDaDiaria)
        assertEquals(2, v.diasAcimaDaDiaria)
    }

    @Test fun limitaEm10Viagens() = runTest {
        for (m in 1..11) viagemComTotal("50", fimDia = 2, mes = m, titulo = "V$m")
        val lista = comparar(hoje = "20/12")
        assertEquals(10, lista.size)
        assertEquals("V11", lista.first().titulo)
        assertEquals("V2", lista.last().titulo)
        assertTrue(lista.none { it.titulo == "V1" })
    }

    @Test fun sugestaoComMedias150172210Da175() = runTest {
        viagemComTotal("600", fimDia = 5, dias = 4, titulo = "A")   // média 150
        viagemComTotal("688", fimDia = 10, dias = 4, titulo = "B")  // média 172
        viagemComTotal("420", fimDia = 15, dias = 2, titulo = "C")  // média 210
        val lista = comparar()
        lista.forEachIndexed { i, v -> assertValor(listOf("210", "172", "150")[i], v.mediaPorDia) }
        assertValor("175", ComparacaoViagens.sugestaoDiaria(lista))
    }

    @Test fun sugestaoComUmaViagemOuNenhumaDaNil() = runTest {
        assertNull(ComparacaoViagens.sugestaoDiaria(emptyList()))
        viagemComTotal("300", fimDia = 5, titulo = "A")
        assertNull(ComparacaoViagens.sugestaoDiaria(comparar()))
    }

    @Test fun sugestaoUsaSoAs5MaisRecentes() = runTest {
        // As 5 mais recentes têm médias 140–180 → mediana 160. A mais antiga
        // (média 500) ficaria fora: com ela a mediana seria 165.
        listOf("360", "340", "320", "300", "280").forEachIndexed { i, total ->
            viagemComTotal(total, fimDia = 28 - i * 5, mes = 6, titulo = "R$i")
        }
        viagemComTotal("1000", fimDia = 2, mes = 6, titulo = "Antiga")
        val lista = comparar()
        assertEquals(6, lista.size)
        assertEquals("R0", lista.first().titulo)
        assertValor("160", ComparacaoViagens.sugestaoDiaria(lista))
    }

    // region Viagem incompleta no aparelho (gêmeo de `viagemIncompletaParaComparacao` do iOS)

    /** Viagem pura com [gastos] no primeiro dia e o `gasto_total` gravado [gastoTotal] (padrão: a soma). */
    private fun viagemPura(
        ida: LocalDate,
        volta: LocalDate,
        gastos: List<String>,
        gastoTotal: String? = null,
        titulo: String = "V",
    ): Viagem {
        val base = viagemDeTeste(titulo = titulo, ida = ida, volta = volta, diaria = dec("100"))
        val soma = gastos.fold(BigDecimal.ZERO) { acc, v -> acc.add(dec(v)) }
        return base.copy(
            gastoTotal = gastoTotal?.let { dec(it) } ?: soma,
            dias = base.dias.mapIndexed { i, dia ->
                if (i == 0) dia.copy(gastos = gastos.map { gastoDeTeste(valor = dec(it), diaId = dia.id) }) else dia
            },
        )
    }

    @Test fun encerradaQueNaoBateComOGastoTotalEIncompleta() {
        val v = viagemPura(d("01/07"), d("03/07"), listOf("100"), gastoTotal = "150")
        assertTrue(ComparacaoViagens.viagemIncompletaParaComparacao(v, d("20/07")))
    }

    @Test fun encerradaQueBateNaoEIncompletaMesmoComOutraEscala() {
        val v = viagemPura(d("01/07"), d("03/07"), listOf("60", "40"), gastoTotal = "100.00")
        assertFalse(ComparacaoViagens.viagemIncompletaParaComparacao(v, d("20/07")))
    }

    @Test fun emAndamentoEProximaNuncaSaoIncompletas() {
        val andamento = viagemPura(d("18/07"), d("25/07"), listOf("10"), gastoTotal = "999")
        val proxima = viagemPura(d("01/08"), d("03/08"), emptyList(), gastoTotal = "999")
        assertFalse(ComparacaoViagens.viagemIncompletaParaComparacao(andamento, d("20/07")))
        assertFalse(ComparacaoViagens.viagemIncompletaParaComparacao(proxima, d("20/07")))
    }

    @Test fun sugestaoDasViagensNaoERebaixadaPorViagemIncompleta() {
        val a = viagemPura(d("01/06"), d("04/06"), listOf("600"), titulo = "A")     // média 150
        val b = viagemPura(d("07/06"), d("10/06"), listOf("688"), titulo = "B")     // média 172
        // A mais recente só tem R$ 20 no aparelho de R$ 500 gravados: média 10, que puxaria a mediana para baixo.
        val incompleta = viagemPura(d("01/07"), d("02/07"), listOf("20"), gastoTotal = "500", titulo = "C")
        val viagens = listOf(a, b, incompleta)

        // Sem o filtro a mediana de 10, 150 e 172 seria 150.
        assertValor("150", ComparacaoViagens.sugestaoDiaria(ComparacaoViagens.comparar(viagens, d("20/07"))))
        // Com o filtro: mediana de 150 e 172 = 161, arredondada para 165.
        assertValor("165", ComparacaoViagens.sugestaoDiaria(viagens, d("20/07")))
    }

    @Test fun sugestaoDasViagensComUmaSoCompletaDaNil() {
        val a = viagemPura(d("01/06"), d("04/06"), listOf("600"))
        val incompleta = viagemPura(d("01/07"), d("02/07"), listOf("20"), gastoTotal = "500")
        assertNull(ComparacaoViagens.sugestaoDiaria(listOf(a, incompleta), d("20/07")))
    }

    // endregion
}
