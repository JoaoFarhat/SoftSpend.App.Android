package br.com.softspend.app.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI.Rota
import br.com.softspend.app.services.AcessoAssinatura
import br.com.softspend.app.services.ConvitesDaViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.ListasDoServidorFalso
import br.com.softspend.app.services.RepositorioViagens
import br.com.softspend.app.services.viagemDeTeste
import java.io.File
import java.math.BigDecimal
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Convidar e entrar com código (viagem compartilhada), com as rotas do
 * convite falsas e o banco do aparelho de verdade (em memória): gerar (sem
 * nada do código em disco ou no log), gerar de novo, cancelar, normalizar,
 * entrar (a viagem aparece com os gastos), cada erro com a frase certa, o
 * 403 de assinatura abrindo o fluxo de assinatura e o "Convidar" só do dono.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ConviteViewModelTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val eu = "usuario-teste"
    private val banco: SoftSpendDatabase = bancoEmMemoria(contexto)
    private val repo = RepositorioViagens(
        banco = banco,
        api = ListasDoServidorFalso(FakeSyncApi()),
        usuarioAtual = { eu },
        estaConectado = { true },
        semEspaco = { false },
    )
    private val api = FakeViagemCompartilhadaAPI()
    private val convites = ConvitesDaViagem(api, repo)

    /** O `AcessoAssinatura` do app, contando quantas vezes abriu o fluxo de assinatura. */
    private class AcessoQueConta : AcessoAssinatura {
        val aberturas = mutableListOf<Throwable>()
        override fun exigirAcesso(): Boolean = true
        override fun tratarErroDeAcesso(erro: Throwable): Boolean {
            val assinatura = erro is br.com.softspend.app.network.APIError && erro.assinaturaNecessaria
            if (assinatura) aberturas += erro
            return assinatura
        }
    }

    private val acesso = AcessoQueConta()

    @Before fun preparar() {
        // O Room responde nas threads dele: o ViewModel segue de onde ele voltar.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ShadowLog.clear()
    }

    @After fun limpar() {
        Dispatchers.resetMain()
        banco.close()
    }

    // region Montagem

    private fun viagemDoServidor(
        id: Long = 10,
        papel: String = PapelNaViagem.DONO,
        gastos: List<Pair<String, String>> = emptyList(),
    ) = CicloResponse(
        id = id,
        clientId = "remoto-$id",
        valorTotal = BigDecimal("300"),
        gastoTotal = gastos.fold(BigDecimal.ZERO) { total, (_, valor) -> total + BigDecimal(valor) },
        periodo = "01/09 - 03/09",
        diaria = BigDecimal("100"),
        titulo = "Lisboa",
        papel = papel,
        membros = listOf(
            MembroResponse("dono-1", "ana", PapelNaViagem.DONO),
            MembroResponse(eu, "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z")),
        ),
        dias = listOf(
            DiaSoftexResponse(
                id = id * 100,
                clientId = "dia-$id",
                data = Instant.parse("2026-09-01T00:00:00Z"),
                dataLocal = "2026-09-01",
                saldo = BigDecimal("100"),
                gastos = gastos.mapIndexed { i, (titulo, valor) ->
                    GastosDiaResponse(
                        id = id * 1000 + i,
                        clientId = "gasto-$id-$i",
                        diaId = id * 100,
                        valor = BigDecimal(valor),
                        titulo = titulo,
                        categoria = "ALIMENTACAO",
                        lancadoPor = "dono-1",
                    )
                },
            ),
        ),
    )

    /** A viagem do dono já no aparelho (lida do servidor, com o id 10 de lá). */
    private fun viagemNoAparelho(papel: String = PapelNaViagem.DONO): UUID =
        runBlocking { repo.gravarViagemRecebida(viagemDoServidor(papel = papel)) }!!

    /** A viagem criada sem internet: está no aparelho, ainda sem o id do servidor. */
    private fun criarViagemSemEnviar(): UUID {
        runBlocking {
            repo.criarViagem(
                destino = "Lisboa",
                ida = LocalDate.of(2026, 9, 1),
                volta = LocalDate.of(2026, 9, 3),
                total = BigDecimal("300"),
            )
        }
        return runBlocking { repo.observarViagens().first() }.single().id
    }

    /** Muda a linha da viagem como o envio ou a leitura do servidor faria. */
    private fun alterarViagemNoBanco(cicloId: UUID, mudar: (CicloSoftex) -> CicloSoftex) {
        runBlocking {
            val dao = banco.cicloDao()
            val ciclo = dao.buscar(cicloId, eu)!!
            dao.atualizar(mudar(ciclo), eu)
        }
    }

    private fun <T> esperar(fluxo: kotlinx.coroutines.flow.StateFlow<T>, condicao: (T) -> Boolean): T =
        runBlocking { withTimeout(5_000) { fluxo.first(condicao) } }

    private fun convidar(cicloId: UUID, salvo: SavedStateHandle = salvoDe(cicloId)) =
        ConvidarViewModel(repo, convites, salvo, acesso)

    private fun abrirConvidar(cicloId: UUID, salvo: SavedStateHandle = salvoDe(cicloId)): ConvidarViewModel {
        val vm = convidar(cicloId, salvo)
        esperar(vm.estado) { !it.gerando }
        return vm
    }

    private fun abrirComCodigo(cicloId: UUID): ConvidarViewModel {
        val vm = abrirConvidar(cicloId)
        vm.gerar()
        esperar(vm.estado) { it.codigo != null }
        return vm
    }

    private fun salvoDe(cicloId: UUID) = SavedStateHandle(mapOf(ConvidarViewModel.ARG_CICLO_ID to cicloId.toString()))

    /** Todo texto de todas as tabelas do banco, linha por linha. */
    private fun textoDoBanco(): String {
        val db = banco.openHelper.readableDatabase
        val tabelas = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return buildString {
            for (tabela in tabelas) {
                db.query("SELECT * FROM `$tabela`").use { c ->
                    while (c.moveToNext()) {
                        for (i in 0 until c.columnCount) {
                            if (c.getType(i) == android.database.Cursor.FIELD_TYPE_STRING) append(c.getString(i)).append('\n')
                        }
                    }
                }
            }
        }
    }

    /** Todo arquivo da pasta do app (preferências, arquivos, cache), como texto. */
    private fun textoDosArquivos(): String {
        val pastas = listOfNotNull(contexto.dataDir, contexto.filesDir, contexto.cacheDir, File(contexto.applicationInfo.dataDir, "shared_prefs"))
        return pastas.filter { it.exists() }
            .flatMap { pasta -> pasta.walkTopDown().filter { it.isFile }.toList() }
            .distinct()
            .joinToString("\n") { runCatching { it.readText() }.getOrDefault("") }
    }

    // endregion

    // region Convidar (o dono)

    @Test fun abrirNaoGeraCodigoAteAPessoaPedir() {
        val vm = convidar(viagemNoAparelho())

        val aberto = esperar(vm.estado) { !it.gerando }
        assertNull(aberto.codigo)
        assertFalse(aberto.gerando)
        assertTrue(api.chamadas.isEmpty())

        vm.gerar()

        val estado = esperar(vm.estado) { it.codigo != null }
        assertEquals("ABCD2345", estado.codigo)
        assertEquals(listOf("GERAR 10"), api.chamadas)
    }

    @Test fun codigoGeradoSoGuardaNaMemoria() {
        val cicloId = viagemNoAparelho()
        val salvo = salvoDe(cicloId)
        val vm = abrirConvidar(cicloId, salvo)

        vm.gerar()

        val estado = esperar(vm.estado) { it.codigo != null }
        assertEquals("ABCD2345", estado.codigo)
        assertFalse(estado.gerando)
        assertEquals(listOf("GERAR 10"), api.chamadas)
        assertEquals(
            "Entre na minha viagem no SoftSpend com o código ABCD2345. Vale por 7 dias.",
            estado.textoParaCompartilhar,
        )

        // Nada do código fora da tela: banco, arquivos (SharedPreferences), estado salvo e log.
        assertFalse("o código foi para o Room", textoDoBanco().contains("ABCD2345"))
        assertFalse("o código foi para um arquivo", textoDosArquivos().contains("ABCD2345"))
        assertTrue(salvo.keys().none { salvo.get<Any?>(it).toString().contains("ABCD2345") })
        assertTrue(ShadowLog.getLogs().none { it.msg.orEmpty().contains("ABCD2345") })
        assertFalse(estado.toString().contains("ABCD2345"))
    }

    @Test fun gerarNovoCodigoTrocaOCodigoNaTela() {
        val vm = abrirComCodigo(viagemNoAparelho())
        assertEquals("ABCD2345", vm.estado.value.codigo)

        vm.gerar()

        assertEquals("WXYZ6789", esperar(vm.estado) { it.codigo == "WXYZ6789" }.codigo)
        assertEquals(listOf("GERAR 10", "GERAR 10"), api.chamadas)
        assertEquals("Gerar um novo código cancela o anterior.", FrasesDoConvite.AVISO_GERAR_NOVO)
    }

    @Test fun cancelarConviteApagaOCodigoEVolta() {
        val vm = abrirComCodigo(viagemNoAparelho())

        vm.cancelar()

        val estado = esperar(vm.estado) { it.concluido }
        assertNull(estado.codigo)
        assertNull(estado.erro)
        assertEquals(listOf("GERAR 10", "CANCELAR 10"), api.chamadas)
    }

    @Test fun cancelarSemInternetMantemOCodigoEAvisa() {
        val vm = abrirComCodigo(viagemNoAparelho())
        api.falhas[Rota.CANCELAR] = UnknownHostException("sem rede")

        vm.cancelar()

        val estado = esperar(vm.estado) { it.erro != null }
        assertEquals("Sem conexão. Tente de novo quando voltar.", estado.erro?.mensagem)
        assertEquals("ABCD2345", estado.codigo)
        assertFalse(estado.concluido)
        assertFalse(estado.cancelando)
    }

    @Test fun gerarSemAssinaturaAbreOFluxoDeAssinatura() {
        api.falhas[Rota.GERAR] = FakeViagemCompartilhadaAPI.semAssinatura()
        val vm = abrirConvidar(viagemNoAparelho())

        vm.gerar()

        val estado = esperar(vm.estado) { it.pedirAssinatura }
        assertEquals(1, acesso.aberturas.size)
        assertNull(estado.erro)
        assertNull(estado.codigo)

        vm.assinaturaVista()
        assertFalse(vm.estado.value.pedirAssinatura)
    }

    @Test fun gerarSemInternetMostraAFraseSemFila() {
        api.falhas[Rota.GERAR] = UnknownHostException("sem rede")
        val vm = abrirConvidar(viagemNoAparelho())

        vm.gerar()

        val estado = esperar(vm.estado) { it.erro != null }
        assertEquals("Sem conexão. Tente de novo quando voltar.", estado.erro?.mensagem)
        assertNull(estado.codigo)
        // Sem fila: só a tentativa da tela; a próxima é o "Gerar código".
        assertEquals(listOf("GERAR 10"), api.chamadas)

        api.falhas.clear()
        vm.erroLido()
        vm.gerar()
        assertEquals("ABCD2345", esperar(vm.estado) { it.codigo != null }.codigo)
    }

    @Test fun viagemDeConvidadoNaoGeraCodigo() {
        val vm = convidar(viagemNoAparelho(papel = PapelNaViagem.CONVIDADO))

        val estado = esperar(vm.estado) { it.concluido }
        assertNull(estado.codigo)
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun viagemNaoSincronizadaNaoChamaServidor() {
        val vm = convidar(criarViagemSemEnviar())

        val estado = esperar(vm.estado) { it.erro != null }
        assertEquals(FrasesDoConvite.VIAGEM_NAO_ENVIADA, estado.erro?.mensagem)
        assertNull(estado.codigo)
        assertTrue(api.chamadas.isEmpty())
    }

    @Test fun gerarReleAViagemQuandoOEnvioTermina() {
        val cicloId = criarViagemSemEnviar()
        val vm = abrirConvidar(cicloId)
        assertEquals(FrasesDoConvite.VIAGEM_NAO_ENVIADA, vm.estado.value.erro?.mensagem)

        vm.erroLido()
        vm.gerar()

        val aindaSemEnvio = esperar(vm.estado) { it.erro != null }
        assertEquals(FrasesDoConvite.VIAGEM_NAO_ENVIADA, aindaSemEnvio.erro?.mensagem)
        assertNull(aindaSemEnvio.codigo)
        assertTrue(api.chamadas.isEmpty())

        alterarViagemNoBanco(cicloId) {
            it.copy(backendId = 7, syncStatusRaw = SyncStatus.SYNCED.valor)
        }
        vm.erroLido()
        vm.gerar()

        val estado = esperar(vm.estado) { it.codigo != null }
        assertEquals("ABCD2345", estado.codigo)
        assertNull(estado.erro)
        assertEquals(listOf("GERAR 7"), api.chamadas)
    }

    @Test fun viagemQueViraDeConvidadoAntesDoGerarVoltaSemChamar() {
        val cicloId = criarViagemSemEnviar()
        val vm = abrirConvidar(cicloId)
        alterarViagemNoBanco(cicloId) { it.copy(papel = PapelNaViagem.CONVIDADO) }

        vm.erroLido()
        vm.gerar()

        val estado = esperar(vm.estado) { it.concluido }
        assertNull(estado.codigo)
        assertNull(estado.erro)
        assertTrue(api.chamadas.isEmpty())
    }

    // endregion

    // region O botão "Convidar" (Detalhe da viagem)

    private fun detalheCom(viagem: br.com.softspend.app.models.Viagem): EstadoDetalheViagem {
        val scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val falso = FakeRepositorioViagens().apply { viagens.value = listOf(viagem) }
        val vm = DetalheViagemViewModel(falso, SavedStateHandle(mapOf(DetalheViagemViewModel.ARG_CICLO_ID to viagem.id.toString())))
        scheduler.advanceUntilIdle()
        return vm.estado.value
    }

    private val base = viagemDeTeste(ida = LocalDate.of(2026, 9, 1), volta = LocalDate.of(2026, 9, 3))

    @Test fun convidarSoAparaODono() {
        assertTrue(detalheCom(base.copy(backendId = 10, papel = PapelNaViagem.DONO)).podeConvidar)
        assertFalse(detalheCom(base.copy(backendId = 10, papel = PapelNaViagem.CONVIDADO)).podeConvidar)
        // A viagem ainda não subiu: não há id no servidor para o convite.
        assertFalse(detalheCom(base.copy(backendId = null, papel = PapelNaViagem.DONO)).podeConvidar)
    }

    // endregion

    // region Entrar com código

    @Test fun normalizaMinusculasEEspacos() {
        assertEquals("ABCD2345", normalizarCodigoConvite("  abcd 2345 "))
        assertEquals("ABCD2345", normalizarCodigoConvite("ab cd\t23-45"))
        assertEquals("ABCD2345", normalizarCodigoConvite("abcd2345xyz"))
        assertTrue(codigoConviteCompleto("ABCD2345"))
        assertFalse(codigoConviteCompleto("ABCD234"))
        assertFalse(codigoConviteCompleto("ABCD234Ç"))

        val vm = EntrarComCodigoViewModel(convites, acesso)
        vm.mudarCodigo("abcd 23")
        assertEquals("ABCD23", vm.estado.value.codigo)
        assertFalse(vm.estado.value.podeEntrar)
        vm.entrar()
        assertTrue("código incompleto não sai", api.chamadas.isEmpty())

        vm.mudarCodigo("abcd 2345")
        assertEquals("ABCD2345", vm.estado.value.codigo)
        assertTrue(vm.estado.value.podeEntrar)
    }

    @Test fun colarAMensagemInteiraAchaOCodigo() {
        val mensagem = FrasesDoConvite.textoParaCompartilhar("ABCD2345")
        assertEquals("ABCD2345", normalizarCodigoConvite(mensagem))
        assertEquals("ABCD2345", normalizarCodigoConvite("Código: abcd-2345"))
        assertEquals("ABCD2345", normalizarCodigoConvite("AB$mensagem"))
        assertEquals("ABCD2345", normalizarCodigoConvite("use o CODIGO abcd2345"))
    }

    @Test fun entrarComAMensagemInteiraMandaSoOCodigo() {
        api.viagemDoConvite = viagemDoServidor(id = 20, papel = PapelNaViagem.CONVIDADO)
        val vm = EntrarComCodigoViewModel(convites, acesso)
        vm.mudarCodigo(FrasesDoConvite.textoParaCompartilhar("ABCD2345"))
        assertEquals("ABCD2345", vm.estado.value.codigo)
        vm.entrar()

        esperar(vm.estado) { it.entrouEm != null }
        assertEquals(listOf("ABCD2345"), api.codigosAceitos)
        assertNull(vm.estado.value.erro)
    }

    @Test fun entrarGravaAViagemComOsGastosEAbre() {
        api.viagemDoConvite = viagemDoServidor(
            id = 20,
            papel = PapelNaViagem.CONVIDADO,
            gastos = listOf("Jantar" to "40", "Café" to "15"),
        )
        val vm = EntrarComCodigoViewModel(convites, acesso)
        vm.mudarCodigo(" abcd 2345 ")
        vm.entrar()

        val id = esperar(vm.estado) { it.entrouEm != null }.entrouEm!!
        assertEquals(listOf("ABCD2345"), api.codigosAceitos)
        assertNull(vm.estado.value.erro)

        val viagem = runBlocking { repo.observarViagem(id).first() }
        assertNotNull(viagem)
        assertTrue(viagem!!.ehConvidado)
        assertEquals(setOf("Jantar", "Café"), viagem.dias.flatMap { it.gastos }.map { it.titulo }.toSet())
        assertTrue(runBlocking { repo.observarViagens().first() }.any { it.id == id })

        vm.viagemAberta()
        assertNull(vm.estado.value.entrouEm)
    }

    @Test fun quemJaParticipaOuEDonoAbreSemErro() {
        val cicloId = viagemNoAparelho(papel = PapelNaViagem.DONO)
        api.viagemDoConvite = viagemDoServidor(id = 10, papel = PapelNaViagem.DONO)
        val vm = EntrarComCodigoViewModel(convites, acesso)
        vm.mudarCodigo("ABCD2345")
        vm.entrar()

        val estado = esperar(vm.estado) { it.entrouEm != null }
        assertEquals(cicloId, estado.entrouEm)
        assertNull(estado.erro)
        assertEquals(1, runBlocking { repo.observarViagens().first() }.size)
    }

    private fun erroAoEntrar(falha: Exception): EstadoEntrarComCodigo {
        api.falhas[Rota.ACEITAR] = falha
        val vm = EntrarComCodigoViewModel(convites, acesso)
        vm.mudarCodigo("abcd2345")
        vm.entrar()
        val estado = esperar(vm.estado) { !it.entrando && (it.erro != null || it.pedirAssinatura) }
        assertNull(estado.entrouEm)
        assertTrue("nada gravado", runBlocking { repo.observarViagens().first() }.isEmpty())
        return estado
    }

    @Test fun codigoInvalidoVencidoOuUsado() {
        assertEquals("Código inválido, vencido ou já usado.", erroAoEntrar(FakeViagemCompartilhadaAPI.codigoInvalido()).erro?.mensagem)
    }

    @Test fun viagemCheia() {
        assertEquals("Esta viagem já tem 5 convidados.", erroAoEntrar(FakeViagemCompartilhadaAPI.viagemCheia()).erro?.mensagem)
    }

    @Test fun limitePorMinutoUsaAFraseDeLimiteDoApp() {
        assertEquals(
            "Muitas tentativas. Tente de novo em instantes.",
            erroAoEntrar(FakeViagemCompartilhadaAPI.limitePorMinuto()).erro?.mensagem,
        )
    }

    @Test fun semInternetMostraAFraseSemFila() {
        val estado = erroAoEntrar(UnknownHostException("sem rede"))
        assertEquals("Sem conexão. Tente de novo quando voltar.", estado.erro?.mensagem)
        assertEquals(listOf("ACEITAR"), api.chamadas)
        // O código fica no campo para tentar de novo.
        assertEquals("ABCD2345", estado.codigo)
    }

    @Test fun semAssinaturaAbreOFluxoDeAssinatura() {
        val estado = erroAoEntrar(FakeViagemCompartilhadaAPI.semAssinatura())
        assertTrue(estado.pedirAssinatura)
        assertNull(estado.erro)
        assertEquals(1, acesso.aberturas.size)
    }

    // endregion
}
