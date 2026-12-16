package br.com.softspend.app.services

import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeSyncApi.Endpoint.DELETE_COMPROVANTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_CICLO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_DIAS_LOTE
import br.com.softspend.app.network.FakeSyncApi.Endpoint.POST_GASTO
import br.com.softspend.app.network.FakeSyncApi.Endpoint.UPLOAD_COMPROVANTE
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
 * O envio da nota (docs/comprovante-android.md §6 e §12.3; no estilo dos
 * §8.4 e §8.6 do `sync-android.md`): o [EnvioDeComprovanteDoAparelho] ligado
 * ao [SyncEngine] com a `FakeSyncApi`, notas cifradas de verdade e chave de
 * software. Um erro aqui perde ou troca a nota de um gasto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnvioDeComprovanteTest {

    private val c = CenarioDeNota()
    private val api = c.api
    private val foto = CenarioDeNota.foto()

    @After fun fechar() = c.close()

    // region Nota que abre

    @Test fun notaQueAbreSobeELimpaOPonteiroEOArquivo() = runTest {
        c.s.criarViagemOffline()
        val gasto = c.gasto()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")

        assertEquals(0, c.sync(forcar = true))

        assertEquals(listOf(POST_CICLO, POST_DIAS_LOTE, POST_GASTO, UPLOAD_COMPROVANTE), api.chamadas)
        val upload = api.uploads.single()
        assertEquals(api.gastos.single().id, upload.gastoId)
        assertArrayEquals(foto, upload.bytes)
        assertEquals("image/jpeg", upload.mime)
        val depois = c.gasto()
        assertEquals(api.comprovanteUrl(upload.gastoId), depois.comprovanteUrl)
        assertNotNull(depois.comprovanteUrl)
        assertNull(depois.comprovanteDataCriptografado)
        assertFalse(depois.comprovanteParaRemover)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertEquals(emptyList<Any>(), c.arquivosDeNota())
    }

    @Test fun pdfSobeComoPdf() = runTest {
        val gasto = c.subirGastoSemNota()
        val pdf = "%PDF-1.7 nota".encodeToByteArray()
        c.repo.anexarComprovante(gasto.id, pdf, "application/pdf")

        assertEquals(0, c.sync())

        assertEquals("application/pdf", api.uploads.single().mime)
        assertArrayEquals(pdf, api.uploads.single().bytes)
        assertTrue(c.gasto().comprovanteUrl!!.endsWith(".pdf"))
    }

    /**
     * `anexarComprovanteNovoDuranteOUploadSobeONovo` do iOS: a nota nova
     * anexada durante o upload da antiga fica (ponteiro novo, `pending`,
     * "mudou durante o envio") e uma segunda passada do mesmo `sync` a envia.
     */
    @Test fun anexarComprovanteNovoDuranteOUploadSobeONovo() = runTest {
        val gasto = c.subirGastoSemNota()
        val antiga = CenarioDeNota.foto("NOTA-ANTIGA")
        val nova = CenarioDeNota.foto("NOTA-NOVA")
        c.repo.anexarComprovante(gasto.id, antiga, "image/jpeg")
        val upload1 = api.segurar(UPLOAD_COMPROVANTE)
        val tarefa = with(c) { iniciarSync() }
        upload1.aguardarChegada()

        c.repo.anexarComprovante(gasto.id, nova, "image/jpeg")
        val ponteiroNovo = c.gasto().comprovanteDataCriptografado
        val upload2 = api.segurar(UPLOAD_COMPROVANTE)
        upload1.liberar()
        assertTrue("a nota anexada durante o upload não foi enviada", upload2.chegouAntes(tarefa))

        val meio = c.gasto()
        assertEquals(ponteiroNovo, meio.comprovanteDataCriptografado)
        assertNotNull(meio.comprovanteUrl)
        esperarPendenteSemBackoff(meio.estadoSync)
        assertEquals(1, c.arquivosDeNota().size)

        upload2.liberar()
        assertEquals(0, tarefa.await())

        assertEquals(2, api.uploads.size)
        assertArrayEquals(antiga, api.uploads[0].bytes)
        assertArrayEquals(nova, api.uploads[1].bytes)
        val fim = c.gasto()
        assertNull(fim.comprovanteDataCriptografado)
        assertEquals(SyncStatus.SYNCED, fim.syncStatus)
        assertEquals(emptyList<Any>(), c.arquivosDeNota())
    }

    // endregion

    // region Remoção pendente

    private suspend fun gastoComNotaNoServidor() =
        c.subirGastoSemNota().also { gasto ->
            c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
            check(c.sync() == 0)
            check(c.gasto().comprovanteUrl != null)
            api.limparChamadas()
        }

    /** Remover faz o `DELETE` sem abrir a nota nem tocar a chave. */
    @Test fun remocaoPendenteFazDeleteSemTocarAChave() = runTest {
        val gasto = gastoComNotaNoServidor()
        c.repo.removerComprovante(gasto.id)
        val buscasAntes = c.armazem.buscas.get()

        assertEquals(0, c.sync())

        assertTrue(DELETE_COMPROVANTE in api.chamadas)
        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
        assertEquals(buscasAntes, c.armazem.buscas.get())
        val depois = c.gasto()
        assertNull(depois.comprovanteUrl)
        assertFalse(depois.comprovanteParaRemover)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
        assertNull(api.comprovanteUrl(api.gastos.single().id))
    }

    @Test fun notFoundDaApiNoDeleteContaComoRemovido() = runTest {
        val gasto = gastoComNotaNoServidor()
        c.repo.removerComprovante(gasto.id)
        api.falhar(DELETE_COMPROVANTE, FakeSyncApi.naoEncontrado())

        assertEquals(0, c.sync())

        val depois = c.gasto()
        assertFalse(depois.comprovanteParaRemover)
        assertNull(depois.comprovanteUrl)
        assertEquals(SyncStatus.SYNCED, depois.syncStatus)
    }

    @Test fun notFoundSemRequestIdNoDeleteEhFalhaComum() = runTest {
        val gasto = gastoComNotaNoServidor()
        c.repo.removerComprovante(gasto.id)
        api.falhar(DELETE_COMPROVANTE, FakeSyncApi.rotaInexistente())

        assertEquals(1, c.sync())

        val depois = c.gasto()
        assertTrue(depois.comprovanteParaRemover)
        assertEquals(SyncStatus.FAILED, depois.syncStatus)
        assertEquals(1, depois.tentativas)
        assertNotNull(depois.proximaTentativaEm)
    }

    // endregion

    // region Nota que não abre e chave indisponível

    /** Uma nota gravada com outra chave: o arquivo existe e a chave atual não o abre. */
    private suspend fun gastoComNotaQueNaoAbre() =
        c.subirGastoSemNota().also { gasto ->
            val outraChave = NotasCifradas(
                c.raiz,
                ComprovanteCrypto(ArmazemDeChaveEmMemoria(ArmazemDeChaveEmMemoria.gerarChave()), registrar = {}),
                registrar = {},
            )
            val ponteiro = outraChave.gravar(c.s.userId, foto)
            c.s.editarGasto(gasto.id) { it.copy(comprovanteDataCriptografado = ponteiro) }
        }

    /**
     * `NaoAbre` marca `erroNotaNaoAbre` com backoff e mantém os bytes; o
     * backoff segura as passadas seguintes; "Descartar nota" destrava (o
     * `descartarNotaIlegivelDestrava` do iOS).
     */
    @Test fun notaQueNaoAbreMarcaErroEDescartarDestrava() = runTest {
        val gasto = gastoComNotaQueNaoAbre()
        val ponteiro = c.gasto().comprovanteDataCriptografado

        assertEquals(1, c.sync())

        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
        val falhou = c.gasto()
        assertEquals(SyncStatus.FAILED, falhou.syncStatus)
        assertEquals(SyncEngine.ERRO_NOTA_NAO_ABRE, falhou.syncError)
        assertEquals(1, falhou.tentativas)
        assertNotNull(falhou.proximaTentativaEm)
        assertEquals(ponteiro, falhou.comprovanteDataCriptografado)
        assertEquals(1, c.arquivosDeNota().size)

        // Backoff: sem forçar, a passada seguinte não repete.
        api.limparChamadas()
        c.sync()
        assertTrue(api.chamadas.isEmpty())
        assertEquals(1, c.gasto().tentativas)

        c.repo.removerComprovante(gasto.id)
        val descartado = c.gasto()
        assertNull(descartado.comprovanteDataCriptografado)
        assertTrue(descartado.comprovanteParaRemover)
        assertEquals(emptyList<Any>(), c.arquivosDeNota())

        api.limparChamadas()
        assertEquals(0, c.sync(forcar = true))
        assertTrue(DELETE_COMPROVANTE in api.chamadas)
        val fim = c.gasto()
        assertEquals(SyncStatus.SYNCED, fim.syncStatus)
        assertNull(fim.syncError)
        assertFalse(fim.comprovanteParaRemover)
    }

    /**
     * Keystore ocupado: a nota pode estar boa. Espera 60 s a partir do início
     * do `sync`, **sem** contar tentativa, **sem** erro (nem `erroNotaNaoAbre`),
     * o gasto segue `pending` e a nota fica (o `aguardandoDesbloqueio` do iPhone).
     */
    @Test fun indisponivelEspera60sSemTentativaESemErro() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val ponteiro = c.gasto().comprovanteDataCriptografado
        c.armazem.falhasDeLeitura = 2
        val agora = c.s.agora

        assertEquals(1, c.sync())

        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
        val depois = c.gasto()
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertNull(depois.syncError)
        assertEquals(0, depois.tentativas)
        assertEquals(agora.plusSeconds(60), depois.proximaTentativaEm)
        assertEquals(ponteiro, depois.comprovanteDataCriptografado)
        // A única chave é a criada ao anexar: o soluço não criou outra.
        assertEquals(1, c.armazem.adicionadas.get())

        // Antes dos 60 s, sem forçar, nada é tentado.
        api.limparChamadas()
        assertEquals(1, c.sync())
        assertTrue(api.chamadas.isEmpty())

        // O soluço passou e a espera venceu: a nota sobe.
        c.s.relogio.avancar(60)
        assertEquals(0, c.sync())
        assertArrayEquals(foto, api.uploads.single().bytes)
        assertEquals(SyncStatus.SYNCED, c.gasto().syncStatus)
    }

    /** A nota indisponível não para a rodada: o gasto seguinte ainda sobe a nota dele. */
    @Test fun indisponivelNaoParaARodada() = runTest {
        c.s.criarViagemOffline()
        val dia = c.s.dias().single()
        val segundo = c.s.inserirGasto(dia.id, titulo = "Jantar")
        assertEquals(0, c.sync())
        val primeiro = c.s.gastos().first()
        c.repo.anexarComprovante(primeiro.id, foto, "image/jpeg")
        c.repo.anexarComprovante(segundo.id, foto, "image/jpeg")
        api.limparChamadas()
        // Só a primeira leitura da chave falha (as duas tentativas internas dela).
        c.armazem.falhasDeLeitura = 2

        assertEquals(1, c.sync())

        assertEquals(1, api.uploads.size)
        val esperando = checkNotNull(c.s.gasto(primeiro.id))
        assertEquals(SyncStatus.PENDING, esperando.syncStatus)
        assertEquals(0, esperando.tentativas)
        assertNull(esperando.syncError)
        assertEquals(SyncStatus.SYNCED, checkNotNull(c.s.gasto(segundo.id)).syncStatus)
    }

    // endregion

    // region Regras do motor que continuam valendo

    /** `comprovanteRecusadoFicaPendingSemErro` do iOS: 429 por minuto no upload é espera, não falha. */
    @Test fun comprovanteRecusadoFicaPendingSemErro() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        api.falhar(UPLOAD_COMPROVANTE, FakeSyncApi.limitePorMinuto())
        val agora = c.s.agora

        assertEquals(1, c.sync())

        val depois = c.gasto()
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertNull(depois.syncError)
        assertEquals(0, depois.tentativas)
        assertEquals(agora.plusSeconds(60), depois.proximaTentativaEm)
        assertNotNull(depois.comprovanteDataCriptografado)
        assertEquals(1, c.arquivosDeNota().size)
    }

    /** O usuário trocou durante o upload: nada é marcado, e a nota fica. */
    @Test fun trocaDeContaDuranteOUploadNaoMarcaNada() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val upload = api.segurar(UPLOAD_COMPROVANTE)
        val tarefa = with(c) { iniciarSync() }
        upload.aguardarChegada()
        val antes = c.gasto()

        c.s.usuario.id = "outra-conta"
        upload.liberar()
        tarefa.await()

        val depois = c.gasto()
        assertEquals(antes, depois)
        assertNotNull(depois.comprovanteDataCriptografado)
        assertNull(depois.comprovanteUrl)
        assertEquals(1, c.arquivosDeNota().size)
    }

    @Test fun gastoDeDiaApagadoNaoSobeANota() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        c.s.editarDia(gasto.diaId) { it.copy(deletadoEm = c.s.agora) }

        c.sync(forcar = true)

        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
    }

    @Test fun gastoDeViagemApagadaNaoSobeANota() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        c.s.editarCiclo(c.s.ciclo().id) { it.copy(deletadoEm = c.s.agora) }

        c.sync(forcar = true)

        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
    }

    /** Sem `backendId` (o POST do gasto falhou), a nota espera. */
    @Test fun gastoSemBackendIdEspera() = runTest {
        c.s.criarViagemOffline()
        c.repo.anexarComprovante(c.gasto().id, foto, "image/jpeg")
        api.falhar(POST_GASTO)

        assertEquals(1, c.sync(forcar = true))

        assertFalse(UPLOAD_COMPROVANTE in api.chamadas)
        assertNull(c.gasto().backendId)
        assertEquals(1, c.arquivosDeNota().size)
    }

    /**
     * §4.10 item 2: gasto `failed` com nota guardada, quando o envio dá certo,
     * fica `pending`, 0 tentativas e sem backoff — e com o passo real ligado a
     * nota sobe na mesma passada.
     */
    @Test fun gastoFalhoComNotaTerminaPendenteESobeANota() = runTest {
        c.s.criarViagemOffline()
        c.repo.anexarComprovante(c.gasto().id, foto, "image/jpeg")
        api.falhar(POST_GASTO)
        assertEquals(1, c.sync())
        assertEquals(SyncStatus.FAILED, c.gasto().syncStatus)

        api.pararDeFalhar(POST_GASTO)
        val upload = api.segurar(UPLOAD_COMPROVANTE)
        val tarefa = with(c) { iniciarSync(forcar = true) }
        assertTrue(upload.chegouAntes(tarefa))

        val meio = c.gasto()
        assertNotNull(meio.backendId)
        esperarPendenteSemBackoff(meio.estadoSync)

        upload.liberar()
        assertEquals(0, tarefa.await())
        assertEquals(SyncStatus.SYNCED, c.gasto().syncStatus)
    }

    // endregion
}
