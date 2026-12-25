package br.com.softspend.app.services

import android.database.sqlite.SQLiteException
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.SyncStatus
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * As escritas da nota no [RepositorioViagens] (docs/comprovante-android.md
 * §5.5 e §12.4): a trava "sem espaço e sem internet" (a matriz inteira do
 * `SemEspacoSemInternetTests` para a nota), criar/anexar/trocar/remover, a
 * deduplicação herdando a nota com arquivo próprio (`GastoDuplicadoTests`) e
 * a regra de ouro — nenhum arquivo do aparelho com a nota em texto puro.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotasNoRepositorioTest {

    private val c = CenarioDeNota()
    private val foto = CenarioDeNota.foto()

    @After fun fechar() = c.close()

    private suspend fun abrir(gasto: GastosDia): ByteArray =
        (c.notas.ler(c.s.userId, checkNotNull(gasto.comprovanteDataCriptografado)) as ResultadoLeitura.Aberta).bytes

    private suspend fun esperarErro(tipo: Class<out Throwable>, bloco: suspend () -> Unit): Throwable {
        try {
            bloco()
        } catch (e: Throwable) {
            if (!tipo.isInstance(e)) throw AssertionError("esperava ${tipo.simpleName}, veio ${e::class.simpleName}", e)
            return e
        }
        fail("esperava ${tipo.simpleName}")
        throw IllegalStateException()
    }

    // region Sem espaço e sem internet (a matriz inteira)

    private suspend fun diaVivo() = c.s.criarViagemOffline(comGasto = false).let { c.s.dias().single() }

    @Test fun criarGastoComNotaSemEspacoSemInternetRecusa() = runTest {
        val dia = diaVivo()
        c.semEspaco = true
        c.conectado = false

        esperarErro(ErroSemEspaco::class.java) {
            c.repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, ComprovanteParaGravar(foto))
        }

        assertTrue(c.s.gastos().isEmpty())
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(0, c.envios)
    }

    @Test fun anexarNotaSemEspacoSemInternetRecusa() = runTest {
        val gasto = c.subirGastoSemNota()
        c.semEspaco = true
        c.conectado = false

        esperarErro(ErroSemEspaco::class.java) { c.repo.anexarComprovante(gasto.id, foto, "image/jpeg") }

        assertEquals(gasto, c.gasto())
        assertEquals(emptyList<File>(), c.arquivosDeNota())
    }

    @Test fun matrizComEspacoOuComInternetGrava() = runTest {
        val dia = diaVivo()
        for ((semEspaco, conectado) in listOf(true to true, false to false, false to true)) {
            c.semEspaco = semEspaco
            c.conectado = conectado
            val antes = c.s.gastos().map { it.id }.toSet()

            c.repo.criarGasto(dia.id, "Gasto $semEspaco $conectado", BigDecimal("10"), Categoria.OUTROS, ComprovanteParaGravar(foto))
            val criado = c.s.gastos().single { it.id !in antes }
            assertArrayEquals(foto, abrir(criado))

            val outra = CenarioDeNota.foto("TROCADA-$semEspaco-$conectado")
            c.repo.anexarComprovante(criado.id, outra, "image/jpeg")
            assertArrayEquals(outra, abrir(c.s.gasto(criado.id)!!))
        }
    }

    // endregion

    // region Criar, anexar, trocar e remover

    @Test fun criarGastoComNotaGravaPonteiroEMimeEPedeEnvio() = runTest {
        val dia = diaVivo()

        c.repo.criarGasto(dia.id, "Hotel", BigDecimal("300"), Categoria.OUTROS, ComprovanteParaGravar(foto, "application/pdf"))

        val gasto = c.gasto()
        assertEquals(16, gasto.comprovanteDataCriptografado!!.bytes.size)
        assertEquals("application/pdf", gasto.comprovanteMime)
        assertEquals(SyncStatus.PENDING, gasto.syncStatus)
        assertArrayEquals(foto, abrir(gasto))
        assertEquals(1, c.envios)
        assertValor("300", c.s.ciclo().gastoTotal)
    }

    /** Criar com nota que falha ao proteger: nenhum gasto salvo (a pessoa anexou a nota). */
    @Test fun criarComNotaQueFalhaAoProtegerNaoSalvaOGasto() = runTest {
        val dia = diaVivo()
        c.armazem.falhasDeLeitura = 2

        val erro = esperarErro(ErroDeComprovante.FalhaAoProteger::class.java) {
            c.repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, ComprovanteParaGravar(foto))
        }

        assertEquals("Não foi possível proteger o comprovante neste aparelho. Tente de novo ou lance sem foto.", erro.message)
        assertTrue(c.s.gastos().isEmpty())
        assertValor("0", c.s.ciclo().gastoTotal)
        assertEquals(0, c.armazem.adicionadas.get())
    }

    /** Editar com nota que falha: o gasto fica salvo e sobe `FalhaComprovante`. */
    @Test fun editarComNotaQueFalhaSalvaOGastoELancaFalhaComprovante() = runTest {
        val gasto = c.subirGastoSemNota()
        c.armazem.falhasDeLeitura = 2

        val erro = esperarErro(FalhaComprovante::class.java) {
            c.repo.editarGastoComComprovante(
                gasto.id, gasto.diaId, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO,
                anexar = ComprovanteParaGravar(foto), remover = false,
            )
        }

        assertEquals("O gasto foi salvo, mas o comprovante não. Tente anexar de novo.", erro.message)
        val depois = c.gasto()
        assertEquals("Jantar", depois.titulo)
        assertValor("40", depois.valor)
        assertNull(depois.comprovanteDataCriptografado)
        assertEquals(emptyList<File>(), c.arquivosDeNota())
    }

    /** Editar com nota um gasto apagado: nada é salvo e o erro não vira `FalhaComprovante`. */
    @Test fun editarComNotaEmGastoApagadoLancaGastoApagadoSemSalvarNemDeixarArquivo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.s.editarGasto(gasto.id) { it.copy(deletadoEm = c.s.agora) }
        val antes = c.gasto()
        val totalAntes = c.s.ciclo().gastoTotal
        val envios = c.envios

        val erro = esperarErro(GastoApagado::class.java) {
            c.repo.editarGastoComComprovante(
                gasto.id, gasto.diaId, "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO,
                anexar = ComprovanteParaGravar(foto), remover = false,
            )
        }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.gasto())
        assertEquals(totalAntes, c.s.ciclo().gastoTotal)
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(envios, c.envios)
    }

    /** O gasto some depois de a edição gravar e antes do anexo: o erro atravessa sem embrulho. */
    @Test fun gastoApagadoEntreAEdicaoEOAnexoNaoViraFalhaComprovante() = runTest {
        val fake = FakeRepositorioViagens()
        fake.erroAoAnexar = GastoApagado()

        val erro = esperarErro(GastoApagado::class.java) {
            fake.editarGastoComComprovante(
                UUID.randomUUID(), UUID.randomUUID(), "Jantar", BigDecimal("40"), Categoria.ALIMENTACAO,
                anexar = ComprovanteParaGravar(foto), remover = false,
            )
        }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        assertEquals(1, fake.gastosGravados.size)
    }

    /** A linha não foi gravada (dia que não existe) ou o gasto sumiu: o arquivo cifrado não fica sem dono. */
    @Test fun falhaAoGravarALinhaApagaOArquivo() = runTest {
        diaVivo()

        esperarErro(DiaApagado::class.java) {
            c.repo.criarGasto(UUID.randomUUID(), "X", BigDecimal("1"), Categoria.OUTROS, ComprovanteParaGravar(foto))
        }
        esperarErro(GastoApagado::class.java) { c.repo.anexarComprovante(UUID.randomUUID(), foto, "image/jpeg") }

        assertEquals(emptyList<File>(), c.arquivosDeNota())
    }

    /** Trocar a nota ainda não enviada: o arquivo antigo sai só depois de a linha apontar para o novo. */
    @Test fun trocarANotaApagaOArquivoAntigo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val primeiro = c.gasto().comprovanteDataCriptografado
        val nova = CenarioDeNota.foto("SEGUNDA")

        c.repo.anexarComprovante(gasto.id, nova, "image/jpeg")

        val depois = c.gasto()
        assertNotEquals(primeiro, depois.comprovanteDataCriptografado)
        assertArrayEquals(nova, abrir(depois))
        assertEquals(1, c.arquivosDeNota().size)
        assertFalse(depois.comprovanteParaRemover)
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
    }

    @Test fun removerTiraOPonteiroMarcaARemocaoEApagaOArquivo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val envios = c.envios

        c.repo.removerComprovante(gasto.id)

        val depois = c.gasto()
        assertNull(depois.comprovanteDataCriptografado)
        assertTrue(depois.comprovanteParaRemover)
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(envios + 1, c.envios)
    }

    private suspend fun marcarParado(gastoId: UUID) {
        c.s.alterarGasto(gastoId) {
            it.copy(
                syncStatusRaw = SyncStatus.FAILED.valor,
                syncError = SyncEngine.ERRO_PAROU_DE_ENVIAR,
                tentativas = 3,
                proximaTentativaEm = null,
            )
        }
    }

    @Test fun trocarANotaDeGastoParadoRecomecaAContagem() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        marcarParado(gasto.id)

        c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto("MENOR"), "image/jpeg")

        val depois = c.gasto()
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertNull(depois.syncError)
        assertEquals(0, depois.tentativas)
        assertNull(depois.proximaTentativaEm)
    }

    @Test fun removerANotaDeGastoParadoRecomecaAContagem() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        marcarParado(gasto.id)

        c.repo.removerComprovante(gasto.id)

        val depois = c.gasto()
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertNull(depois.syncError)
        assertEquals(0, depois.tentativas)
        assertNull(depois.proximaTentativaEm)
    }

    @Test fun trocarANotaEmFalhaComumMantemTentativasEPrazo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val prazo = c.s.agora.plusSeconds(240)
        c.s.alterarGasto(gasto.id) {
            it.copy(
                syncStatusRaw = SyncStatus.FAILED.valor,
                syncError = "Dados inválidos",
                tentativas = 2,
                proximaTentativaEm = prazo,
            )
        }

        c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto("MENOR"), "image/jpeg")

        val depois = c.gasto()
        assertEquals(SyncStatus.PENDING, depois.syncStatus)
        assertEquals("Dados inválidos", depois.syncError)
        assertEquals(2, depois.tentativas)
        assertEquals(prazo, depois.proximaTentativaEm)
    }

    /** Remover um gasto que não existe não apaga arquivo nenhum. */
    @Test fun removerQueFalhaNaoApagaArquivo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")

        esperarErro(GastoApagado::class.java) { c.repo.removerComprovante(UUID.randomUUID()) }

        assertEquals(1, c.arquivosDeNota().size)
        assertArrayEquals(foto, abrir(c.gasto()))
    }

    /** Anexar num gasto apagado não grava `PENDING` nele nem deixa o arquivo novo. */
    @Test fun anexarEmGastoApagadoLancaGastoApagadoSemDeixarArquivo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.s.editarGasto(gasto.id) { it.copy(deletadoEm = c.s.agora) }
        val antes = c.gasto()
        val envios = c.envios

        val erro = esperarErro(GastoApagado::class.java) { c.repo.anexarComprovante(gasto.id, foto, "image/jpeg") }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.gasto())
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(envios, c.envios)
    }

    /** Remover a nota de um gasto apagado também não muda a linha nem o arquivo. */
    @Test fun removerEmGastoApagadoLancaGastoApagadoSemMudarNada() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        c.s.editarGasto(gasto.id) { it.copy(deletadoEm = c.s.agora) }
        val antes = c.gasto()
        val envios = c.envios

        val erro = esperarErro(GastoApagado::class.java) { c.repo.removerComprovante(gasto.id) }

        assertEquals(GastoApagado.MENSAGEM, erro.message)
        assertEquals(antes, c.gasto())
        assertArrayEquals(foto, abrir(c.gasto()))
        assertEquals(1, c.arquivosDeNota().size)
        assertEquals(envios, c.envios)
    }

    // endregion

    // region Sair da tela no meio do salvar

    /**
     * A tela fecha (o `viewModelScope` é cancelado) dentro da transação, logo
     * depois do `inserir`: a linha fica gravada e a nota dela continua no disco.
     */
    @Test fun criarComNotaCanceladoNaTransacaoGuardaLinhaEArquivo() = runTest {
        val dia = diaVivo()
        lateinit var chamada: Job
        c.gastoDao.depoisDeGravar = { chamada.cancel() }

        chamada = launch {
            c.repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, ComprovanteParaGravar(foto))
        }
        chamada.join()

        assertTrue(chamada.isCancelled)
        val gasto = c.gasto()
        assertEquals(1, c.arquivosDeNota().size)
        assertArrayEquals(foto, abrir(gasto))
        assertValor("25", c.s.ciclo().gastoTotal)
        assertEquals(1, c.envios)
    }

    /** O mesmo ao trocar a nota: a linha aponta para a nova, que abre, e a anterior sai. */
    @Test fun anexarCanceladoNaTransacaoGuardaANovaEApagaAAnterior() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        c.envios = 0
        val primeiro = c.gasto().comprovanteDataCriptografado
        val nova = CenarioDeNota.foto("SEGUNDA")
        lateinit var chamada: Job
        c.gastoDao.depoisDeGravar = { chamada.cancel() }

        chamada = launch { c.repo.anexarComprovante(gasto.id, nova, "application/pdf") }
        chamada.join()

        assertTrue(chamada.isCancelled)
        val depois = c.gasto()
        assertNotEquals(primeiro, depois.comprovanteDataCriptografado)
        assertEquals("application/pdf", depois.comprovanteMime)
        assertArrayEquals(nova, abrir(depois))
        assertEquals(1, c.arquivosDeNota().size)
        assertEquals(1, c.envios)
    }

    @Test fun removerCanceladoNaTransacaoTiraOPonteiroEApagaOArquivo() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        c.envios = 0
        lateinit var chamada: Job
        c.gastoDao.depoisDeGravar = { chamada.cancel() }

        chamada = launch { c.repo.removerComprovante(gasto.id) }
        chamada.join()

        assertTrue(chamada.isCancelled)
        val depois = c.gasto()
        assertNull(depois.comprovanteDataCriptografado)
        assertTrue(depois.comprovanteParaRemover)
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(1, c.envios)
    }

    /** A transação que falha de verdade (erro do SQLite) continua apagando a nota nova. */
    @Test fun criarComTransacaoQueFalhaApagaANota() = runTest {
        val dia = diaVivo()
        c.gastoDao.falhaAoGravar = SQLiteException("disco cheio")

        esperarErro(SQLiteException::class.java) {
            c.repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, ComprovanteParaGravar(foto))
        }

        assertTrue(c.s.gastos().isEmpty())
        assertValor("0", c.s.ciclo().gastoTotal)
        assertEquals(emptyList<File>(), c.arquivosDeNota())
        assertEquals(0, c.envios)
    }

    @Test fun anexarComTransacaoQueFalhaApagaANovaEMantemAAnterior() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val antes = c.gasto()
        c.gastoDao.falhaAoGravar = SQLiteException("disco cheio")

        esperarErro(SQLiteException::class.java) {
            c.repo.anexarComprovante(gasto.id, CenarioDeNota.foto("SEGUNDA"), "image/jpeg")
        }

        assertEquals(antes, c.gasto())
        assertArrayEquals(foto, abrir(antes))
        assertEquals(1, c.arquivosDeNota().size)
    }

    @Test fun removerComTransacaoQueFalhaMantemPonteiroENota() = runTest {
        val gasto = c.subirGastoSemNota()
        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        val antes = c.gasto()
        val envios = c.envios
        c.gastoDao.falhaAoGravar = SQLiteException("disco cheio")

        esperarErro(SQLiteException::class.java) { c.repo.removerComprovante(gasto.id) }

        assertEquals(antes, c.gasto())
        assertArrayEquals(foto, abrir(antes))
        assertEquals(1, c.arquivosDeNota().size)
        assertEquals(envios, c.envios)
    }

    // endregion

    // region Leitura

    @Test fun lerComprovanteDoRepositorio() = runTest {
        val gasto = c.subirGastoSemNota()
        assertNull(c.repo.lerComprovante(gasto.id))

        c.repo.anexarComprovante(gasto.id, foto, "image/jpeg")
        assertArrayEquals(foto, (c.repo.lerComprovante(gasto.id) as ResultadoLeitura.Aberta).bytes)
    }

    // endregion

    // region Duplicatas (T6) herdando a nota

    private suspend fun gastoServidor(diaId: UUID, clientId: String): GastosDia =
        c.s.inserirGasto(diaId).also {
            c.s.alterarGasto(it.id) { x -> x.copy(backendId = 1000, clientId = clientId, syncStatusRaw = SyncStatus.SYNCED.valor) }
        }

    /** Viagem 10 → dia 100 já no servidor; o servidor devolve o gasto 1000. */
    private suspend fun montarViagemDoServidor(): UUID {
        val ciclo = c.s.inserirCiclo()
        c.s.alterarCiclo(ciclo.id) { it.copy(backendId = 10, syncStatusRaw = SyncStatus.SYNCED.valor) }
        val dia = c.s.inserirDia(ciclo.id)
        c.s.alterarDia(dia.id) { it.copy(backendId = 100, clientId = "d-100", syncStatusRaw = SyncStatus.SYNCED.valor) }
        c.listas.diasPorCiclo = mapOf(
            10L to listOf(listOf(
                DiaSoftexResponse(
                    id = 100, clientId = "d-100", data = DiaDoCalendario.instanteNoFio(dia.data),
                    dataLocal = DiaDoCalendario.texto(dia.data), saldo = BigDecimal("100"),
                    gastos = listOf(
                        GastosDiaResponse(id = 1000, clientId = "g-1000", diaId = 100, valor = BigDecimal("25"), titulo = "Almoço", categoria = "ALIMENTACAO"),
                    ),
                ),
            )),
        )
        return ciclo.id
    }

    /** A que fica (editada) herda a nota da que sai, com o mime e num arquivo novo: apagar um não apaga o outro. */
    @Test fun duplicataEditadaHerdaNotaComMimeEArquivoNovo() = runTest {
        val cicloId = montarViagemDoServidor()
        val dia = c.s.dias().single()
        val doadora = gastoServidor(dia.id, "g-1000")
        val ponteiroDoador = c.notas.gravar(c.s.userId, foto)
        c.s.alterarGasto(doadora.id) { it.copy(comprovanteDataCriptografado = ponteiroDoador, comprovanteMime = "application/pdf") }
        val editada = gastoServidor(dia.id, "g-outra")
        c.s.editarGasto(editada.id) { it.copy(titulo = "Editada") }

        c.repo.abrirViagem(cicloId)

        val unica = c.s.gastos().single()
        assertEquals(editada.id, unica.id)
        assertEquals("application/pdf", unica.comprovanteMime)
        assertNotNull(unica.comprovanteDataCriptografado)
        assertNotEquals(ponteiroDoador, unica.comprovanteDataCriptografado)
        // Apagar o arquivo da que saiu não quebra a nota da que ficou.
        c.notas.apagar(c.s.userId, ponteiroDoador)
        assertArrayEquals(foto, abrir(unica))
    }

    @Test fun duplicataComRemocaoPendenteNaoHerdaNotaDaOutra() = runTest {
        val cicloId = montarViagemDoServidor()
        val dia = c.s.dias().single()
        val doadora = gastoServidor(dia.id, "g-1000")
        c.s.alterarGasto(doadora.id) { it.copy(comprovanteDataCriptografado = c.notas.gravar(c.s.userId, foto)) }
        val removida = gastoServidor(dia.id, "g-outra")
        c.s.editarGasto(removida.id) { it.copy(comprovanteParaRemover = true) }

        c.repo.abrirViagem(cicloId)

        val unica = c.s.gastos().single()
        assertEquals(removida.id, unica.id)
        assertNull(unica.comprovanteDataCriptografado)
        assertTrue(unica.comprovanteParaRemover)
    }

    /** A que tem nota local ainda não enviada fica, com a nota dela. */
    @Test fun duplicataComNotaLocalNaoEnviadaFica() = runTest {
        val cicloId = montarViagemDoServidor()
        val dia = c.s.dias().single()
        gastoServidor(dia.id, "g-1000")
        val comNota = gastoServidor(dia.id, "g-outra")
        val ponteiro = c.notas.gravar(c.s.userId, foto)
        c.s.editarGasto(comNota.id) { it.copy(comprovanteDataCriptografado = ponteiro) }

        c.repo.abrirViagem(cicloId)

        val unica = c.s.gastos().single()
        assertEquals(comNota.id, unica.id)
        assertEquals(ponteiro, unica.comprovanteDataCriptografado)
        assertArrayEquals(foto, abrir(unica))
    }

    // endregion

    // region A regra de ouro

    /**
     * Nenhum arquivo de `filesDir`, `noBackupFilesDir`, `cacheDir` e
     * `externalCacheDir` contém a nota em texto puro depois de criar com nota,
     * trocar a nota e ler de volta.
     */
    @Test fun nenhumArquivoComTextoPuro() = runTest {
        val dia = diaVivo()
        val primeira = CenarioDeNota.foto("PRIMEIRA-NOTA-EM-TEXTO-PURO")
        val segunda = CenarioDeNota.foto("SEGUNDA-NOTA-EM-TEXTO-PURO")
        c.repo.criarGasto(dia.id, "Almoço", BigDecimal("25"), Categoria.ALIMENTACAO, ComprovanteParaGravar(primeira))
        val gasto = c.gasto()
        c.repo.anexarComprovante(gasto.id, segunda, "image/jpeg")
        assertArrayEquals(segunda, abrir(c.gasto()))
        assertEquals(1, c.arquivosDeNota().size)

        val pastas = listOfNotNull(c.contexto.filesDir, c.contexto.noBackupFilesDir, c.contexto.cacheDir, c.contexto.externalCacheDir)
        val arquivos = pastas.flatMap { pasta -> pasta.walkTopDown().filter { it.isFile }.toList() }
        assertTrue(arquivos.isNotEmpty())
        for (arquivo in arquivos) {
            val conteudo = arquivo.readBytes()
            for (marca in listOf("PRIMEIRA-NOTA-EM-TEXTO-PURO", "SEGUNDA-NOTA-EM-TEXTO-PURO")) {
                assertFalse("${arquivo.name} tem a nota em texto puro", contem(conteudo, marca.encodeToByteArray()))
            }
        }
    }

    // endregion

    private fun contem(dados: ByteArray, trecho: ByteArray): Boolean {
        if (dados.size < trecho.size) return false
        return (0..dados.size - trecho.size).any { i -> trecho.indices.all { dados[i + it] == trecho[it] } }
    }
}
