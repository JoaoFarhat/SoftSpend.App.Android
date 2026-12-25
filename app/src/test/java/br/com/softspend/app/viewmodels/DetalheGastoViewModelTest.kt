package br.com.softspend.app.viewmodels

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.ERRO_LER_DADOS
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.paraErro
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.GastoApagado
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.Repositorio
import br.com.softspend.app.services.ResultadoLeitura
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/**
 * §9.6 de `docs/telas-android.md` e §8.4 de `docs/comprovante-android.md`: gasto
 * apagado em outro aparelho com a tela aberta vira "Gasto não encontrado";
 * apagar pede confirmação e não apaga duas vezes; o bloco da nota cobre a nota
 * local, o PDF, a foto do servidor, a ilegível e a indisponível; anexar, trocar,
 * remover e descartar falam com o repositório e falham no "Não deu certo".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class DetalheGastoViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val repo = FakeRepositorioViagens()

    @Before fun preparar() = Dispatchers.setMain(dispatcher)
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)

    private val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)

    private fun viagemComGasto(
        comprovantePdf: Boolean = false,
        comprovanteUrl: String? = null,
    ): Pair<Viagem, UUID> {
        val base = viagemDeTeste(ida = d(1), volta = d(3))
        val gasto = gastoDeTeste(
            titulo = "Almoço", valor = BigDecimal("80"), diaId = base.dias[1].id,
            comprovantePdf = comprovantePdf, comprovanteUrl = comprovanteUrl,
        )
        return base.copy(dias = base.dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it }) to gasto.id
    }

    private fun Viagem.comGasto(gasto: Gasto): Viagem =
        copy(dias = dias.map { if (it.id == gasto.diaId) it.copy(gastos = listOf(gasto)) else it })

    private fun relogioNoDia(n: Int) = RelogioDoDia(
        relogio = Clock.fixed(Instant.parse("2026-07-${"%02d".format(n)}T12:00:00Z"), ZoneId.of("UTC")),
        fuso = { ZoneId.of("America/Sao_Paulo") },
    )

    private fun abrir(
        gastoId: UUID,
        repositorio: Repositorio = repo,
        lerNotaSalva: suspend (UUID) -> ResultadoLeitura? = { repositorio.lerComprovante(it) },
        baixarFoto: suspend (String) -> ByteArray? = { null },
        abrirArquivo: suspend (Uri) -> NotaFiscal.Arquivo = { NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER) },
        relogio: RelogioDoDia = relogioNoDia(2),
    ): DetalheGastoViewModel =
        DetalheGastoViewModel(
            repositorio,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId.toString())),
            lerNotaSalva = lerNotaSalva,
            abrirArquivo = abrirArquivo,
            decodificar = { bitmap },
            baixarFoto = baixarFoto,
            codificar = { byteArrayOf(9) },
            trabalho = dispatcher,
            relogio = relogio,
        ).also { scheduler.advanceUntilIdle() }

    private fun itemDa(viagem: Viagem): GastoComViagem {
        val dia = viagem.dias.first { it.gastos.isNotEmpty() }
        return GastoComViagem(dia.gastos.single(), dia, viagem)
    }

    /** A primeira leitura do gasto quebra como o SQLite; na seguinte o repositório volta ao normal. */
    private class RepositorioComGastoQuebrado(
        private val base: Repositorio,
        private val item: GastoComViagem,
        private val emitirAntesDeQuebrar: Boolean,
    ) : Repositorio by base {
        var chamadasObservarGasto = 0

        override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> {
            chamadasObservarGasto++
            if (chamadasObservarGasto > 1) return base.observarGasto(gastoId)
            return flow {
                if (emitirAntesDeQuebrar) emit(item)
                throw SQLiteException("página corrompida")
            }
        }
    }

    /** Roda o trecho e garante que nenhuma exceção escapou do `viewModelScope`. */
    private fun semExcecaoEscapada(acao: () -> Unit) {
        val escapadas = CopyOnWriteArrayList<Throwable>()
        val anterior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, erro -> escapadas += erro }
        try {
            acao()
            scheduler.advanceUntilIdle()
            assertTrue(
                "exceção escapou do viewModelScope: " + escapadas.joinToString { it::class.simpleName.orEmpty() },
                escapadas.isEmpty(),
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(anterior)
        }
    }

    @Test fun mostraOGastoComODiaEAViagem() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val e = abrir(id).estado.value
        assertFalse(e.carregando)
        assertEquals("Almoço", e.gasto?.gasto?.titulo)
        assertEquals(d(2), e.gasto?.dia?.data)
        assertEquals(viagem.id, e.gasto?.viagem?.id)
    }

    @Test fun gastoInexistenteNaoEncontrado() {
        repo.viagens.value = listOf(viagemComGasto().first)
        val e = abrir(UUID.randomUUID()).estado.value
        assertFalse(e.carregando)
        assertNull(e.gasto)
    }

    @Test fun erroDoBancoNaPrimeiraLeituraLigaFalhaETentaDeNovo() {
        semExcecaoEscapada {
            val (viagem, id) = viagemComGasto()
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComGastoQuebrado(repo, itemDa(viagem), emitirAntesDeQuebrar = false)
            val vm = abrir(id, repositorio = quebrado)

            val falha = vm.estado.value
            assertFalse(falha.carregando)
            assertTrue(falha.leituraFalhou)
            assertNull(falha.gasto)
            assertEquals(ERRO_LER_DADOS, falha.erro)
            assertEquals("Não foi possível ler suas viagens agora. Tente de novo.", falha.erro?.mensagem)

            vm.erroLido()
            assertNull(vm.estado.value.erro)
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.carregando)
            assertFalse(recuperado.leituraFalhou)
            assertEquals(id, recuperado.gasto?.gasto?.id)
            assertEquals("Almoço", recuperado.gasto?.gasto?.titulo)
            assertEquals(2, quebrado.chamadasObservarGasto)
        }
    }

    @Test fun erroDoBancoDepoisDaPrimeiraEmissaoPreservaOGastoETentaDeNovo() {
        semExcecaoEscapada {
            val (viagem, id) = viagemComGasto()
            repo.viagens.value = listOf(viagem)
            val quebrado = RepositorioComGastoQuebrado(repo, itemDa(viagem), emitirAntesDeQuebrar = true)
            val vm = abrir(id, repositorio = quebrado)

            val falha = vm.estado.value
            assertFalse(falha.carregando)
            assertTrue(falha.leituraFalhou)
            assertEquals(id, falha.gasto?.gasto?.id)
            assertEquals(ERRO_LER_DADOS, falha.erro)

            vm.erroLido()
            vm.tentarLerDeNovo()
            scheduler.advanceUntilIdle()

            val recuperado = vm.estado.value
            assertFalse(recuperado.carregando)
            assertFalse(recuperado.leituraFalhou)
            assertEquals(id, recuperado.gasto?.gasto?.id)
            assertEquals(2, quebrado.chamadasObservarGasto)
        }
    }

    /** O sync apagou o gasto (404 em outro aparelho) com a tela aberta. */
    @Test fun gastoApagadoEmOutroAparelhoDuranteATela() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        assertNotNull(vm.estado.value.gasto)

        repo.viagens.value = listOf(viagem.copy(dias = viagem.dias.map { it.copy(gastos = emptyList()) }))
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.gasto)
    }

    @Test fun apagarPedeConfirmacaoAntes() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.pedirApagar()
        assertTrue(vm.estado.value.confirmandoApagar)
        assertTrue(repo.gastosApagados.isEmpty())

        vm.cancelarApagar()
        assertFalse(vm.estado.value.confirmandoApagar)
        assertTrue(repo.gastosApagados.isEmpty())
    }

    @Test fun apagarComSucessoVolta() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.pedirApagar()
        vm.confirmarApagar()
        scheduler.advanceUntilIdle()
        assertEquals(listOf(id), repo.gastosApagados)
        assertTrue(vm.estado.value.concluido)
        assertFalse(vm.estado.value.apagando)
    }

    @Test fun apagarComFalhaMostraNaoDeuCerto() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroNaProximaEscrita = IllegalStateException("falhou")
        vm.pedirApagar()
        vm.confirmarApagar()
        scheduler.advanceUntilIdle()

        val erro = vm.estado.value.erro!!
        assertEquals("Não deu certo", erro.titulo)
        assertEquals("Não foi possível apagar o gasto. Tente novamente.", erro.mensagem)
        assertFalse(vm.estado.value.concluido)
        assertFalse("o botão volta a funcionar", vm.estado.value.apagando)

        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun apagandoNaoApagaDuasVezes() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.segurarEscrita = CompletableDeferred()
        vm.pedirApagar()
        vm.confirmarApagar()
        vm.confirmarApagar()
        vm.pedirApagar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.apagando)
        assertFalse("não reabre a confirmação enquanto apaga", vm.estado.value.confirmandoApagar)

        repo.segurarEscrita!!.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals(1, repo.gastosApagados.size)
    }

    // MARK: Gasto que parou de enviar

    @Test fun tentarDeNovoComFalhaMostraOErro() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        val falha = SQLiteException("página corrompida")
        repo.erroNaProximaEscrita = falha

        vm.tentarEnviarDeNovo()
        scheduler.advanceUntilIdle()

        assertEquals(falha.paraErro(), vm.estado.value.erro)
        assertTrue(repo.gastosTentadosDeNovo.isEmpty())
    }

    // MARK: Lançar de novo

    @Test fun lancarDeNovoUsaAViagemDoGastoQuandoElaTemHoje() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id, relogio = relogioNoDia(2))
        vm.lancarDeNovo()
        scheduler.advanceUntilIdle()
        assertEquals("lancar/${viagem.id}?comFoto=false&copiarDe=$id", vm.estado.value.rotaLancarDeNovo)
        assertEquals(0, repo.chamadasObservarViagens)
        assertNull(vm.estado.value.erro)

        vm.lancarDeNovoNavegado()
        assertNull(vm.estado.value.rotaLancarDeNovo)
    }

    @Test fun viagemEncerradaVaiParaAViagemDeHoje() {
        val (antiga, id) = viagemComGasto()
        val atual = viagemDeTeste(titulo = "Atual", ida = d(5), volta = d(7))
        repo.viagens.value = listOf(antiga, atual)
        val vm = abrir(id, relogio = relogioNoDia(5))
        vm.lancarDeNovo()
        scheduler.advanceUntilIdle()
        assertEquals("lancar/${atual.id}?comFoto=false&copiarDe=$id", vm.estado.value.rotaLancarDeNovo)
    }

    @Test fun falhaAoLerViagensMostraErroDeLeituraENaoNavega() {
        val (antiga, id) = viagemComGasto()
        repo.viagens.value = listOf(antiga)
        val vm = abrir(id, relogio = relogioNoDia(5))
        repo.erroNaLeitura = IllegalStateException("falhou")
        vm.lancarDeNovo()
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.rotaLancarDeNovo)
        assertEquals(DetalheGastoViewModel.ERRO_LER_VIAGENS, vm.estado.value.erro)
    }

    @Test fun semViagemHojeMostraAFraseENaoNavega() {
        val (antiga, id) = viagemComGasto()
        repo.viagens.value = listOf(antiga)
        val vm = abrir(id, relogio = relogioNoDia(5))
        vm.lancarDeNovo()
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.rotaLancarDeNovo)
        assertEquals("Hoje não está em nenhuma viagem. Crie a viagem para lançar este gasto de novo.", vm.estado.value.erro?.mensagem)
    }

    // MARK: A nota do bloco do topo (§8.4)

    @Test fun notaLocalQueAbreViraFotoLocal() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        val e = abrir(id).estado.value
        assertTrue(e.nota is EstadoNotaDetalhe.FotoLocal)
        assertEquals(bitmap, (e.nota as EstadoNotaDetalhe.FotoLocal).imagem)
    }

    @Test fun emissoesDeSyncNaoReleemANotaMasTrocaDeComprovanteRele() {
        val (viagem, id) = viagemComGasto()
        val original = viagem.dias[1].gastos.single()
        val ponteiro = ComprovanteCifrado(byteArrayOf(1))
        val base = original.copy(syncStatus = SyncStatus.PENDING, ponteiroDoComprovante = ponteiro)
        repo.viagens.value = listOf(viagem.comGasto(base))
        var chamadas = 0
        val vm = abrir(
            id,
            lerNotaSalva = {
                chamadas++
                ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
            },
        )
        assertEquals(1, chamadas)
        assertTrue(vm.estado.value.nota is EstadoNotaDetalhe.FotoLocal)

        repo.viagens.value = listOf(viagem.comGasto(base.copy(syncStatus = SyncStatus.SYNCING)))
        scheduler.advanceUntilIdle()
        repo.viagens.value = listOf(viagem.comGasto(base.copy(syncStatus = SyncStatus.SYNCED)))
        scheduler.advanceUntilIdle()
        assertEquals(1, chamadas)

        val ponteiroNovo = ComprovanteCifrado(byteArrayOf(2))
        repo.viagens.value = listOf(
            viagem.comGasto(base.copy(syncStatus = SyncStatus.PENDING, ponteiroDoComprovante = ponteiroNovo)),
        )
        scheduler.advanceUntilIdle()
        assertEquals(2, chamadas)

        repo.viagens.value = listOf(
            viagem.comGasto(
                base.copy(
                    syncStatus = SyncStatus.PENDING,
                    ponteiroDoComprovante = ponteiroNovo,
                    comprovanteUrl = "https://x/comprovantes/trocada.jpg",
                ),
            ),
        )
        scheduler.advanceUntilIdle()
        assertEquals(3, chamadas)
    }

    @Test fun notaPdfViraCaixaPdf() {
        val (viagem, id) = viagemComGasto(comprovantePdf = true)
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
        assertEquals(EstadoNotaDetalhe.Pdf, abrir(id).estado.value.nota)
    }

    @Test fun notaQueNaoAbreViraIlegivel() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.NaoAbre
        assertEquals(EstadoNotaDetalhe.Ilegivel, abrir(id).estado.value.nota)
    }

    @Test fun notaIndisponivelViraIndisponivel() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.Indisponivel(IllegalStateException("ocupado"))
        assertEquals(EstadoNotaDetalhe.Indisponivel, abrir(id).estado.value.nota)
    }

    @Test fun notaIndisponivelTentaDeNovoNaEmissaoSeguinte() {
        val (viagem, id) = viagemComGasto()
        val original = viagem.dias[1].gastos.single()
        val base = original.copy(syncStatus = SyncStatus.PENDING)
        repo.viagens.value = listOf(viagem.comGasto(base))
        var chamadas = 0
        val vm = abrir(
            id,
            lerNotaSalva = {
                chamadas++
                if (chamadas == 1) {
                    ResultadoLeitura.Indisponivel(IllegalStateException("ocupado"))
                } else {
                    ResultadoLeitura.Aberta(byteArrayOf(1, 2, 3))
                }
            },
        )
        assertEquals(1, chamadas)
        assertEquals(EstadoNotaDetalhe.Indisponivel, vm.estado.value.nota)

        repo.viagens.value = listOf(viagem.comGasto(base.copy(syncStatus = SyncStatus.SYNCING)))
        scheduler.advanceUntilIdle()
        assertEquals(2, chamadas)
        assertTrue(vm.estado.value.nota is EstadoNotaDetalhe.FotoLocal)

        repo.viagens.value = listOf(viagem.comGasto(base.copy(syncStatus = SyncStatus.SYNCED)))
        scheduler.advanceUntilIdle()
        assertEquals(2, chamadas)
    }

    @Test fun semComprovanteViraSemComprovante() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(
            viagem.copy(
                dias = viagem.dias.map { d ->
                    d.copy(gastos = d.gastos.map { it.copy(comprovanteAnexado = false) })
                },
            ),
        )
        assertEquals(EstadoNotaDetalhe.SemComprovante, abrir(id).estado.value.nota)
    }

    /** A `comprovanteUrl` sem nota local baixa uma vez só e fica em memória. */
    @Test fun fotoDoServidorBaixaUmaVez() {
        val (viagem, id) = viagemComGasto(comprovanteUrl = "https://x/c.jpg")
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = null
        var chamadas = 0
        val vm = abrir(id, baixarFoto = { chamadas++; byteArrayOf(4, 5, 6) })

        val n = vm.estado.value.nota as EstadoNotaDetalhe.FotoServidor
        assertEquals(bitmap, n.imagem)
        assertEquals(1, chamadas)

        // Uma nova emissão do mesmo gasto não baixa de novo (cache em memória).
        repo.viagens.value = repo.viagens.value.map { it.copy(periodo = "x") }
        scheduler.advanceUntilIdle()
        assertEquals(1, chamadas)
        assertTrue(vm.estado.value.nota is EstadoNotaDetalhe.FotoServidor)
    }

    @Test fun fotoDoServidorQueFalhaViraIcone() {
        val (viagem, id) = viagemComGasto(comprovanteUrl = "https://x/c.jpg")
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = null
        val vm = abrir(id, baixarFoto = { null })
        val n = vm.estado.value.nota as EstadoNotaDetalhe.FotoServidor
        assertNull(n.imagem)
        assertTrue(n.falhou)
    }

    /** A nota abre mas não decodifica e não tem URL do servidor: ícone de "doc com imagem". */
    @Test fun notaSemImagemNemUrlViraSemImagem() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.Aberta(byteArrayOf(1))
        val vm = DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to id.toString())),
            lerNotaSalva = { repo.lerComprovante(it) },
            decodificar = { null },
            trabalho = dispatcher,
        )
        scheduler.advanceUntilIdle()
        assertEquals(EstadoNotaDetalhe.SemImagem, vm.estado.value.nota)
    }

    // MARK: Anexar / trocar / remover / descartar

    @Test fun receberFotoAnexaEmJpeg() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.receberComprovante(ResultadoComprovante.Foto(bitmap))
        scheduler.advanceUntilIdle()
        assertEquals(listOf(id.toString() to NotaFiscal.MIME_JPEG), repo.comprovantesAnexados)
        assertNull(vm.estado.value.erro)
    }

    @Test fun receberArquivoPdfAnexaComoPdf() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id, abrirArquivo = { NotaFiscal.Arquivo.Pdf(byteArrayOf(7)) })
        vm.receberComprovante(ResultadoComprovante.Arquivo(Uri.parse("content://x/nota.pdf")))
        scheduler.advanceUntilIdle()
        assertEquals(listOf(id.toString() to NotaFiscal.MIME_PDF), repo.comprovantesAnexados)
    }

    @Test fun arquivoQueNaoAbreMostraAFrase() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id, abrirArquivo = { NotaFiscal.Arquivo.Erro("O PDF passou de 10 MB.") })
        vm.receberComprovante(ResultadoComprovante.Arquivo(Uri.parse("content://x/nota.pdf")))
        scheduler.advanceUntilIdle()
        assertEquals("Não deu certo", vm.estado.value.erro?.titulo)
        assertEquals("O PDF passou de 10 MB.", vm.estado.value.erro?.mensagem)
        assertTrue(repo.comprovantesAnexados.isEmpty())
    }

    @Test fun anexarComFalhaMostraNaoDeuCerto() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroAoAnexar = IllegalStateException("falhou")
        vm.receberComprovante(ResultadoComprovante.Foto(bitmap))
        scheduler.advanceUntilIdle()
        assertEquals("Não foi possível anexar o comprovante. Tente novamente.", vm.estado.value.erro?.mensagem)
    }

    @Test fun anexarEmGastoApagadoMostraAFrase() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroAoAnexar = GastoApagado()

        vm.receberComprovante(ResultadoComprovante.Foto(bitmap))
        scheduler.advanceUntilIdle()

        assertEquals("Não deu certo", vm.estado.value.erro?.titulo)
        assertEquals(GastoApagado.MENSAGEM, vm.estado.value.erro?.mensagem)
    }

    @Test fun removerComprovanteChamaORepositorio() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        vm.removerComprovante()
        scheduler.advanceUntilIdle()
        assertEquals(listOf(id), repo.comprovantesRemovidos)
    }

    @Test fun removerComFalhaMostraNaoDeuCerto() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroNaProximaEscrita = IllegalStateException("falhou")
        vm.removerComprovante()
        scheduler.advanceUntilIdle()
        assertEquals("Não foi possível remover o comprovante. Tente novamente.", vm.estado.value.erro?.mensagem)
    }

    @Test fun removerEmGastoApagadoMostraAFrase() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        val vm = abrir(id)
        repo.erroNaProximaEscrita = GastoApagado()

        vm.removerComprovante()
        scheduler.advanceUntilIdle()

        assertEquals("Não deu certo", vm.estado.value.erro?.titulo)
        assertEquals(GastoApagado.MENSAGEM, vm.estado.value.erro?.mensagem)
    }

    @Test fun descartarPedeConfirmacao() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.NaoAbre
        val vm = abrir(id)
        vm.pedirDescarte()
        assertTrue(vm.estado.value.confirmandoDescarte)
        assertTrue(repo.comprovantesRemovidos.isEmpty())

        vm.cancelarDescarte()
        assertFalse(vm.estado.value.confirmandoDescarte)
        assertTrue(repo.comprovantesRemovidos.isEmpty())
    }

    @Test fun descartarConfirmadoRemoveANota() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.NaoAbre
        val vm = abrir(id)
        vm.pedirDescarte()
        vm.confirmarDescarte()
        scheduler.advanceUntilIdle()
        assertFalse(vm.estado.value.confirmandoDescarte)
        assertEquals(listOf(id), repo.comprovantesRemovidos)
    }

    @Test fun descartarComFalhaMostraAFrase() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        repo.leituraDoComprovante = ResultadoLeitura.NaoAbre
        val vm = abrir(id)
        repo.erroNaProximaEscrita = IllegalStateException("falhou")
        vm.pedirDescarte()
        vm.confirmarDescarte()
        scheduler.advanceUntilIdle()
        assertEquals("Não foi possível descartar a nota. Tente novamente.", vm.estado.value.erro?.mensagem)
    }

    // region Viagem compartilhada: "Lançado por"

    private fun viagemCompartilhadaComGasto(lancadoPor: String?): Pair<Viagem, UUID> {
        val base = viagemDeTeste(ida = d(1), volta = d(3)).copy(
            backendId = 42,
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
            ),
        )
        val gasto = gastoDeTeste(titulo = "Almoço", diaId = base.dias[1].id).copy(backendId = 900, lancadoPor = lancadoPor)
        return base.comGasto(gasto) to gasto.id
    }

    private fun abrirComConta(gastoId: UUID, meuId: String): DetalheGastoViewModel =
        DetalheGastoViewModel(
            repo,
            SavedStateHandle(mapOf(DetalheGastoViewModel.ARG_GASTO_ID to gastoId.toString())),
            decodificar = { bitmap },
            trabalho = dispatcher,
            relogio = relogioNoDia(2),
            usuarioId = { meuId },
        ).also { scheduler.advanceUntilIdle() }

    @Test fun lancadoPorOutraContaMostraONomeDeUsuario() {
        val (viagem, id) = viagemCompartilhadaComGasto(lancadoPor = "dono-1")
        repo.viagens.value = listOf(viagem)
        assertEquals("Lançado por ana", abrirComConta(id, meuId = "conv-1").estado.value.lancadoPor)
    }

    @Test fun lancadoPelaContaLogadaMostraVoce() {
        val (viagem, id) = viagemCompartilhadaComGasto(lancadoPor = "conv-1")
        repo.viagens.value = listOf(viagem)
        assertEquals("Lançado por você", abrirComConta(id, meuId = "conv-1").estado.value.lancadoPor)
    }

    @Test fun gastoAntigoNaoMostraLancadoPor() {
        val (viagem, id) = viagemCompartilhadaComGasto(lancadoPor = null)
        repo.viagens.value = listOf(viagem)
        assertNull(abrirComConta(id, meuId = "conv-1").estado.value.lancadoPor)
    }

    @Test fun viagemSoDoDonoNaoMostraLancadoPor() {
        val (viagem, id) = viagemComGasto()
        repo.viagens.value = listOf(viagem)
        assertNull(abrirComConta(id, meuId = "dono-1").estado.value.lancadoPor)
    }

    // endregion
}
