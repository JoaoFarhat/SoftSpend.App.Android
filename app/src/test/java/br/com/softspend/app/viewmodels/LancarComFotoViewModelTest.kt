package br.com.softspend.app.viewmodels

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.models.ResultadoComprovante
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.AplicarLeitura
import br.com.softspend.app.services.ConsentimentoEmMemoria
import br.com.softspend.app.services.ErroDeComprovante
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.FalhaComprovante
import br.com.softspend.app.services.GastoApagado
import br.com.softspend.app.services.LeituraComprovante
import br.com.softspend.app.services.NotaFiscal
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O Lançar com foto (docs/comprovante-android.md §8.2 e §8.3): as etapas
 * consentimento → câmera → confirmar, a nota só em memória, a leitura que
 * não pisa no que a pessoa digitou, o anexar pelo Confirmar (lê no gasto
 * novo, não na edição) e o salvar com a nota (§5.5).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LancarComFotoViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val repo = FakeRepositorioViagens()
    private val relogio by lazy {
        RelogioDoDia(
            relogio = Clock.fixed(Instant.parse("2026-07-05T12:00:00Z"), ZoneId.of("UTC")),
            fuso = { ZoneId.of("America/Sao_Paulo") },
        )
    }

    /** A leitura falsa: aplica a "local" na hora e a "do servidor" quando [servidor] completa. */
    private var servidor = CompletableDeferred<Unit>()
    private var leituras = 0
    private val leitor: suspend (Bitmap, AplicarLeitura) -> String? = { _, aplicar ->
        leituras++
        aplicar("Padaria Local", BigDecimal("10.00"), null)
        servidor.await()
        aplicar("Padaria do Zé", BigDecimal("43.10"), Categoria.COMPRAS)
        null
    }

    private class LeituraSegurada(
        private val titulo: String,
        private val valor: BigDecimal,
    ) {
        val resposta = CompletableDeferred<Unit>()
        var aplicar: AplicarLeitura? = null
            private set

        val ler: suspend (Bitmap, AplicarLeitura) -> String? = { _, aplicar ->
            this.aplicar = aplicar
            resposta.await()
            aplicar(titulo, valor, Categoria.COMPRAS)
            null
        }

        fun aplicarAgora() {
            aplicar?.invoke(titulo, valor, Categoria.COMPRAS)
        }
    }

    @Before fun preparar() = Dispatchers.setMain(dispatcher)
    @After fun limpar() = Dispatchers.resetMain()

    private fun d(n: Int) = LocalDate.of(2026, 7, n)
    private fun foto(largura: Int = 800): Bitmap = Bitmap.createBitmap(largura, 600, Bitmap.Config.ARGB_8888)
    private fun viagem(): Viagem = viagemDeTeste(ida = d(1), volta = d(10))

    private fun lancar(
        viagem: Viagem = viagem(),
        comFoto: Boolean = true,
        consentimento: ConsentimentoEmMemoria = ConsentimentoEmMemoria(leituraAutomatica = true),
        salvo: SavedStateHandle = SavedStateHandle(),
        gastoId: UUID? = null,
        copiarDe: UUID? = null,
        abrir: suspend (Uri) -> NotaFiscal.Arquivo = { NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_LER) },
        codificar: (Bitmap) -> ByteArray? = { byteArrayOf(1, 2, 3) },
        lerComprovante: (suspend (Bitmap, AplicarLeitura) -> String?)? = leitor,
    ): LancarGastoViewModel {
        repo.viagens.value = listOf(viagem)
        salvo[LancarGastoViewModel.ARG_CICLO_ID] = viagem.id.toString()
        if (comFoto) salvo[LancarGastoViewModel.ARG_COM_FOTO] = true
        if (gastoId != null) salvo[LancarGastoViewModel.ARG_GASTO_ID] = gastoId.toString()
        if (copiarDe != null) salvo[LancarGastoViewModel.ARG_COPIAR_DE] = copiarDe.toString()
        return LancarGastoViewModel(
            repositorio = repo,
            relogio = relogio,
            salvo = salvo,
            consentimento = consentimento,
            lerComprovante = lerComprovante,
            abrirArquivo = abrir,
            codificar = codificar,
            trabalho = dispatcher,
        ).also { scheduler.advanceUntilIdle() }
    }

    // MARK: Etapas

    @Test fun comFotoSemRespostaComecaNoConsentimento() {
        val c = ConsentimentoEmMemoria(leituraAutomatica = null)
        val vm = lancar(consentimento = c)
        assertEquals(EtapaLancar.CONSENTIMENTO, vm.estado.value.etapa)

        vm.responderConsentimento(true)
        assertEquals(true, c.leituraAutomatica)
        assertEquals(EtapaLancar.CAMERA, vm.estado.value.etapa)
    }

    @Test fun agoraNaoGravaFalseEVaiParaACamera() {
        val c = ConsentimentoEmMemoria(leituraAutomatica = null)
        val vm = lancar(consentimento = c)
        vm.responderConsentimento(false)
        assertEquals(false, c.leituraAutomatica)
        assertEquals(EtapaLancar.CAMERA, vm.estado.value.etapa)
    }

    @Test fun consentimentoJaRespondidoComecaNaCamera() {
        assertEquals(EtapaLancar.CAMERA, lancar(consentimento = ConsentimentoEmMemoria(false)).estado.value.etapa)
        assertEquals(EtapaLancar.CAMERA, lancar(consentimento = ConsentimentoEmMemoria(true)).estado.value.etapa)
    }

    @Test fun semFotoNuncaPerguntaOConsentimento() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(null))
        assertEquals(EtapaLancar.CONFIRMAR, vm.estado.value.etapa)
        assertFalse(vm.estado.value.comFoto)
        // O voltar é "Cancelar": fecha.
        assertTrue(vm.voltarDoConfirmar())
    }

    @Test fun fotoDaCameraVaiParaOConfirmarELe() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        val e = vm.estado.value
        assertEquals(EtapaLancar.CONFIRMAR, e.etapa)
        assertTrue(e.nota is NotaDoRascunho.Foto)
        assertTrue(e.temComprovante)
        assertTrue(e.lendo)
        assertEquals(1, leituras)
    }

    @Test fun semFotoDaCameraVaiParaOConfirmarSemNota() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.SemFoto)
        assertEquals(EtapaLancar.CONFIRMAR, vm.estado.value.etapa)
        assertNull(vm.estado.value.nota)
        assertFalse(vm.estado.value.temComprovante)
    }

    @Test fun fecharCameraSemNadaFechaOLancar() {
        val vm = lancar()
        assertTrue(vm.fecharCamera())
    }

    @Test fun fecharCameraComTituloVoltaAoConfirmar() {
        val vm = lancar()
        vm.mudarTitulo("Táxi")
        assertFalse(vm.fecharCamera())
        assertEquals(EtapaLancar.CONFIRMAR, vm.estado.value.etapa)
    }

    @Test fun refazerFotoCancelaALeituraEVoltaACamera() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertEquals("Padaria Local", vm.estado.value.rascunho.titulo)

        assertFalse(vm.voltarDoConfirmar())
        assertEquals(EtapaLancar.CAMERA, vm.estado.value.etapa)
        assertFalse(vm.estado.value.lendo)

        // A resposta que chega depois do cancelamento não escreve mais.
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals("Padaria Local", vm.estado.value.rascunho.titulo)
    }

    // MARK: Leitura

    @Test fun leituraLocalAplicaAntesEAServidorSobrepoeSemPisarNoEditado() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertEquals("Padaria Local", vm.estado.value.rascunho.titulo)
        assertEquals("10,00", vm.estado.value.rascunho.valorTexto)
        assertTrue(vm.estado.value.lendo)

        // A pessoa corrige o valor enquanto o servidor lê.
        vm.mudarValor("50,00")
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()

        val r = vm.estado.value.rascunho
        assertEquals("Padaria do Zé", r.titulo)
        assertEquals("50,00", r.valorTexto)
        assertEquals(Categoria.COMPRAS, r.categoria)
        assertTrue(r.leuComprovante)
        assertFalse(vm.estado.value.lendo)
        assertTrue(RascunhoGasto.Campo.VALOR in r.camposEditados)
        assertFalse(RascunhoGasto.Campo.TITULO in r.camposEditados)
    }

    @Test fun leituraTrocaCampoCopiadoENaoTrocaCampoDigitado() {
        val base = viagem()
        val origem = gastoDeTeste(
            titulo = "Táxi", valor = BigDecimal("80"), diaId = base.dias[1].id, categoria = Categoria.TRANSPORTE,
        )
        val v = base.copy(
            dias = base.dias.map { dia -> if (dia.id == origem.diaId) dia.copy(gastos = listOf(origem)) else dia },
        )
        val vm = lancar(v, comFoto = false, copiarDe = origem.id)
        assertEquals("Táxi", vm.estado.value.rascunho.titulo)
        assertEquals("80,00", vm.estado.value.rascunho.valorTexto)

        vm.mudarTitulo("Táxi digitado")
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()

        // A leitura local troca o valor copiado (não digitado), mas não o título digitado.
        assertEquals("Táxi digitado", vm.estado.value.rascunho.titulo)
        assertEquals("10,00", vm.estado.value.rascunho.valorTexto)

        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        val r = vm.estado.value.rascunho
        assertEquals("Táxi digitado", r.titulo)
        assertEquals("43,10", r.valorTexto)
        assertEquals(Categoria.COMPRAS, r.categoria)
    }

    @Test fun semConsentimentoNaoLe() {
        val vm = lancar(consentimento = ConsentimentoEmMemoria(false))
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertEquals(0, leituras)
        assertFalse(vm.estado.value.lendo)
        assertEquals("", vm.estado.value.rascunho.titulo)
    }

    @Test fun avisoDaLeituraVaiParaOFormulario() {
        val vm = LancarGastoViewModel(
            repositorio = repo.also { it.viagens.value = listOf(viagem()) },
            relogio = relogio,
            salvo = SavedStateHandle(mapOf(LancarGastoViewModel.ARG_CICLO_ID to repo.viagens.value.single().id.toString())),
            consentimento = ConsentimentoEmMemoria(true),
            lerComprovante = { _, _ -> LeituraComprovante.AVISO_SEM_LEITURA },
            trabalho = dispatcher,
        )
        scheduler.advanceUntilIdle()
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertEquals(LeituraComprovante.AVISO_SEM_LEITURA, vm.estado.value.rascunho.aviso)
        assertFalse(vm.estado.value.lendo)
    }

    @Test fun removerDuranteALeituraNaoPreencheMais() {
        val leitura = LeituraSegurada("Nota removida", BigDecimal("43.10"))
        val vm = lancar(lerComprovante = leitura.ler)
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.lendo)

        vm.removerComprovante()
        assertNull(vm.estado.value.nota)
        assertFalse(vm.estado.value.lendo)

        leitura.resposta.complete(Unit)
        scheduler.advanceUntilIdle()
        leitura.aplicarAgora()

        val r = vm.estado.value.rascunho
        assertEquals("", r.titulo)
        assertEquals("", r.valorTexto)
        assertFalse(vm.estado.value.lendo)
    }

    @Test fun trocarPorPdfDuranteALeituraNaoPreencheMais() {
        val leitura = LeituraSegurada("Nota trocada", BigDecimal("43.10"))
        val vm = lancar(
            abrir = { NotaFiscal.Arquivo.Pdf(byteArrayOf(0x25, 0x50, 0x44, 0x46)) },
            lerComprovante = leitura.ler,
        )
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.lendo)

        vm.anexarPeloConfirmar(ResultadoComprovante.Arquivo(Uri.parse("content://teste/pdf")))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Pdf)
        assertFalse(vm.estado.value.lendo)

        leitura.resposta.complete(Unit)
        scheduler.advanceUntilIdle()
        leitura.aplicarAgora()

        val r = vm.estado.value.rascunho
        assertEquals("", r.titulo)
        assertEquals("", r.valorTexto)
    }

    @Test fun trocarAFotoDuranteALeituraSoValeANova() {
        val leituraA = LeituraSegurada("Nota A", BigDecimal("11.00"))
        val leituraB = LeituraSegurada("Nota B", BigDecimal("22.00"))
        val lerPorFoto: suspend (Bitmap, AplicarLeitura) -> String? = { imagem, aplicar ->
            if (imagem.width == 700) leituraA.ler(imagem, aplicar) else leituraB.ler(imagem, aplicar)
        }
        val vm = lancar(lerComprovante = lerPorFoto)
        vm.receberDaCamera(ResultadoComprovante.Foto(foto(700)))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.lendo)

        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto(701)))
        scheduler.advanceUntilIdle()
        leituraB.resposta.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals("Nota B", vm.estado.value.rascunho.titulo)
        assertEquals("22,00", vm.estado.value.rascunho.valorTexto)
        assertFalse(vm.estado.value.lendo)

        leituraA.resposta.complete(Unit)
        scheduler.advanceUntilIdle()
        leituraA.aplicarAgora()

        assertEquals("Nota B", vm.estado.value.rascunho.titulo)
        assertEquals("22,00", vm.estado.value.rascunho.valorTexto)
    }

    // MARK: Anexar pelo Confirmar

    @Test fun anexarNoGastoNovoSemRespostaPerguntaEmFolha() {
        val c = ConsentimentoEmMemoria(null)
        val vm = lancar(comFoto = false, consentimento = c)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        assertTrue(vm.estado.value.perguntandoConsentimento)
        assertNull(vm.estado.value.nota)

        vm.responderConsentimento(true)
        scheduler.advanceUntilIdle()
        assertFalse(vm.estado.value.perguntandoConsentimento)
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(1, leituras)
        // Responder pela folha não muda de etapa.
        assertEquals(EtapaLancar.CONFIRMAR, vm.estado.value.etapa)
    }

    @Test fun fecharAFolhaSemResponderAnexaSemLer() {
        val c = ConsentimentoEmMemoria(null)
        val vm = lancar(comFoto = false, consentimento = c)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        vm.consentimentoSemResposta()
        scheduler.advanceUntilIdle()
        assertNull(c.leituraAutomatica)
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(0, leituras)
    }

    @Test fun anexarNaEdicaoNaoLe() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = false)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(0, leituras)
        assertEquals("Almoço", vm.estado.value.rascunho.titulo)
    }

    @Test fun semFotoPeloConfirmarNaoFazNada() {
        val vm = lancar(comFoto = false)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        vm.anexarPeloConfirmar(ResultadoComprovante.SemFoto)
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
    }

    @Test fun pdfEscolhidoNaoPassaPelaLeitura() {
        val vm = lancar(abrir = { NotaFiscal.Arquivo.Pdf(byteArrayOf(0x25, 0x50, 0x44, 0x46)) })
        vm.receberDaCamera(ResultadoComprovante.Arquivo(Uri.parse("content://teste/1")))
        assertTrue(vm.estado.value.preparandoNota)
        scheduler.advanceUntilIdle()
        val e = vm.estado.value
        assertFalse(e.preparandoNota)
        assertTrue(e.nota is NotaDoRascunho.Pdf)
        assertTrue(e.comprovanteEhPdf)
        assertEquals(0, leituras)
    }

    @Test fun arquivoQueNaoAbreMostraAFrase() {
        val vm = lancar(abrir = { NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_PDF_GRANDE) })
        vm.receberDaCamera(ResultadoComprovante.Arquivo(Uri.parse("content://teste/1")))
        scheduler.advanceUntilIdle()
        assertNull(vm.estado.value.nota)
        assertEquals(NotaFiscal.ERRO_PDF_GRANDE, vm.estado.value.rascunho.aviso)
    }

    // MARK: Nota pronta do "Compartilhar"

    @Test fun notaProntaComConsentimentoSimLe() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(true))

        vm.receberNotaPronta(NotaFiscal.Arquivo.Imagem(foto()))
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(1, leituras)
        assertEquals("Padaria Local", vm.estado.value.rascunho.titulo)
    }

    @Test fun notaProntaSemRespostaPerguntaEmFolha() {
        val c = ConsentimentoEmMemoria(null)
        val vm = lancar(comFoto = false, consentimento = c)

        vm.receberNotaPronta(NotaFiscal.Arquivo.Imagem(foto()))

        assertTrue(vm.estado.value.perguntandoConsentimento)
        assertNull(vm.estado.value.nota)
        assertEquals(0, leituras)

        vm.responderConsentimento(true)
        scheduler.advanceUntilIdle()

        assertFalse(vm.estado.value.perguntandoConsentimento)
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(1, leituras)
        assertEquals(EtapaLancar.CONFIRMAR, vm.estado.value.etapa)
    }

    @Test fun notaProntaComConsentimentoNaoAnexaSemLer() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(false))

        vm.receberNotaPronta(NotaFiscal.Arquivo.Imagem(foto()))
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(0, leituras)
        assertFalse(vm.estado.value.lendo)
        assertEquals("", vm.estado.value.rascunho.titulo)
    }

    @Test fun pdfProntoNaoPassaPelaLeitura() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(true))

        vm.receberNotaPronta(NotaFiscal.Arquivo.Pdf(byteArrayOf(0x25, 0x50, 0x44, 0x46)))
        scheduler.advanceUntilIdle()

        val e = vm.estado.value
        assertTrue(e.nota is NotaDoRascunho.Pdf)
        assertTrue(e.comprovanteEhPdf)
        assertFalse(e.preparandoNota)
        assertEquals(0, leituras)
    }

    @Test fun erroDaNotaProntaViraAvisoNoFormulario() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(true))

        vm.receberNotaPronta(NotaFiscal.Arquivo.Erro(NotaFiscal.ERRO_PDF_GRANDE))

        assertNull(vm.estado.value.nota)
        assertEquals(NotaFiscal.ERRO_PDF_GRANDE, vm.estado.value.rascunho.aviso)
    }

    @Test fun notaProntaNaEdicaoNaoLe() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = false)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id, consentimento = ConsentimentoEmMemoria(true))

        vm.receberNotaPronta(NotaFiscal.Arquivo.Imagem(foto()))
        scheduler.advanceUntilIdle()

        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
        assertEquals(0, leituras)
        assertEquals("Almoço", vm.estado.value.rascunho.titulo)
    }

    @Test fun notaProntaComSalvamentoEmAndamentoNaoAnexa() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(true))
        vm.mudarTitulo("Almoço")
        vm.mudarValor("43,10")
        repo.segurarEscrita = CompletableDeferred()
        vm.salvar()
        assertTrue(vm.estado.value.rascunho.salvando)

        vm.receberNotaPronta(NotaFiscal.Arquivo.Imagem(foto()))
        scheduler.advanceUntilIdle()

        assertNull(vm.estado.value.nota)
        assertFalse(vm.estado.value.perguntandoConsentimento)
        assertEquals(0, leituras)

        repo.segurarEscrita?.complete(Unit)
        scheduler.advanceUntilIdle()
    }

    @Test fun salvarEsperaOArquivoTerminarDeAbrir() {
        val abrindo = CompletableDeferred<NotaFiscal.Arquivo>()
        val vm = lancar(abrir = { abrindo.await() })
        vm.receberDaCamera(ResultadoComprovante.Arquivo(Uri.parse("content://teste/1")))
        vm.mudarTitulo("Almoço")
        vm.mudarValor("43,10")
        scheduler.advanceUntilIdle()
        assertFalse(vm.estado.value.podeSalvar)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(repo.gastosGravados.isEmpty())

        abrindo.complete(NotaFiscal.Arquivo.Pdf(byteArrayOf(1)))
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.podeSalvar)
    }

    // MARK: Salvar

    @Test fun salvarGastoNovoLevaAFotoComoJpeg() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.concluido)
        assertEquals("Padaria do Zé", repo.gastosGravados.single().titulo)
        assertEquals(listOf("1" to NotaFiscal.MIME_JPEG), repo.comprovantesAnexados)
    }

    @Test fun salvarCancelaALeituraEmAndamento() {
        val vm = lancar()
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        vm.mudarValor("12,00")
        vm.salvar()
        assertFalse(vm.estado.value.lendo)
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        // O título salvo é o que estava na tela ao tocar em Salvar, não o que o servidor mandaria depois.
        assertEquals("Padaria Local", repo.gastosGravados.single().titulo)
    }

    @Test fun salvarComPdfLevaOMimeDoPdf() {
        val vm = lancar(comFoto = false, abrir = { NotaFiscal.Arquivo.Pdf(byteArrayOf(1, 2)) })
        vm.anexarPeloConfirmar(ResultadoComprovante.Arquivo(Uri.parse("content://teste/2")))
        vm.mudarTitulo("Hotel")
        vm.mudarValor("200")
        scheduler.advanceUntilIdle()
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(listOf("1" to NotaFiscal.MIME_PDF), repo.comprovantesAnexados)
    }

    @Test fun fotoQueNaoDaParaProtegerNaoSalvaOGasto() {
        val vm = lancar(codificar = { null })
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(repo.gastosGravados.isEmpty())
        assertFalse(vm.estado.value.concluido)
        assertFalse(vm.estado.value.rascunho.salvando)
        assertEquals(ErroDeComprovante.MENSAGEM_FALHA_AO_PROTEGER, vm.estado.value.rascunho.aviso)
        // A nota continua no formulário para tentar de novo.
        assertTrue(vm.estado.value.nota is NotaDoRascunho.Foto)
    }

    @Test fun edicaoComNotaQueFalhaSalvaOGastoEAvisa() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = false)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        repo.erroAoAnexar = IllegalStateException("x")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(gasto.id, repo.gastosGravados.single().gastoId)
        assertEquals(FalhaComprovante.MENSAGEM, vm.estado.value.rascunho.aviso)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun edicaoComNotaEmGastoApagadoMostraAFraseENaoFecha() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = false)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id)
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        repo.erroAoAnexar = GastoApagado()

        vm.salvar()
        scheduler.advanceUntilIdle()

        assertEquals(GastoApagado.MENSAGEM, vm.estado.value.rascunho.aviso)
        assertFalse(vm.estado.value.concluido)
    }

    @Test fun removerANotaSalvaNaEdicaoPedeARemocao() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = true)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id)
        assertTrue(vm.estado.value.notaSalva)
        assertTrue(vm.estado.value.temComprovante)
        assertEquals("Editar gasto", br.com.softspend.app.scenes.textoStatusLancar(vm.estado.value))

        vm.removerComprovante()
        assertFalse(vm.estado.value.temComprovante)
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertEquals(listOf(gasto.id), repo.comprovantesRemovidos)
        assertTrue(vm.estado.value.concluido)
    }

    @Test fun edicaoSemMexerNaNotaNaoAnexaNemRemove() {
        val base = viagem()
        val dia = base.dias.first { it.data == d(5) }
        val gasto = gastoDeTeste(titulo = "Almoço", valor = BigDecimal("30"), diaId = dia.id, comComprovante = true)
        val v = base.copy(dias = base.dias.map { if (it.id == dia.id) it.copy(gastos = listOf(gasto)) else it })
        val vm = lancar(viagem = v, comFoto = false, gastoId = gasto.id)
        vm.mudarTitulo("Almoço executivo")
        vm.salvar()
        scheduler.advanceUntilIdle()
        assertTrue(repo.comprovantesAnexados.isEmpty())
        assertTrue(repo.comprovantesRemovidos.isEmpty())
        assertEquals("Almoço executivo", repo.gastosGravados.single().titulo)
    }

    // MARK: Processo morto

    @Test fun processoMortoVoltaAEtapaEOTextoMasNaoANota() {
        val salvo = SavedStateHandle()
        val vm = lancar(salvo = salvo)
        vm.receberDaCamera(ResultadoComprovante.Foto(foto()))
        scheduler.advanceUntilIdle()
        vm.mudarTitulo("Táxi")

        val recriado = lancar(salvo = salvo)
        assertEquals(EtapaLancar.CONFIRMAR, recriado.estado.value.etapa)
        assertEquals("Táxi", recriado.estado.value.rascunho.titulo)
        assertNull(recriado.estado.value.nota)
        // Nada da nota foi para o estado salvo.
        assertTrue(salvo.keys().none { salvo.get<Any>(it) is Bitmap || salvo.get<Any>(it) is ByteArray })
    }

    // MARK: Status do cabeçalho

    @Test fun statusDoCabecalhoNaOrdemDoIos() {
        val vm = lancar()
        val status = { br.com.softspend.app.scenes.textoStatusLancar(vm.estado.value) }
        vm.receberDaCamera(ResultadoComprovante.SemFoto)
        assertEquals("Novo gasto", status())
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        assertEquals("Lendo o comprovante com IA", status())
        servidor.complete(Unit)
        scheduler.advanceUntilIdle()
        assertEquals("Lido do comprovante. Confira.", status())
    }

    @Test fun statusComprovanteAnexadoSemLeitura() {
        val vm = lancar(comFoto = false, consentimento = ConsentimentoEmMemoria(false))
        vm.anexarPeloConfirmar(ResultadoComprovante.Foto(foto()))
        assertEquals("Comprovante anexado", br.com.softspend.app.scenes.textoStatusLancar(vm.estado.value))
        assertEquals("Comprovante anexado. Trocar ou remover", br.com.softspend.app.scenes.rotuloMiniatura(vm.estado.value))
        vm.removerComprovante()
        assertEquals("Adicionar comprovante", br.com.softspend.app.scenes.rotuloMiniatura(vm.estado.value))
    }

    @Test fun fraseDeCadaFalhaAoSalvar() {
        assertEquals(GastoApagado.MENSAGEM, LancarGastoViewModel.fraseDaFalha(GastoApagado()))
        assertEquals(FalhaComprovante.MENSAGEM, LancarGastoViewModel.fraseDaFalha(FalhaComprovante(IllegalStateException())))
        assertEquals(
            ErroDeComprovante.MENSAGEM_FALHA_AO_PROTEGER,
            LancarGastoViewModel.fraseDaFalha(ErroDeComprovante.FalhaAoProteger(null)),
        )
        assertEquals(LancarGastoViewModel.FALHA_AO_SALVAR, LancarGastoViewModel.fraseDaFalha(IllegalStateException()))
    }
}
