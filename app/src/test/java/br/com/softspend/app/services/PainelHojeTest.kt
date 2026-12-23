package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaPainel
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.SituacaoHoje
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.ViagemDoPainel
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.CofreEmMemoria
import br.com.softspend.app.network.FakeListasAPI
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `PainelHojeTests.swift` do iOS (os 15 casos, §7.1 de
 * docs/paridade-android.md) sobre `models/PainelHoje.kt` e
 * `services/PainelHojeApp.kt`. Fuso fixo `America/Sao_Paulo`, para não
 * depender do fuso do CI.
 *
 * Diferença com o iOS: lá o `montar` filtra `deletadoEm` e o `userId`; aqui a
 * lista já chega só com o que é vivo e do usuário logado, então as viagens vêm
 * do [RepositorioViagens] real com Room em memória — os casos de "apagado não
 * conta" e "de outro usuário" provam o repositório, não só a função.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class PainelHojeTest {

    private val userId = "u1"
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco: SoftSpendDatabase = bancoEmMemoria(contexto)

    /** O arquivo de cada teste (o `UserDefaults(suiteName:)` próprio do iOS). */
    private val arquivo = File(contexto.cacheDir, "painel-${UUID.randomUUID()}.json")

    @After fun fechar() {
        banco.close()
        arquivo.delete()
    }

    private fun repositorio() = RepositorioViagens(
        banco = banco,
        api = FakeListasAPI(),
        usuarioAtual = { userId },
        estaConectado = { false },
        semEspaco = { false },
    )

    // region Apoio (os mesmos do teste do iOS)

    /** "11/07" às [hora]:[min] em São Paulo. */
    private fun d(s: String, hora: Int = 10, min: Int = 0): Instant {
        val p = s.split("/").map { it.toInt() }
        return LocalDateTime.of(2026, p[1], p[0], hora, min).atZone(fuso).toInstant()
    }

    private fun data(s: String): LocalDate = d(s).atZone(fuso).toLocalDate()

    private class ViagemDeTeste(val ciclo: CicloSoftex, val dias: Map<Int, DiaSoftex>)

    /** Viagem de 3 dias (10–12/07/2026), diária 180, do [dono]. */
    private suspend fun viagem(dono: String = userId): ViagemDeTeste {
        val c = CicloSoftex(
            userId = dono,
            valorTotal = BigDecimal("540"),
            gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("180"),
            periodo = "10/07 - 12/07",
            titulo = "Cuiabá, MT",
        )
        check(banco.cicloDao().inserir(c, dono))
        val dias = (10..12).associateWith { n ->
            DiaSoftex(cicloId = c.id, data = data("$n/07"), saldo = BigDecimal("180"))
                .also { check(banco.diaDao().inserir(it, dono)) }
        }
        return ViagemDeTeste(c, dias)
    }

    /** Viagem com dias contínuos no período, para comparar a escolha dos dois caminhos. */
    private suspend fun viagemNoPeriodo(
        titulo: String,
        inicio: LocalDate,
        fim: LocalDate,
        criadoEm: Instant,
    ): CicloSoftex {
        val formato = DateTimeFormatter.ofPattern("dd/MM")
        val c = CicloSoftex(
            userId = userId,
            valorTotal = BigDecimal("540"),
            gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("180"),
            periodo = "${inicio.format(formato)} - ${fim.format(formato)}",
            titulo = titulo,
            criadoEm = criadoEm,
        )
        check(banco.cicloDao().inserir(c, userId))
        var dia = inicio
        while (!dia.isAfter(fim)) {
            check(banco.diaDao().inserir(DiaSoftex(cicloId = c.id, data = dia, saldo = BigDecimal("180")), userId))
            dia = dia.plusDays(1)
        }
        return c
    }

    private suspend fun gasto(valor: String, em: DiaSoftex, deletado: Boolean = false, lancadoPor: String? = null) {
        var g = GastosDia(diaId = em.id, valor = BigDecimal(valor), titulo = "x", categoria = Categoria.ALIMENTACAO)
        if (deletado) g = g.copy(deletadoEm = d("11/07", 20))
        if (lancadoPor != null) g = g.copy(lancadoPor = lancadoPor)
        check(banco.gastoDao().inserir(g, userId))
    }

    private suspend fun montar(userId: String = this.userId, hoje: String = "11/07"): PainelHoje? {
        val dia = data(hoje)
        val viagens = repositorio().observarViagensDoPainel(flowOf(dia)).first()
        return PainelHojeApp.montar(viagens.atual, userId, dia, proxima = viagens.proxima)
    }

    private suspend fun atualizar(userId: String = this.userId, hoje: String = "11/07"): Boolean {
        val dia = data(hoje)
        val viagens = repositorio().observarViagensDoPainel(flowOf(dia)).first()
        return PainelHojeApp.atualizar(viagens.atual, userId, dia, arquivo, proxima = viagens.proxima)
    }

    private fun dec(s: String) = BigDecimal(s)

    private fun durante(livre: String, gasto: String, dia: Int, de: Int, saldoPrevisto: String? = null) =
        SituacaoHoje.Durante(dec(livre), dec(gasto), dia, de, saldoPrevisto?.let { dec(it) })

    private fun viagemDoPainel(inicio: LocalDate, fim: LocalDate): ViagemDoPainel {
        var dia = inicio
        val dias = mutableListOf<DiaPainel>()
        while (!dia.isAfter(fim)) {
            dias.add(DiaPainel(dia, BigDecimal.ZERO))
            dia = dia.plusDays(1)
        }
        return ViagemDoPainel(UUID.randomUUID(), "x", dec("180"), null, dias)
    }

    private fun painelComProxima(atual: ViagemDoPainel, proxima: ViagemDoPainel?) =
        PainelHoje(
            userId = userId,
            cicloId = atual.cicloId,
            cidade = atual.cidade,
            diaria = atual.diaria,
            total = atual.total,
            dias = atual.dias,
            proxima = proxima,
        )

    // endregion

    // region situacao

    /** Viagem de 3 dias, diária 180 e R$ 96 gastos hoje (2º dia): `Durante(84, 96, 2, 3)`. */
    @Test fun duranteComLivreEGastoDoDia() = runTest {
        val v = viagem()
        gasto("96", v.dias.getValue(11))

        val painel = montar()!!
        assertEquals(1, painel.versao)
        assertEquals(userId, painel.userId)
        assertEquals(v.ciclo.id, painel.cicloId)
        assertEquals("Cuiabá, MT", painel.cidade)
        assertEquals(0, painel.diaria.compareTo(dec("180")))
        assertEquals(0, painel.total!!.compareTo(dec("540")))
        assertEquals(listOf(data("10/07"), data("11/07"), data("12/07")), painel.dias.map { it.data })
        assertEquals(listOf("2026-07-10", "2026-07-11", "2026-07-12"), painel.dias.map { it.data.toString() })
        assertEquals(0, painel.dias[1].gasto.compareTo(dec("96")))

        assertEquals(durante("84", "96", 2, 3, "444"), painel.situacao(d("11/07"), fuso))
    }

    /** Na viagem de convidado, gasto lançado por outra conta vale igual na diária e no total. */
    @Test fun gastosDeOutrasContasEntramNaDiariaENoTotalDeConvidado() = runTest {
        val v = viagem()
        val convidada = v.ciclo.copy(
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
                MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO),
            ),
        )
        check(banco.cicloDao().atualizar(convidada, userId))
        gasto("20", v.dias.getValue(10), lancadoPor = "dono-1")
        gasto("10", v.dias.getValue(10), lancadoPor = "conv-2")
        gasto("70", v.dias.getValue(11), lancadoPor = "dono-1")
        gasto("26", v.dias.getValue(11), lancadoPor = "conv-2")

        val viagemLida = repositorio().observarViagens().first().first { it.id == v.ciclo.id }
        assertEquals(PapelNaViagem.CONVIDADO, viagemLida.papel)
        assertEquals(
            setOf("dono-1", "conv-2"),
            viagemLida.dias.flatMap { it.gastos }.mapNotNull { it.lancadoPor }.toSet(),
        )
        assertEquals(0, dec("126").compareTo(ResumoViagem(viagemLida, data("11/07")).gastoTotal))

        val painel = montar()!!
        assertEquals(0, painel.diaria.compareTo(dec("180")))
        assertEquals(0, painel.total!!.compareTo(dec("540")))
        assertEquals(0, painel.dias[0].gasto.compareTo(dec("30")))
        assertEquals(0, painel.dias[1].gasto.compareTo(dec("96")))
        val totalDosDias = painel.dias.fold(BigDecimal.ZERO) { acc, dia -> acc.add(dia.gasto) }
        assertEquals(0, dec("126").compareTo(totalDosDias))
        assertEquals(durante("84", "96", 2, 3, "384"), painel.situacao(d("11/07"), fuso))
    }

    /** Gasto apagado não entra no dia (o repositório já o tira da lista). */
    @Test fun apagadosNaoContam() = runTest {
        val v = viagem()
        gasto("96", v.dias.getValue(11), deletado = true)
        gasto("12", v.dias.getValue(11))

        val painel = montar()!!
        assertEquals(0, painel.dias[1].gasto.compareTo(dec("12")))
        assertEquals(durante("168", "12", 2, 3, "528"), painel.situacao(d("11/07"), fuso))
    }

    /** Dia apagado sai do resumo: o intervalo encolhe. */
    @Test fun diaApagadoEncolheAViagem() = runTest {
        val v = viagem()
        val dia10 = v.dias.getValue(10)
        check(banco.diaDao().atualizar(dia10.copy(deletadoEm = d("11/07")), userId))

        val painel = montar()!!
        assertEquals(listOf("2026-07-11", "2026-07-12"), painel.dias.map { it.data.toString() })
        assertEquals(durante("180", "0", 1, 2), painel.situacao(d("11/07"), fuso))
    }

    /** Passar da diária deixa o `livre` negativo — o widget mostra quanto estourou. */
    @Test fun livreNegativoQuandoPassaDaDiaria() = runTest {
        val v = viagem()
        gasto("200", v.dias.getValue(11))

        val painel = montar()!!
        assertEquals(durante("-20", "200", 2, 3, "340"), painel.situacao(d("11/07"), fuso))
    }

    @Test fun widgetEResumoViagemDaoOMesmoSaldoPrevisto() = runTest {
        val v = viagem()
        gasto("100", v.dias.getValue(10))
        gasto("96", v.dias.getValue(11))

        val viagens = repositorio().observarViagens().first()
        val viagem = viagens.first { it.id == v.ciclo.id }
        val resumo = ResumoViagem(viagem, data("11/07"))
        val painel = PainelHojeApp.montar(viagens, userId, data("11/07"), fuso)!!
        val situacao = painel.situacao(d("11/07"), fuso)

        assertTrue(situacao is SituacaoHoje.Durante)
        val durante = situacao as SituacaoHoje.Durante
        assertNotNull(resumo.saldoPrevisto)
        assertNotNull(durante.saldoPrevisto)
        assertEquals(0, resumo.saldoPrevisto!!.compareTo(durante.saldoPrevisto!!))
        assertEquals(0, dec("240").compareTo(durante.saldoPrevisto!!))
    }

    /** O mesmo resumo, relido depois da meia-noite, dá o dia seguinte com gasto 0 — sem regravar. */
    @Test fun depoisDaMeiaNoiteDiaSeguinteComGastoZero() = runTest {
        val v = viagem()
        gasto("96", v.dias.getValue(11))

        val painel = montar()!!
        assertEquals(durante("84", "96", 2, 3, "444"), painel.situacao(d("11/07", 23, 59), fuso))
        assertEquals(durante("180", "0", 3, 3, "396"), painel.situacao(d("12/07", 0, 1), fuso))
    }

    /** A acabando em D e B começando em D+1: à 00:01 de D+1 o resumo gravado já é o de B. */
    @Test fun depoisDaMeiaNoiteUsaAProximaViagemGravada() = runTest {
        val a = viagemNoPeriodo("Cuiabá, MT", data("10/07"), data("12/07"), d("01/07"))
        val b = viagemNoPeriodo("Campo Grande, MS", data("13/07"), data("15/07"), d("02/07"))

        val painel = montar(hoje = "12/07")!!
        PainelHoje.gravar(painel, arquivo)
        val lido = PainelHoje.ler(arquivo)!!

        assertEquals(a.id, lido.cicloId)
        assertEquals(b.id, lido.proxima?.cicloId)
        assertEquals(durante("180", "0", 1, 3), lido.situacao(d("13/07", 0, 1), fuso))
        assertEquals(b.id, lido.viagemDoDia(data("13/07")).cicloId)
        assertEquals("Campo Grande, MS", lido.viagemDoDia(data("13/07")).cidade)
    }

    /** Sem a próxima gravada, o mesmo instante depois do fim continua "Encerrada". */
    @Test fun depoisDaMeiaNoiteSemProximaDevolveEncerrada() = runTest {
        viagemNoPeriodo("Cuiabá, MT", data("10/07"), data("12/07"), d("01/07"))

        val painel = montar(hoje = "12/07")!!

        assertNull(painel.proxima)
        assertEquals(SituacaoHoje.Encerrada, painel.situacao(d("13/07", 0, 1), fuso))
    }

    @Test fun proximaComecandoDoisDiasDepoisDoFimEntraNoPainel() = runTest {
        viagemNoPeriodo("Cuiabá, MT", data("10/07"), data("12/07"), d("01/07"))
        val b = viagemNoPeriodo("Campo Grande, MS", data("14/07"), data("15/07"), d("02/07"))

        val painel = montar(hoje = "12/07")!!

        assertEquals(b.id, painel.proxima?.cicloId)
        assertEquals(SituacaoHoje.Antes(1), painel.situacao(d("13/07", 0, 1), fuso))
        assertEquals(durante("180", "0", 1, 2), painel.situacao(d("14/07", 0, 1), fuso))
    }

    @Test fun viagemComecandoTresDiasDepoisDoFimNaoEntraNoPainel() = runTest {
        viagemNoPeriodo("Cuiabá, MT", data("10/07"), data("12/07"), d("01/07"))
        viagemNoPeriodo("Campo Grande, MS", data("15/07"), data("16/07"), d("02/07"))

        val painel = montar(hoje = "12/07")!!

        assertNull(painel.proxima)
    }

    /** Os desempates do `viagemDoDia` fora dos dois intervalos, espelhando o `cicloDoInicio`. */
    @Test fun viagemDoDiaForaDosIntervalos() {
        val atual = viagemDoPainel(data("10/07"), data("12/07"))
        val proxima = viagemDoPainel(data("14/07"), data("16/07"))
        val painel = painelComProxima(atual, proxima)

        // No buraco entre as duas, a próxima (é a mais perto de começar).
        assertEquals(proxima.cicloId, painel.viagemDoDia(data("13/07")).cicloId)
        // Antes das duas, a que começa primeiro.
        assertEquals(atual.cicloId, painel.viagemDoDia(data("09/07")).cicloId)
        // Depois das duas, a próxima (é a última a encerrar).
        assertEquals(proxima.cicloId, painel.viagemDoDia(data("17/07")).cicloId)
    }

    @Test fun viagemDoDiaNaSobreposicaoPrefereAAtual() {
        val atual = viagemDoPainel(data("10/07"), data("12/07"))
        val proxima = viagemDoPainel(data("12/07"), data("14/07"))
        val painel = painelComProxima(atual, proxima)

        assertEquals(atual.cicloId, painel.viagemDoDia(data("12/07")).cicloId)
        assertEquals(proxima.cicloId, painel.viagemDoDia(data("13/07")).cicloId)
    }

    @Test fun antesDoPrimeiroDia() = runTest {
        viagem()
        val painel = montar()!!
        assertEquals(SituacaoHoje.Antes(1), painel.situacao(d("09/07"), fuso))
        assertEquals(SituacaoHoje.Antes(2), painel.situacao(d("08/07"), fuso))
    }

    @Test fun depoisDoUltimoDiaEncerrada() = runTest {
        viagem()
        val painel = montar()!!
        assertEquals(SituacaoHoje.Encerrada, painel.situacao(d("13/07"), fuso))
        assertEquals(SituacaoHoje.Encerrada, painel.situacao(d("01/08"), fuso))
    }

    /** Sem viagem (ou resumo sem dias) = sem viagem; viagem de outro usuário não entra. */
    @Test fun semViagemEDeOutroUsuario() = runTest {
        assertNull(montar())
        viagem(dono = "u2")
        assertNull(montar())
        val vazio = PainelHoje(userId = "u1", cicloId = UUID.randomUUID(), cidade = "", diaria = BigDecimal.ZERO, dias = emptyList())
        assertEquals(SituacaoHoje.SemViagem, vazio.situacao(d("11/07"), fuso))
    }

    /**
     * Para as mesmas viagens, o painel do caminho leve (`observarViagemDoInicio`
     * + viagem já escolhida) é o do caminho da lista — em andamento, próxima,
     * encerrada e sem viagem.
     */
    @Test fun painelDoCaminhoNovoEIgualAoDaLista() = runTest {
        val repo = repositorio()

        suspend fun painelDaLista(dia: LocalDate) =
            PainelHojeApp.montar(repo.observarViagens().first(), userId, dia, fuso)

        suspend fun painelDoInicio(dia: LocalDate): PainelHoje? {
            val viagens = repo.observarViagensDoPainel(flowOf(dia)).first()
            return PainelHojeApp.montar(viagens.atual, userId, dia, proxima = viagens.proxima)
        }

        assertEquals(painelDaLista(data("11/07")), painelDoInicio(data("11/07")))
        assertNull(painelDoInicio(data("11/07")))

        val emAndamento = viagemNoPeriodo("Em andamento", data("10/07"), data("12/07"), d("01/07"))
        viagemNoPeriodo("Anterior", data("01/07"), data("03/07"), d("15/06"))
        val proxima = viagemNoPeriodo("Próxima", data("20/07"), data("22/07"), d("02/07"))

        val casos = listOf(
            "em andamento" to data("11/07"),
            "próxima" to data("15/07"),
            "encerrada" to data("23/07"),
        )
        for ((nome, dia) in casos) {
            assertEquals(nome, painelDaLista(dia), painelDoInicio(dia))
        }
        assertEquals(emAndamento.id, painelDoInicio(data("11/07"))?.cicloId)
        assertEquals(proxima.id, painelDoInicio(data("15/07"))?.cicloId)
        assertNotNull(painelDoInicio(data("23/07")))
    }

    // endregion

    // region Gravação no arquivo

    /** `userId` vazio não grava nada (montar devolve `null` e o arquivo nem nasce). */
    @Test fun userIdVazioNaoGrava() = runTest {
        viagem()
        assertNull(montar(userId = ""))
        atualizar(userId = "")
        assertNull(PainelHoje.ler(arquivo))
        assertFalse(arquivo.exists())
    }

    /** `gravar` devolve `true` na primeira gravação e `false` ao regravar o mesmo resumo. */
    @Test fun gravarDevolveTrueSoNaMudanca() = runTest {
        viagem()
        val painel = montar()!!
        assertTrue(PainelHoje.gravar(painel, arquivo))
        assertFalse(PainelHoje.gravar(painel, arquivo))
    }

    /** O que `gravar` escreve é o que `ler` devolve — o widget lê o mesmo resumo que o app gravou. */
    @Test fun lerDevolveOResumoGravado() = runTest {
        viagem()
        val painel = montar()!!
        PainelHoje.gravar(painel, arquivo)
        assertEquals(painel, PainelHoje.ler(arquivo))
    }

    @Test fun atualizarDevolveTrueNaMudanca() = runTest {
        viagem()
        assertTrue(atualizar())
    }

    @Test fun atualizarMesmoResumoDevolveFalse() = runTest {
        viagem()
        val painel = montar()!!
        atualizar()
        assertFalse(atualizar())
        assertEquals(painel, PainelHoje.ler(arquivo))
    }

    /** Exclusão de conta: a limpeza local também tira o resumo (`noBackupFilesDir/painel-hoje.json`). */
    @Test fun apagarDadosLocaisLimpaOArquivo() = runTest {
        viagem()
        val doAparelho = PainelHoje.arquivo(contexto)
        PainelHoje.gravar(montar()!!, doAparelho)
        assertNotNull(PainelHoje.ler(doAparelho))

        ApagarDadosLocais.apagar(userId, contexto, CofreEmMemoria()) {
            BancoLocal.Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = null)
        }

        assertNull(PainelHoje.ler(doAparelho))
        assertFalse(doAparelho.exists())
    }

    /** O JSON volta igual, com os decimais como texto (nunca número, nunca `Double`). */
    @Test fun jsonVoltaIgual() = runTest {
        val painel = PainelHoje(
            userId = "u1",
            cicloId = UUID.randomUUID(),
            cidade = "Cuiabá, MT",
            diaria = dec("180.5"),
            total = dec("541.5"),
            dias = listOf(
                DiaPainel(LocalDate.of(2026, 7, 10), dec("12.5")),
                DiaPainel(LocalDate.of(2026, 7, 11), BigDecimal.ZERO),
            ),
        )
        PainelHoje.gravar(painel, arquivo)

        assertEquals(painel, PainelHoje.ler(arquivo))
        val texto = arquivo.readText()
        assertTrue(texto, texto.contains("\"diaria\":\"180.5\""))
        assertTrue(texto, texto.contains("\"total\":\"541.5\""))
        assertTrue(texto, texto.contains("\"gasto\":\"12.5\""))
        assertTrue(texto, texto.contains("\"data\":\"2026-07-10\""))
        assertTrue(texto, texto.contains("\"versao\":1"))
    }

    // endregion
}
