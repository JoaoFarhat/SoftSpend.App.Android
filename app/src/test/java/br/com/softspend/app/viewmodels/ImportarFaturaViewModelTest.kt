package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CompraLida
import br.com.softspend.app.models.CreditCardBillDetailResponse
import br.com.softspend.app.models.CreditCardTransactionResponse
import br.com.softspend.app.models.FaturaLida
import br.com.softspend.app.models.MatchPreviaFatura
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.TipoCompraFatura
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeFaturaApi
import br.com.softspend.app.network.jsonDaAPI
import br.com.softspend.app.services.ArquivoFatura
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.DiaApagado
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Importar fatura (docs/comprovante-android.md §12.5): os 27 casos de
 * `ImportarFaturaTests.swift` do iOS, com a [FakeFaturaApi] (os nomes são os
 * mesmos), e depois os casos a mais do §12.5 — consentimento, senha fora do
 * estado e do log, a espera do sync com teto, o toque duplo, sair da tela
 * (a leitura cancela, o "Importar" não) e as frases de erro.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportarFaturaViewModelTest {

    private val api = FakeFaturaApi()
    private val repo = FakeRepositorioViagens()
    private val consentimento = ConsentimentoEmMemoria()
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun limpar() = Dispatchers.resetMain()

    // region Montagem

    private fun d(n: Int, mes: Int = 7): LocalDate = LocalDate.of(2026, mes, n)

    /** Viagem 20–25/07/2026, já sincronizada (`backendId` 100), com o gasto 7 ("Padaria Sao Joao") no dia 21. */
    private fun viagem(comGastoJaLancado: Boolean = true): Viagem {
        val base = viagemDeTeste(ida = d(20), volta = d(25)).copy(backendId = 100)
        if (!comGastoJaLancado) return base
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data != d(21)) return@map dia
                val gasto = gastoDeTeste(titulo = "Padaria Sao Joao", valor = BigDecimal("150"), diaId = dia.id).copy(backendId = 7)
                dia.copy(gastos = listOf(gasto))
            },
        )
    }

    /** A viagem padrão com um segundo gasto já lançado (`backendId` 8) no dia 22. */
    private fun viagemComDoisGastosLancados(): Viagem {
        val base = viagem()
        return base.copy(
            dias = base.dias.map { dia ->
                if (dia.data != d(22)) return@map dia
                val gasto8 = gastoDeTeste(titulo = "Uber Brasil", valor = BigDecimal("50"), diaId = dia.id).copy(backendId = 8)
                dia.copy(gastos = dia.gastos + gasto8)
            },
        )
    }

    private fun compra(
        indice: Int,
        data: LocalDate,
        valor: String,
        descricao: String,
        tipo: TipoCompraFatura = TipoCompraFatura.COMPRA,
        match: MatchPreviaFatura? = null,
        dentroDaViagem: Boolean = true,
        parcelaAtual: Int? = null,
        parcelaTotal: Int? = null,
    ) = CompraLida(
        indice = indice, data = data, descricao = descricao, valor = BigDecimal(valor), tipo = tipo,
        dentroDaViagem = dentroDaViagem, match = match, parcelaAtual = parcelaAtual, parcelaTotal = parcelaTotal,
    )

    /** Fatura típica: já lançada, duas que faltam, estorno e uma fora. */
    private fun faturaPadrao() = FaturaLida(
        emissor = "Banco Teste", finalCartao = "4321", vencimento = d(5, 8), totalFatura = BigDecimal("730"),
        compras = listOf(
            compra(0, d(21), "150", "PADARIA SAO JOAO", match = MatchPreviaFatura(gastoId = 7, score = 90, status = "AUTO_MATCHED")),
            compra(1, d(22), "50", "UBER BRASIL"),
            compra(2, d(23), "30", "CAFE CENTRAL"),
            compra(3, d(23), "20", "ESTORNO LOJA", tipo = TipoCompraFatura.ESTORNO),
            compra(4, d(1, 8), "500", "ELETRO STORE", dentroDaViagem = false),
        ),
    )

    /** O detalhe do `POST /api/faturas`/`conciliar`: a compra 0 já casada com o gasto 7 (match 99), a 1 sem vínculo. */
    private fun detalhePadrao() = CreditCardBillDetailResponse(
        id = 42, cartaoId = 1, billId = "fatura:teste", totalAmount = BigDecimal("730"), currencyCode = "BRL",
        transacoes = listOf(transacao(1, matchId = 99, gastoId = 7, status = "AUTO_MATCHED"), transacao(2)),
    )

    private fun transacao(id: Long, matchId: Long? = null, gastoId: Long = 0, status: String = "AUTO_MATCHED") =
        CreditCardTransactionResponse(
            id = id, cartaoId = 1, faturaId = 42, transactionId = "fatura:t$id", description = "COMPRA",
            amount = BigDecimal("150"), openFinanceMatch = matchId?.let { FakeFaturaApi.match(it, gastoId, status) },
        )

    /**
     * ViewModel pronto: leitura por IA permitida e aviso já visto (o PDF vai
     * direto). [falhandoEm]: índices de compra cujo `criarGasto` lança. O
     * gasto é criado pelo repositório, como em produção, e a criação é
     * anotada na linha do tempo da API.
     */
    private fun TestScope.viewModel(
        v: Viagem = viagem(),
        falhandoEm: Set<Int> = emptySet(),
        sincronizar: suspend () -> Unit = {},
        tetoSync: Duration = 20.seconds,
        salvo: SavedStateHandle = SavedStateHandle(mapOf(ImportarFaturaViewModel.ARG_CICLO_ID to v.id.toString())),
        criarPeloPadrao: Boolean = false,
        erroDeCriacao: () -> Exception = { APIError.ServerError("falha simulada", "-", 500) },
    ): ImportarFaturaViewModel {
        repo.viagens.value = listOf(v)
        consentimento.leituraAutomatica = true
        consentimento.avisoFatura = true
        val sync: () -> Job = { backgroundScope.launch { sincronizar() } }
        if (criarPeloPadrao) {
            return ImportarFaturaViewModel(
                repositorio = repo, api = api, sincronizar = sync, consentimento = consentimento,
                escopoDoApp = backgroundScope, salvo = salvo, hoje = { d(30) }, tetoSync = tetoSync,
                registrar = { logs += it },
            )
        }
        return ImportarFaturaViewModel(
            repositorio = repo, api = api, sincronizar = sync, consentimento = consentimento,
            escopoDoApp = backgroundScope, salvo = salvo, hoje = { d(30) }, tetoSync = tetoSync,
            criarGasto = { compra, dia ->
                api.marcar("criarGasto")
                if (compra.indice in falhandoEm) throw erroDeCriacao()
                repo.criarGasto(dia.id, ImportarFaturaViewModel.tituloDoGasto(compra), compra.valor, compra.categoria)
            },
            registrar = { logs += it },
        )
    }

    /** Leva o VM até `Conferindo` com a fatura dada, como se a pessoa tivesse escolhido um OFX. */
    private suspend fun conferindo(vm: ImportarFaturaViewModel, fatura: FaturaLida = faturaPadrao()) {
        api.lida = fatura
        assertTrue(vm.preparar(byteArrayOf(1, 2, 3), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        vm.ler()
        assertEquals(EtapaFatura.Conferindo, vm.estado.value.etapa)
    }

    private val ImportarFaturaViewModel.e get() = estado.value

    private fun mensagemDoErro(vm: ImportarFaturaViewModel): String =
        (vm.e.etapa as? EtapaFatura.Erro)?.mensagem ?: throw AssertionError("esperava Erro, veio ${vm.e.etapa}")

    // endregion

    // region §2.11: DTO

    @Test fun dtoDecodificaParcelaEValorOriginal() {
        val json = """
            {
              "emissor": "Banco Teste", "final_cartao": "4321",
              "fechamento": "2026-07-25", "vencimento": "2026-08-05",
              "total_fatura": 350.0, "moeda": "BRL",
              "soma_confere": false, "diferenca": 10.5,
              "avisos": ["aviso do servidor"],
              "compras": [
                {
                  "indice": 0, "data": "2026-07-21",
                  "descricao": "PARCELAMENTO LOJA", "valor": 200.0,
                  "parcela_atual": 2, "parcela_total": 3,
                  "tipo": "COMPRA", "categoria": "OUTROS",
                  "valor_original": "US${'$'} 34,00",
                  "dentro_da_viagem": true, "dia_id": 55,
                  "match": {"gasto_id": 7, "score": 90, "status": "AUTO_MATCHED"}
                }
              ]
            }
        """.trimIndent()

        val lida = jsonDaAPI.decodeFromString(FaturaLida.serializer(), json)

        assertEquals("Banco Teste", lida.emissor)
        assertEquals(false, lida.somaConfere)
        assertEquals(0, BigDecimal("10.5").compareTo(lida.diferenca))
        assertEquals(listOf("aviso do servidor"), lida.avisos)
        val c = lida.compras.first()
        assertEquals(2, c.parcelaAtual)
        assertEquals(3, c.parcelaTotal)
        assertEquals("US$ 34,00", c.valorOriginal)
        assertEquals(55L, c.diaId)
        assertTrue(c.dentroDaViagem)
        assertEquals(7L, c.match?.gastoId)
        assertEquals(90, c.match?.score)
        assertEquals("AUTO_MATCHED", c.match?.status)
        assertEquals(d(21), c.data)
        assertEquals("parcela 2 de 3", c.textoParcela)
        assertEquals(d(5, 8), lida.vencimento)
        assertEquals(d(25), lida.fechamento)
    }

    // endregion

    // region §2.11: nada criado antes de "Importar"

    @Test fun nadaCriadoAntesDeImportar() = runTest {
        val vm = viewModel()

        conferindo(vm)

        // Só o `ler` aconteceu: nada de gravação, nada de gasto novo.
        assertEquals(listOf("ler"), api.chamadas)
        assertNull(api.enviada)
        assertTrue(repo.gastosGravados.isEmpty())
        // "Faltam" nasce toda desmarcada.
        assertEquals(2, vm.e.faltam.size)
        assertTrue(vm.e.faltam.none { it.marcada })
    }

    @Test fun gruposSeparados() = runTest {
        val vm = viewModel()
        conferindo(vm)

        assertEquals(listOf(0), vm.e.jaLancadas.map { it.id })
        assertEquals(listOf(1, 2), vm.e.faltam.map { it.id })
        assertEquals(listOf(3), vm.e.estornosEEncargos.map { it.id })
        assertEquals(listOf(4), vm.e.foraDaViagem.map { it.id })
    }

    @Test fun gruposETodasFaltamMarcadasCom300Compras() = runTest {
        val vm = viewModel()
        val compras = List(300) { i ->
            when {
                i < 60 -> compra(
                    i, d(20 + i % 6), "10", "COMPRA JA LANÇADA $i",
                    match = MatchPreviaFatura(gastoId = 1_000L + i.toLong(), score = 90, status = "AUTO_MATCHED"),
                )
                i < 210 -> compra(i, d(20 + i % 6), "10", "COMPRA FALTANDO $i")
                i < 270 -> compra(
                    i, d(20 + i % 6), "10", "OUTRO LANÇAMENTO $i",
                    tipo = if (i % 2 == 0) TipoCompraFatura.ESTORNO else TipoCompraFatura.ENCARGO,
                )
                else -> compra(i, d(1 + i % 20, 8), "10", "COMPRA FORA $i", dentroDaViagem = false)
            }
        }
        conferindo(vm, faturaPadrao().copy(compras = compras))

        assertEquals(300, vm.e.compras.size)
        assertEquals(60, vm.e.jaLancadas.size)
        assertEquals(150, vm.e.faltam.size)
        assertEquals(60, vm.e.estornosEEncargos.size)
        assertEquals(30, vm.e.foraDaViagem.size)
        assertEquals((0..59).toList(), vm.e.jaLancadas.map { it.id })
        assertEquals((60..209).toList(), vm.e.faltam.map { it.id })
        assertEquals((210..269).toList(), vm.e.estornosEEncargos.map { it.id })
        assertEquals((270..299).toList(), vm.e.foraDaViagem.map { it.id })
        assertFalse(vm.e.todasFaltamMarcadas)

        vm.marcarTodas()
        assertTrue(vm.e.todasFaltamMarcadas)
        assertEquals(150, vm.e.faltam.count { it.marcada })

        vm.alternarMarcada(60)
        assertFalse(vm.e.todasFaltamMarcadas)
        assertEquals(149, vm.e.faltam.count { it.marcada })
    }

    // endregion

    // region §2.11: só as marcadas viram gasto

    @Test fun soMarcadasViramGastoNoDiaCertoEPending() = runTest {
        val v = viagem()
        val vm = viewModel(v)
        conferindo(vm)
        vm.alternarMarcada(1)
        api.detalhe = detalhePadrao()

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        // Servidor primeiro, gasto depois, conciliação no fim.
        assertEquals(listOf("ler", "gravar", "criarGasto", "conciliar"), api.chamadas)
        // As compras mantidas são as da viagem (0–3); a de fora não vai.
        assertEquals(listOf(0, 1, 2, 3), api.enviada!!.compras.map { it.indice })
        // Só a marcada virou gasto, no dia 22/07 (o `pending` é o do repositório: ImportarFaturaNoBancoTest).
        val gasto = repo.gastosGravados.single()
        assertEquals(v.dias.single { it.data == d(22) }.id, gasto.diaId)
        assertEquals(0, BigDecimal("50").compareTo(gasto.valor))
        assertEquals("Uber Brasil", gasto.titulo)
        // O vínculo que o servidor confirmou chegou ao gasto já lançado.
        val selo = repo.selosOpenFinance.getValue(7)
        assertEquals("AUTO_MATCHED", selo.status)
        assertEquals(99L, selo.matchBackendId)
    }

    @Test fun marcarTodasSelecionaTodasAsFaltam() = runTest {
        val vm = viewModel()
        conferindo(vm)

        vm.marcarTodas()
        assertTrue(vm.e.faltam.all { it.marcada })
        // Estorno não entra no "Marcar todas" (nem é selecionável).
        assertEquals(1, vm.e.estornosEEncargos.size)
        assertFalse(vm.e.estornosEEncargos.single().marcada)

        vm.importar()
        assertEquals(2, repo.gastosGravados.size)
    }

    // endregion

    // region §2.11: desvincular / confirmar na conferência

    @Test fun desvincularRepeteDeleteNoServidor() = runTest {
        val vm = viewModel()
        conferindo(vm)
        api.detalhe = detalhePadrao()

        vm.desvincular(0)
        // A compra desce para "Faltam", desmarcada.
        assertTrue(vm.e.jaLancadas.isEmpty())
        assertEquals(listOf(0, 1, 2), vm.e.faltam.map { it.id })

        vm.importar()

        // Continua enviada (ficou na conferência), e o vínculo sai do servidor pelo gasto_id.
        assertTrue(api.enviada!!.compras.any { it.indice == 0 })
        assertEquals(listOf(99L), api.removidos)
        assertEquals("PENDENTE", repo.selosOpenFinance.getValue(7).status)
        assertNull(repo.selosOpenFinance.getValue(7).matchBackendId)
        assertEquals("nenhum gasto novo", vm.e.resumoImportacao)
    }

    @Test fun confirmarRepeteConfirmNoServidor() = runTest {
        val vm = viewModel()
        val fatura = faturaPadrao().let { f ->
            f.copy(compras = f.compras.mapIndexed { i, c -> if (i == 0) c.copy(match = MatchPreviaFatura(7, 55, "REVIEW")) else c })
        }
        conferindo(vm, fatura)
        api.detalhe = detalhePadrao()

        vm.confirmar(0)
        vm.importar()

        assertEquals(listOf(99L), api.confirmados)
        assertEquals("CONFIRMED", repo.selosOpenFinance.getValue(7).status)
        assertTrue(repo.selosOpenFinance.getValue(7).confirmado)
        assertEquals("nenhum gasto novo · 1 compra já era lançada", vm.e.resumoImportacao)
    }

    @Test fun desvincularComFalhaNoServidorAvisaNoResumoENaoLimpaOSelo() = runTest {
        val vm = viewModel()
        conferindo(vm)
        api.detalhe = detalhePadrao()
        api.erroAoRemover = IOException("sem rede")

        vm.desvincular(0)
        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(listOf(99L), api.removidos)
        assertTrue(vm.e.resumoImportacao.contains("1 vínculo não foi desfeito no servidor"))
        // Como o DELETE não chegou ao servidor, o "Desvincular" não limpa o selo local.
        assertEquals("AUTO_MATCHED", repo.selosOpenFinance.getValue(7).status)
        assertEquals(99L, repo.selosOpenFinance.getValue(7).matchBackendId)
    }

    @Test fun duasConfirmacoesComFalhaNoServidorAvisamNoResumo() = runTest {
        val vm = viewModel(viagemComDoisGastosLancados())
        val fatura = faturaPadrao().copy(
            compras = listOf(
                compra(0, d(21), "150", "PADARIA SAO JOAO", match = MatchPreviaFatura(7, 55, "REVIEW")),
                compra(1, d(22), "50", "UBER BRASIL", match = MatchPreviaFatura(8, 60, "REVIEW")),
            ),
        )
        conferindo(vm, fatura)
        api.detalhe = detalhePadrao().copy(
            transacoes = listOf(
                transacao(1, matchId = 99, gastoId = 7, status = "REVIEW"),
                transacao(2, matchId = 100, gastoId = 8, status = "REVIEW"),
            ),
        )
        api.erroAoConfirmar = IOException("sem rede")

        vm.confirmar(0)
        vm.confirmar(1)
        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(listOf(99L, 100L), api.confirmados)
        assertTrue(vm.e.resumoImportacao.contains("2 confirmações não chegaram ao servidor"))
        // Sem a confirmação do servidor os selos continuam como vieram da conciliação.
        assertEquals("REVIEW", repo.selosOpenFinance.getValue(7).status)
        assertFalse(repo.selosOpenFinance.getValue(7).confirmado)
        assertEquals("REVIEW", repo.selosOpenFinance.getValue(8).status)
        assertFalse(repo.selosOpenFinance.getValue(8).confirmado)
    }

    @Test fun vinculoAusenteNaRespostaNaoContaNoResumo() = runTest {
        val vm = viewModel()
        conferindo(vm)
        // A resposta não trouxe o vínculo do gasto 7: nem a chamada é feita.
        api.detalhe = detalhePadrao().copy(transacoes = listOf(transacao(2)))
        api.erroAoRemover = IOException("sem rede")

        vm.desvincular(0)
        vm.importar()

        assertTrue(api.removidos.isEmpty())
        assertEquals("nenhum gasto novo", vm.e.resumoImportacao)
    }

    @Test fun falhaAoGravarSeloNaoContaComoFalhaDaApiNoResumo() = runTest {
        val vm = viewModel()
        conferindo(vm)
        api.detalhe = detalhePadrao()
        repo.erroAoAplicarSelo = IOException("falha local")

        vm.desvincular(0)
        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(listOf(99L), api.removidos)
        assertFalse(vm.e.resumoImportacao.contains("não foi desfeito no servidor"))
    }

    @Test fun cancelamentoDoDesvincularContinuaSubindo() = runTest {
        val vm = viewModel()
        conferindo(vm)
        api.detalhe = detalhePadrao()
        api.erroAoRemover = CancellationException("cancelado")

        vm.desvincular(0)
        var subiu = false
        try {
            vm.importar()
        } catch (e: CancellationException) {
            subiu = true
        }

        assertTrue(subiu)
        assertEquals(EtapaFatura.Importando, vm.e.etapa)
    }

    // endregion

    // region §2.11: consentimento

    @Test fun consentimentoRecusadoNaoChamaServidor() = runTest {
        val vm = viewModel()
        consentimento.leituraAutomatica = null // nunca perguntado

        assertFalse(vm.preparar(byteArrayOf(1, 2), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.PERGUNTA), vm.e.etapa)
        assertTrue(api.chamadas.isEmpty())

        assertFalse(vm.decidirConsentimento(false))
        assertEquals(ImportarFaturaViewModel.PDF_SEM_CONSENTIMENTO, mensagemDoErro(vm))
        assertEquals(false, consentimento.leituraAutomatica)
        advanceUntilIdle()
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun primeiraImportacaoMostraAvisoFatura() = runTest {
        val vm = viewModel()
        consentimento.avisoFatura = false
        api.lida = faturaPadrao()

        // Já permitiu a leitura, mas a primeira fatura mostra o aviso.
        assertFalse(vm.preparar(byteArrayOf(1, 2), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA), vm.e.etapa)
        assertTrue(api.chamadas.isEmpty())

        vm.continuarAvisoFatura()
        vm.ler()
        advanceUntilIdle()
        assertTrue(consentimento.avisoFatura)
        assertEquals(listOf("ler"), api.chamadas)
        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)
    }

    @Test fun ofxECsvPassamSemConsentimento() = runTest {
        val vm = viewModel()
        consentimento.leituraAutomatica = false // leitura por IA desligada

        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.CSV, "fatura.csv"))
    }

    // endregion

    // region §2.11: arquivo barrado no aparelho

    @Test fun tipoErradoBarradoAntesDoEnvio() {
        assertEquals(ArquivoFatura.Erro.TipoInvalido, erroDe { ArquivoFatura.validar(byteArrayOf(1), "foto.jpg") })
        assertEquals(ArquivoFatura.Erro.Vazio, erroDe { ArquivoFatura.validar(ByteArray(0), "fatura.pdf") })
    }

    @Test fun arquivoGrandeBarradoAntesDoEnvio() {
        assertEquals(
            ArquivoFatura.Erro.MuitoGrande(10),
            erroDe { ArquivoFatura.validar(ByteArray(ArquivoFatura.TAMANHO_MAXIMO_PDF + 1), "fatura.pdf") },
        )
        assertEquals(
            ArquivoFatura.Erro.MuitoGrande(2),
            erroDe { ArquivoFatura.validar(ByteArray(ArquivoFatura.TAMANHO_MAXIMO_TEXTO + 1), "fatura.ofx") },
        )
        // No limite passa.
        assertEquals(ArquivoFatura.Tipo.PDF, ArquivoFatura.validar(ByteArray(ArquivoFatura.TAMANHO_MAXIMO_PDF), "fatura.pdf"))
    }

    private fun erroDe(bloco: () -> Unit): ArquivoFatura.Erro {
        try {
            bloco()
        } catch (e: ArquivoFatura.Erro) {
            return e
        }
        fail("devia lançar ArquivoFatura.Erro")
        throw IllegalStateException()
    }

    // endregion

    // region §2.11: erros da leitura

    @Test fun erro422DeSenhaPedeSenhaERepete() = runTest {
        val vm = viewModel()
        api.lida = faturaPadrao()
        api.erroAoLer = APIError.ServerError("PDF protegido por senha; informe a senha", "-", 422)

        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals(EtapaFatura.PedindoSenha, vm.e.etapa)
        assertFalse(vm.e.senhaIncorreta)

        // Senha errada: o servidor reclama de novo e o aviso aparece.
        api.erroAoLer = APIError.ServerError("Senha incorreta", "-", 422)
        vm.digitarSenha("errada")
        vm.ler()
        assertEquals(EtapaFatura.PedindoSenha, vm.e.etapa)
        assertTrue(vm.e.senhaIncorreta)
        assertEquals("errada", api.senhas.last())
        // A senha vai só na requisição: o campo zera ao ler.
        assertEquals("", vm.senha.value)

        // Senha certa: segue para a conferência.
        api.erroAoLer = null
        vm.digitarSenha("certa")
        vm.ler()
        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)
        assertEquals(listOf(null, "errada", "certa"), api.senhas.toList())
    }

    @Test fun erro503ViraLeituraIndisponivel() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("IA indisponível", "-", 503)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals(ImportarFaturaViewModel.IA_INDISPONIVEL, mensagemDoErro(vm))
        assertTrue(mensagemDoErro(vm).contains("indisponível", ignoreCase = true))
    }

    /** 429 do teto diário (`daily_ai_limit`): só volta amanhã — não "espere um minuto". */
    @Test fun erro429DiarioViraLimiteDeHoje() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("daily_ai_limit", "-", 429)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals(
            "Você chegou ao limite de leituras de fatura por hoje. Amanhã volta; OFX e CSV não passam pela IA e funcionam agora.",
            mensagemDoErro(vm),
        )
    }

    /** Outro 429 (por minuto) mantém o aviso de espera curta. */
    @Test fun erro429PorMinutoViraEspereUmMinuto() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("Rate limit exceeded: 20 per 1 minute", "-", 429)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals("Muitas leituras seguidas. Espere um minuto e tente de novo.", mensagemDoErro(vm))
    }

    @Test fun somaConfereFalsoAvisa() = runTest {
        val vm = viewModel()
        val fatura = FaturaLida(
            somaConfere = false, diferenca = BigDecimal("20"),
            avisos = listOf("servidor avisou de truncamento"), compras = faturaPadrao().compras,
        )
        conferindo(vm, fatura)
        assertEquals(false, vm.e.fatura?.somaConfere)
        assertEquals(listOf("servidor avisou de truncamento"), vm.e.fatura?.avisos)
    }

    @Test fun gastoPendenteAntesDaLeituraGeraAviso() = runTest {
        // Um gasto ainda não enviado: pode aparecer como "faltam".
        val base = viagem()
        val dia20 = base.dias.first()
        val pendente = gastoDeTeste(titulo = "Snack", valor = BigDecimal("10"), diaId = dia20.id, syncStatus = SyncStatus.PENDING)
        val v = base.copy(dias = listOf(dia20.copy(gastos = listOf(pendente))) + base.dias.drop(1))

        val vm = viewModel(v)
        conferindo(vm)

        val aviso = vm.e.avisoPendentes
        assertNotNull(aviso)
        assertTrue(aviso!!.contains("1 gasto"))
        assertEquals("1 gasto ainda não enviado pode aparecer como faltando", aviso)
    }

    // endregion

    // region §2.11: falha na gravação não cria gasto

    @Test fun falhaNaGravacaoNaoCriaNenhumGasto() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.marcarTodas()
        api.erroAoGravar = APIError.ServerError("Falha simulada", "-", 500)

        vm.importar()

        assertEquals("Falha simulada", mensagemDoErro(vm))
        assertEquals(listOf("ler", "gravar"), api.chamadas) // sem criarGasto, sem conciliar
        assertTrue(repo.gastosGravados.isEmpty())
    }

    /** `403 subscription_required` no gravar: volta à conferência com o aviso, sem perder as escolhas. */
    @Test fun assinaturaNecessariaAoGravarVoltaAConferirSemCriarGasto() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.marcarTodas()
        val comprasAntes = vm.e.compras
        api.erroAoGravar = APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "-", 403)

        vm.importar()

        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)
        assertEquals(LeituraComprovante.AVISO_ASSINATURA, vm.e.avisoAssinatura)
        assertEquals(comprasAntes, vm.e.compras)
        assertEquals(listOf(1, 2), vm.e.faltam.filter { it.marcada }.map { it.id })
        assertEquals(listOf("ler", "gravar"), api.chamadas) // sem criarGasto, sem conciliar
        assertTrue(repo.gastosGravados.isEmpty())
        assertNull(api.enviada)
    }

    @Test fun cicloIdVaiNaLeitura() = runTest {
        val vm = viewModel()
        conferindo(vm)
        assertEquals(listOf("ler"), api.chamadas)
        assertEquals(listOf<Long?>(100L), api.cicloIds.toList())
    }

    /** Viagem criada sem internet: se o sync não trouxe o `backendId` no teto, a leitura não sai sem os vínculos. */
    @Test fun semBackendIdDepoisDaEsperaMostraErroENaoChamaLerFatura() = runTest {
        var syncChamou = false
        val vm = viewModel(
            v = viagem().copy(backendId = null),
            sincronizar = {
                syncChamou = true
                delay(60.seconds)
            },
            tetoSync = 50.milliseconds,
        )
        assertTrue(vm.preparar(byteArrayOf(1, 2, 3), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        val inicio = testScheduler.currentTime

        vm.ler()

        assertEquals(50L, testScheduler.currentTime - inicio)
        assertTrue(syncChamou)
        assertEquals(
            "Esta viagem ainda não foi enviada ao servidor. Confira a internet e tente de novo em instantes.",
            mensagemDoErro(vm),
        )
        assertFalse(api.chamadas.contains("ler"))
        assertTrue(api.cicloIds.isEmpty())
    }

    /** O `backendId` que chega no sync esperado é o que vai na leitura. */
    @Test fun backendIdQueChegaNoSyncVaiNaLeitura() = runTest {
        val v = viagem().copy(backendId = null)
        val vm = viewModel(
            v = v,
            sincronizar = { repo.viagens.value = listOf(v.copy(backendId = 100)) },
            tetoSync = 50.milliseconds,
        )

        conferindo(vm)

        assertEquals(listOf("ler"), api.chamadas)
        assertEquals(listOf<Long?>(100L), api.cicloIds.toList())
    }

    // endregion

    // region Limpeza pós-revisão do iOS

    /** Fatura sem vencimento (CSV/OFX): a conferência pede a data e ela vai no envio. */
    @Test fun faturaSemVencimentoUsaDataInformada() = runTest {
        val vm = viewModel()
        conferindo(vm, faturaPadrao().copy(vencimento = null))

        assertTrue(vm.e.precisaVencimento)
        // O padrão do campo é a data da última compra lida.
        assertEquals(d(1, 8), vm.e.vencimentoInformado)

        vm.informarVencimento(d(10, 8))
        api.detalhe = detalhePadrao()
        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(d(10, 8), api.enviada!!.vencimento)
    }

    /** Com vencimento vindo do arquivo, vai o lido — nada é pedido. */
    @Test fun faturaComVencimentoNaoPedeData() = runTest {
        val vm = viewModel()
        conferindo(vm)

        assertFalse(vm.e.precisaVencimento)
        api.detalhe = detalhePadrao()
        vm.importar()

        assertEquals(d(5, 8), api.enviada!!.vencimento)
    }

    /** `criarGasto` que falha vai para o log (só a classe), e o resumo conta a falha. */
    @Test fun gastoQueFalhaContaNoResumo() = runTest {
        val vm = viewModel(falhandoEm = setOf(1))
        conferindo(vm)
        vm.marcarTodas() // compras 1 e 2
        api.detalhe = detalhePadrao()

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertTrue(vm.e.resumoImportacao.contains("1 gasto criado"))
        assertTrue(vm.e.resumoImportacao.contains("1 gasto não foi criado"))
        assertEquals(1, repo.gastosGravados.size)
        assertTrue(logs.any { it == "Gasto da fatura não criado: ServerError" })
        assertFalse(logs.any { it.contains("UBER", ignoreCase = true) || it.contains("50") })
    }

    /** Dia que saiu da viagem no meio da importação: o resumo mostra a frase dele, não a genérica. */
    @Test fun gastoEmDiaApagadoMostraAFraseNoResumo() = runTest {
        val vm = viewModel(falhandoEm = setOf(1), erroDeCriacao = { DiaApagado() })
        conferindo(vm)
        vm.marcarTodas() // compras 1 e 2
        api.detalhe = detalhePadrao()

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertTrue(vm.e.resumoImportacao.contains("1 gasto criado"))
        assertTrue(vm.e.resumoImportacao.contains(DiaApagado.MENSAGEM))
        assertFalse(vm.e.resumoImportacao.contains("não foi criado"))
        assertFalse(vm.e.resumoImportacao.contains("não foram criados"))
        assertEquals(1, repo.gastosGravados.size)
        assertTrue(logs.any { it == "Gasto da fatura não criado: DiaApagado" })
    }

    /** Sync travado (rede ruim) não segura a leitura: passado o teto, o `ler` segue. */
    @Test fun syncTravadoNaoSeguraALeitura() = runTest {
        var syncTerminou = false
        val vm = viewModel(sincronizar = { delay(60.seconds); syncTerminou = true }, tetoSync = 50.milliseconds)

        conferindo(vm)

        assertEquals(EtapaFatura.Conferindo, vm.e.etapa) // não esperou os 60 s do sync
        assertFalse(syncTerminou)
    }

    /** Sync travado não segura o "Importar": a importação conclui e o resumo avisa do segundo plano. */
    @Test fun syncTravadoNaoSeguraOImportar() = runTest {
        var syncTerminou = false
        val vm = viewModel(sincronizar = { delay(60.seconds); syncTerminou = true }, tetoSync = 50.milliseconds)
        conferindo(vm)
        vm.alternarMarcada(1)
        api.detalhe = detalhePadrao()

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(listOf("ler", "gravar", "criarGasto", "conciliar"), api.chamadas)
        assertEquals(1, repo.gastosGravados.size)
        assertEquals(1, api.conciliacoes)
        assertFalse(syncTerminou)
        assertTrue(vm.e.resumoImportacao.contains("em segundo plano"))
    }

    /** Sync que termina dentro do teto: o resumo sai sem o aviso de segundo plano. */
    @Test fun syncDentroDoTetoNaoMudaOResumo() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.alternarMarcada(1)
        api.detalhe = detalhePadrao()

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals("1 gasto criado · 1 compra já era lançada", vm.e.resumoImportacao)
    }

    /** Tela fechada no meio da leitura: a leitura é cancelada e a prévia nem chega a ser aplicada. */
    @Test fun folhaFechadaCancelaALeituraEmVoo() = runTest {
        val vm = viewModel()
        api.lida = faturaPadrao()
        api.atrasoLeitura = 60.seconds

        vm.receber(byteArrayOf(1, 2, 3), ArquivoFatura.Tipo.OFX, "fatura.ofx")
        advanceTimeBy(150) // leitura em voo
        runCurrent()
        assertEquals(listOf("ler"), api.chamadas)
        vm.sairDaTela()
        advanceTimeBy(61_000)
        runCurrent()

        assertEquals(EtapaFatura.Lendo, vm.e.etapa) // nunca chegou a Conferindo
        assertNull(vm.e.fatura)
    }

    // endregion

    // region §12.5: os casos a mais do Android

    @Test fun pdfSemConsentimentoPerguntaERecusarViraOErroDoOfxCsv() = runTest {
        val vm = viewModel()
        consentimento.leituraAutomatica = null

        vm.receber(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.PERGUNTA), vm.e.etapa)

        vm.responderConsentimento(false)
        advanceUntilIdle()

        assertEquals(
            "A fatura em PDF só é lida com a leitura por IA. Ative em Perfil e ajustes — ou envie OFX/CSV, que não passam pela IA.",
            mensagemDoErro(vm),
        )
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun permitirNaPerguntaMostraOAvisoDaFaturaAntesDeLer() = runTest {
        val vm = viewModel()
        consentimento.leituraAutomatica = null
        consentimento.avisoFatura = false

        vm.receber(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
        vm.responderConsentimento(true)
        advanceUntilIdle()

        assertEquals(true, consentimento.leituraAutomatica)
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA), vm.e.etapa)
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun avisoDaFaturaApareceSoNaPrimeiraVez() = runTest {
        val vm = viewModel()
        consentimento.avisoFatura = false
        api.lida = faturaPadrao()

        vm.receber(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA), vm.e.etapa)
        vm.continuarAvisoFatura()
        advanceUntilIdle()
        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)

        // Segunda fatura em PDF: vai direto.
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "outra.pdf"))
    }

    @Test fun agoraNaoDoAvisoNaoGrava() = runTest {
        val vm = viewModel()
        consentimento.avisoFatura = false

        vm.receber(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf")
        vm.voltarParaEscolha()

        assertEquals(EtapaFatura.Escolhendo, vm.e.etapa)
        assertFalse(consentimento.avisoFatura)
        // Aparece de novo na próxima fatura.
        assertFalse(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        assertEquals(EtapaFatura.Consentindo(ConsentimentoFatura.AVISO_FATURA), vm.e.etapa)
        advanceUntilIdle()
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun senhaNaoApareceNoEstadoSalvoNemNoLog() = runTest {
        val salvo = SavedStateHandle()
        val v = viagem()
        salvo[ImportarFaturaViewModel.ARG_CICLO_ID] = v.id.toString()
        val vm = viewModel(v, salvo = salvo)
        api.erroAoLer = APIError.ServerError("Senha incorreta", "-", 422)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))

        vm.digitarSenha("segredo-123")
        assertEquals("segredo-123", vm.senha.value)
        assertFalse(vm.e.toString().contains("segredo"))
        vm.ler()

        assertEquals(setOf(ImportarFaturaViewModel.ARG_CICLO_ID), salvo.keys())
        assertFalse(salvo.keys().any { salvo.get<Any>(it).toString().contains("segredo") })
        assertFalse(vm.e.toString().contains("segredo"))
        assertFalse(logs.any { it.contains("segredo") })
        assertEquals("", vm.senha.value)

        // Sair da tela também esquece o que estava digitado.
        vm.digitarSenha("outra")
        vm.sairDaTela()
        assertEquals("", vm.senha.value)
    }

    @Test fun enviarSenhaVaziaNaoLe() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("PDF protegido por senha", "-", 422)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals(EtapaFatura.PedindoSenha, vm.e.etapa)

        vm.digitarSenha("   ")
        vm.enviarSenha()
        advanceUntilIdle()

        assertEquals(1, api.chamadas.size)
    }

    /** A leitura espera o sync no máximo o teto (20 s) e **não** o cancela: ele segue em segundo plano. */
    @Test fun leituraEsperaOSyncAteOTetoENaoOCancela() = runTest {
        val v = viagem()
        repo.viagens.value = listOf(v)
        var syncTerminou = false
        var envio: Job? = null
        // O Job do sync fica guardado para conferir que ele não foi cancelado.
        val vm = ImportarFaturaViewModel(
            repositorio = repo, api = api,
            sincronizar = { backgroundScope.launch { delay(60.seconds); syncTerminou = true }.also { envio = it } },
            consentimento = consentimento, escopoDoApp = backgroundScope,
            salvo = SavedStateHandle(mapOf(ImportarFaturaViewModel.ARG_CICLO_ID to v.id.toString())),
            hoje = { d(30) },
        )
        api.lida = faturaPadrao()
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        val inicio = testScheduler.currentTime

        vm.ler()

        assertEquals(20_000L, testScheduler.currentTime - inicio)
        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)
        val sync = envio!!
        assertTrue(sync.isActive)
        assertFalse(sync.isCancelled)
        advanceTimeBy(41_000)
        runCurrent()
        assertTrue(syncTerminou)
    }

    @Test fun lerRepetidoDepoisDeConferindoNaoLeDeNovo() = runTest {
        val vm = viewModel()
        conferindo(vm)

        vm.ler()
        vm.receber(byteArrayOf(1, 2, 3), ArquivoFatura.Tipo.OFX, "fatura.ofx")
        advanceUntilIdle()
        vm.ler()

        assertEquals(listOf("ler"), api.chamadas)
        assertEquals(EtapaFatura.Conferindo, vm.e.etapa)
    }

    /** O caminho padrão (sem `criarGasto` injetado) cria pelo repositório, com o título da parcela. */
    @Test fun gastosMarcadosViramGastosComOTituloDaParcela() = runTest {
        val vm = viewModel(criarPeloPadrao = true)
        val fatura = faturaPadrao().copy(
            compras = listOf(compra(1, d(22), "200", "LOJA   CENTRAL", parcelaAtual = 2, parcelaTotal = 3)),
        )
        conferindo(vm, fatura)
        vm.alternarMarcada(1)

        vm.importar()

        val gasto = repo.gastosGravados.single()
        assertEquals("Loja Central (parcela 2 de 3)", gasto.titulo)
        assertEquals(Categoria.OUTROS, gasto.categoria)
        assertEquals(0, BigDecimal("200").compareTo(gasto.valor))
    }

    @Test fun estornoEEncargoNuncaViramGasto() = runTest {
        val vm = viewModel()
        val fatura = faturaPadrao().copy(
            compras = listOf(
                compra(1, d(22), "20", "ESTORNO", tipo = TipoCompraFatura.ESTORNO),
                compra(2, d(22), "5", "IOF", tipo = TipoCompraFatura.ENCARGO),
            ),
        )
        conferindo(vm, fatura)

        vm.alternarMarcada(1)
        vm.alternarMarcada(2)
        vm.marcarTodas()
        assertTrue(vm.e.faltam.isEmpty())
        assertEquals(listOf(1, 2), vm.e.estornosEEncargos.map { it.id })
        assertTrue(vm.e.compras.none { it.marcada })

        vm.importar()

        assertTrue(repo.gastosGravados.isEmpty())
        // Continuam na fatura gravada (são "compras mantidas").
        assertEquals(listOf(1, 2), api.enviada!!.compras.map { it.indice })
        assertEquals("nenhum gasto novo", vm.e.resumoImportacao)
    }

    @Test fun foraDaViagemNaoViraGastoNemVaiNoEnvio() = runTest {
        val vm = viewModel()
        conferindo(vm)

        vm.alternarMarcada(4)
        vm.marcarTodas()
        assertFalse(vm.e.foraDaViagem.single().marcada)

        vm.importar()

        assertTrue(api.enviada!!.compras.none { it.indice == 4 })
        assertTrue(repo.gastosGravados.none { it.valor.compareTo(BigDecimal("500")) == 0 })
    }

    @Test fun toqueDuploEmImportarMandaUmaRequisicao() = runTest {
        val vm = viewModel()
        conferindo(vm)
        api.segurarGravacao = CompletableDeferred()

        vm.tocarImportar()
        vm.tocarImportar()
        assertEquals(EtapaFatura.Importando, vm.e.etapa)
        runCurrent()
        vm.tocarImportar()
        vm.importar() // a chamada direta também não reentra

        assertEquals(1, api.chamadas.count { it == "gravar" })
        api.segurarGravacao!!.complete(Unit)
        // `runCurrent`, não `advanceUntilIdle`: o "Importar" roda no
        // `backgroundScope` (o escopo do app), que o `advanceUntilIdle` não espera.
        runCurrent()
        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(1, api.chamadas.count { it == "gravar" })
    }

    /** D7: sair da tela no meio do "Importar" não o cancela (a gravação já é de verdade). */
    @Test fun sairDaTelaNoMeioDoImportarNaoCancela() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.alternarMarcada(1)
        api.detalhe = detalhePadrao()
        api.segurarGravacao = CompletableDeferred()

        vm.tocarImportar()
        runCurrent()
        assertEquals(listOf("ler", "gravar"), api.chamadas)

        // A tela some: a leitura e o escopo da tela morrem.
        vm.sairDaTela()
        vm.viewModelScope.cancel()
        api.segurarGravacao!!.complete(Unit)
        runCurrent() // o escopo do app é o `backgroundScope`: o `advanceUntilIdle` não o espera

        assertEquals(listOf("ler", "gravar", "criarGasto", "conciliar"), api.chamadas)
        assertEquals(1, repo.gastosGravados.size)
        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
    }

    @Test fun semRedeDaAFraseDeConexao() = runTest {
        val vm = viewModel()
        api.erroAoLer = UnknownHostException("sem rede")
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        vm.ler()
        assertEquals("Sem conexão com o servidor. Confira a internet e tente de novo.", mensagemDoErro(vm))
    }

    @Test fun timeoutDaAFraseDeConexao() = runTest {
        val vm = viewModel()
        api.erroAoLer = SocketTimeoutException("tempo esgotado")
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        vm.ler()
        assertEquals(ImportarFaturaViewModel.SEM_CONEXAO, mensagemDoErro(vm))
    }

    @Test fun errosForaDoServidorUsamAFraseDoProprioErro() {
        assertEquals(
            "Sua conta mudou durante o envio. Tente de novo.",
            ImportarFaturaViewModel.mensagemDeErro(APIError.SessaoTrocada()),
        )
        assertEquals(
            "Não foi possível ler seu login neste celular. Entre de novo.",
            ImportarFaturaViewModel.mensagemDeErro(APIError.LoginIlegivel()),
        )
        assertEquals("Erro inesperado", ImportarFaturaViewModel.mensagemDeErro(APIError.Unknown()))
        assertEquals("Erro inesperado", ImportarFaturaViewModel.mensagemDeErro(IllegalStateException("falha interna")))
    }

    @Test fun outroErroDoServidorMostraAMensagemDele() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError("Arquivo OFX inválido", "-", 400)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.OFX, "fatura.ofx"))
        vm.ler()
        assertEquals("Arquivo OFX inválido", mensagemDoErro(vm))
    }

    /** `403 subscription_required` (D9): volta à escolha com o aviso de assinatura, sem "erro". */
    @Test fun assinaturaNecessariaVoltaAEscolhaComOAviso() = runTest {
        val vm = viewModel()
        api.erroAoLer = APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "-", 403)
        assertTrue(vm.preparar(byteArrayOf(1), ArquivoFatura.Tipo.PDF, "fatura.pdf"))
        vm.ler()
        assertEquals(EtapaFatura.Escolhendo, vm.e.etapa)
        assertEquals(LeituraComprovante.AVISO_ASSINATURA, vm.e.avisoAssinatura)
    }

    /** Depois de gravar no servidor nada vira "erro" (a pessoa importaria de novo e duplicaria os gastos). */
    @Test fun falhaDepoisDeGravarNaoViraErro() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.alternarMarcada(1)
        api.detalhe = detalhePadrao()
        api.erroAoConciliar = APIError.ServerError("falha", "-", 500)

        vm.importar()

        assertEquals(EtapaFatura.Pronto, vm.e.etapa)
        assertEquals(1, repo.gastosGravados.size)
        // O selo vem do detalhe do `POST /api/faturas` mesmo sem a conciliação nova.
        assertEquals("AUTO_MATCHED", repo.selosOpenFinance.getValue(7).status)
    }

    @Test fun revincularVoltaParaJaLancadas() = runTest {
        val vm = viewModel()
        conferindo(vm)
        vm.desvincular(0)
        vm.alternarMarcada(0)
        assertTrue(vm.e.faltam.single { it.id == 0 }.marcada)

        vm.revincular(0)

        assertEquals(listOf(0), vm.e.jaLancadas.map { it.id })
        vm.importar()
        // Voltou a "Já lançadas": não vira gasto e o vínculo não sai do servidor.
        assertTrue(repo.gastosGravados.isEmpty())
        assertTrue(api.removidos.isEmpty())
    }

    @Test fun semComprasLidasEOVencimentoPadraoEHoje() = runTest {
        val vm = viewModel()
        conferindo(vm, FaturaLida())
        assertTrue(vm.e.compras.isEmpty())
        assertEquals(d(30), vm.e.vencimentoInformado)
    }

    @Test fun tituloDoGastoSoLevaParcelaComMaisDeUma() {
        assertEquals("Uber Brasil", ImportarFaturaViewModel.tituloDoGasto(compra(0, d(21), "1", "UBER BRASIL")))
        assertEquals(
            "Uber Brasil",
            ImportarFaturaViewModel.tituloDoGasto(compra(0, d(21), "1", "UBER BRASIL", parcelaAtual = 1, parcelaTotal = 1)),
        )
        assertEquals("Compra no cartão", ImportarFaturaViewModel.tituloDoGasto(compra(0, d(21), "1", "   ")))
    }

    @Test fun resumoNoPluralESemNada() {
        assertEquals(
            "2 gastos criados · 2 gastos não foram criados · 3 compras já eram lançadas · os gastos novos terminam de ser enviados em segundo plano",
            ImportarFaturaViewModel.resumo(criados = 2, falharam = 2, jaLancadas = 3, emSegundoPlano = true),
        )
        assertEquals("nenhum gasto novo", ImportarFaturaViewModel.resumo(0, 0, 0, false))
        assertEquals("1 gasto não foi criado", ImportarFaturaViewModel.resumo(0, 1, 0, false))
        assertEquals(
            DiaApagado.MENSAGEM,
            ImportarFaturaViewModel.resumo(0, 1, 0, false, falhasDiaApagado = 1),
        )
        assertEquals(
            "1 gasto criado · 1 gasto não foi criado · ${DiaApagado.MENSAGEM}",
            ImportarFaturaViewModel.resumo(1, 2, 0, false, falhasDiaApagado = 1),
        )
        assertEquals(
            "nenhum gasto novo · 2 vínculos não foram desfeitos no servidor",
            ImportarFaturaViewModel.resumo(0, 0, 0, false, vinculosNaoDesfeitos = 2),
        )
        assertEquals(
            "nenhum gasto novo · 1 confirmação não chegou ao servidor",
            ImportarFaturaViewModel.resumo(0, 0, 0, false, confirmacoesNaoEnviadas = 1),
        )
        assertEquals("3 gastos ainda não enviados podem aparecer como faltando", ImportarFaturaViewModel.textoPendentes(3))
    }

    // endregion
}
