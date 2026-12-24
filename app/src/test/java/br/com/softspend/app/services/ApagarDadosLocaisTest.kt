package br.com.softspend.app.services

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.DiaPainel
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.models.contar
import br.com.softspend.app.models.semearViagem
import br.com.softspend.app.network.CofreDeTokensNoCofre
import br.com.softspend.app.network.CofreEmMemoria
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import java.io.File
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `ApagarDadosLocaisTests.swift` do iOS (docs/sync-android.md §8.2): o ponto
 * único apaga do banco as viagens, dias e gastos **só** do `userId` (os de
 * outra conta do aparelho ficam), e limpa as SharedPreferences do app e
 * todos os segredos do cofre.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ApagarDadosLocaisTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val banco = bancoEmMemoria(contexto)

    @After fun fechar() = banco.close()

    /** O banco de teste como uma abertura normal (de verdade, com disco). */
    private fun aberturaNoArquivo() =
        BancoLocal.Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = null)

    /** O contexto do app, só com as pastas da limpeza trocadas pelas do teste. */
    private fun contextoComPastas(
        filesDir: File = contexto.filesDir,
        noBackupFilesDir: File = contexto.noBackupFilesDir,
    ): Context = object : ContextWrapper(contexto) {
        override fun getFilesDir(): File = filesDir
        override fun getNoBackupFilesDir(): File = noBackupFilesDir
    }

    private class ResultadoDaExclusao(
        val falhaDaLimpeza: Throwable?,
        val cofre: CofreEmMemoria,
        val exclusoes: ExclusoesPendentesEmMemoria,
    )

    /**
     * O `AuthService` de produção comandando a limpeza de produção: é ele quem
     * só tira o marcador quando o [ApagarDadosLocais] termina sem falha.
     */
    private suspend fun excluirContaComLimpezaReal(contextoDaLimpeza: Context): ResultadoDaExclusao {
        val usuario = GuardaUsuarioEmMemoria()
        usuario.gravar(UserDTO("u1", "Ana", "ana", "ana@x.com"))
        val cofre = CofreEmMemoria()
        val tokens = CofreDeTokensNoCofre(cofre)
        tokens.gravarRefreshToken("refresh-teste")
        tokens.gravarAccessToken("access-teste")
        // Não é token: a saída da sessão não o apaga; só a limpeza da conta apaga.
        cofre.gravar("segredo_extra", byteArrayOf(1))
        val exclusoes = ExclusoesPendentesEmMemoria()
        var falhaDaLimpeza: Throwable? = null
        val auth = AuthService(
            usuario = usuario,
            tokens = tokens,
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { error("sem login neste teste") },
            registrarNoServidor = { error("sem cadastro neste teste") },
            deletarContaNoServidor = {},
            apagarDadosLocais = { userId ->
                try {
                    ApagarDadosLocais.apagar(userId, contextoDaLimpeza, cofre) { aberturaNoArquivo() }
                } catch (e: Exception) {
                    falhaDaLimpeza = e
                    throw e
                }
            },
            lerRefreshTokenParaRevogar = { null },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = {},
            registrar = {},
            exclusoes = exclusoes,
        )

        auth.deleteAccount()

        return ResultadoDaExclusao(falhaDaLimpeza, cofre, exclusoes)
    }

    @Test fun apagaCiclosDiasGastosUsuarioEMantemOutro() = runTest {
        val minha = banco.semearViagem("u1")
        banco.semearViagem("u1")
        val outra = banco.semearViagem("u2")

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        // Tudo que sobrou no banco é do outro usuário, com o dia e o gasto dele.
        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
        assertEquals(listOf(outra.ciclo), banco.cicloDao().listar("u2"))
        assertEquals(listOf(outra.dia), banco.diaDao().listarDaViagem(outra.ciclo.id, "u2"))
        assertEquals(listOf(outra.gasto), banco.gastoDao().listarDoDia(outra.dia.id, "u2"))
        assertEquals(emptyList<Any>(), banco.cicloDao().listar("u1"))
        assertNull(banco.gastoDao().buscar(minha.gasto.id, "u1"))
    }

    /**
     * Pendente, com falha ou marcado como apagado: sai também (a conta não
     * existe mais no servidor e o sync nunca mais roda para ela). O pendente
     * do outro usuário fica intacto.
     */
    @Test fun apagaPendentesEApagadosDoUsuarioEMantemPendentesDoOutro() = runTest {
        val minha = banco.semearViagem("u1")
        val agora = Instant.parse("2026-12-07T05:06:06Z")
        check(banco.cicloDao().atualizar(minha.ciclo.copy(syncStatusRaw = SyncStatus.FAILED.valor, tentativas = 3), "u1"))
        check(banco.diaDao().atualizar(minha.dia.copy(deletadoEm = agora), "u1"))
        check(banco.gastoDao().atualizar(minha.gasto.copy(deletadoEm = agora, syncError = "erro"), "u1"))
        val outra = banco.semearViagem("u2")

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertEquals(1, banco.contar("ciclo"))
        assertEquals(1, banco.contar("dia"))
        assertEquals(1, banco.contar("gasto"))
        assertEquals(SyncStatus.PENDING, banco.gastoDao().buscar(outra.gasto.id, "u2")!!.syncStatus)
        assertEquals(outra.gasto, banco.gastoDao().buscar(outra.gasto.id, "u2"))
    }

    /** Regra 8 do compartilhamento: a limpeza local descarta a nota que ainda esperava. */
    @Test fun apagaANotaRecebida() = runTest {
        val nota = NotaRecebida()
        nota.guardar(NotaFiscal.Arquivo.Pdf(byteArrayOf(1)))

        ApagarDadosLocais.apagar(
            "u1", contexto, CofreEmMemoria(),
            esvaziarNotaRecebida = nota::esvaziar,
        ) { aberturaNoArquivo() }

        assertNull(nota.tomar())
    }

    /** A nota não tem `userId`: mesmo a limpeza retomada com outra conta logada não a preserva. */
    @Test fun somenteDaContaTambemApagaANotaRecebida() = runTest {
        val nota = NotaRecebida()
        nota.guardar(NotaFiscal.Arquivo.Pdf(byteArrayOf(1)))

        ApagarDadosLocais.apagar(
            "u1", contexto, CofreEmMemoria(),
            esvaziarNotaRecebida = nota::esvaziar,
            somenteDaConta = true,
        ) { aberturaNoArquivo() }

        assertNull(nota.tomar())
    }

    @Test fun apagaAsPreferenciasEOsSegredosDoCofre() = runTest {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        cofre.gravar("access_token", "a".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u1"}""").commit()
        // Uma preferência qualquer, de outra tela: sai junto.
        contexto.getSharedPreferences("avisos", Context.MODE_PRIVATE)
            .edit().putBoolean("ativos", true).commit()

        ApagarDadosLocais.apagar("u1", contexto, cofre) { aberturaNoArquivo() }

        assertNull(
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
                .getString(GuardaUsuarioSalvo.CHAVE, null),
        )
        assertEquals(
            emptyMap<String, Any>(),
            contexto.getSharedPreferences("avisos", Context.MODE_PRIVATE).all,
        )
        assertEquals(emptyList<String>(), cofre.nomes())
    }

    /**
     * Fase 6a (docs/open-finance-e-atalhos-android.md §3.3): as chaves dos
     * avisos enviados e a marca "permissão já pedida" saem; a escolha
     * "Avisos de diária" fica.
     */
    @Test fun apagaAsChavesDosAvisosEMantemAEscolha() = runTest {
        val guarda = AvisosSalvos(contexto)
        guarda.gravarAtivos(false)
        guarda.registrar(setOf("80-c1-2025-07-21", "passou-c1-2025-07-21"))
        guarda.permissaoPedida = true

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        val depois = AvisosSalvos(contexto)
        assertTrue(depois.avisados().isEmpty())
        assertFalse(depois.permissaoPedida)
        assertFalse("a escolha do interruptor fica", depois.ativos.value)
        assertEquals(
            setOf(AvisoDiaria.CHAVE_ATIVOS),
            contexto.getSharedPreferences(AvisosSalvos.ARQUIVO, Context.MODE_PRIVATE).all.keys,
        )
    }

    /** O "Bloquear o app" (`bloqueioAtivo` nas preferências `softspend`) sai com a conta: volta desligado. */
    @Test fun apagaOBloqueioDoApp() = runTest {
        BloqueioSalvo(contexto).gravar(true)
        check(BloqueioSalvo(contexto).ler())

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertFalse(BloqueioSalvo(contexto).ler())
        assertFalse(
            contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE).contains(BloqueioDoApp.CHAVE),
        )
    }

    /** Sem escolha gravada, nada é criado (continua "ausente = ligada"). */
    @Test fun semEscolhaDosAvisosNaoGravaNada() = runTest {
        AvisosSalvos(contexto).registrar(setOf("80-c1-2025-07-21"))

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertEquals(emptyMap<String, Any>(), contexto.getSharedPreferences(AvisosSalvos.ARQUIVO, Context.MODE_PRIVATE).all)
        assertTrue(AvisosSalvos(contexto).ativos.value)
    }

    /** Correção (3) da revisão da 2c: os relatórios exportados (dado financeiro) saem junto (§7.4). */
    @Test fun apagaOsRelatoriosExportados() = runTest {
        val relatorio = PastaDeRelatorios.gravar(contexto.cacheDir, "relatorio_Cuiaba.pdf", byteArrayOf(1, 2, 3))
        val outroCache = java.io.File(contexto.cacheDir, "outro.tmp").apply { writeText("fica") }

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertFalse(relatorio.exists())
        assertFalse(PastaDeRelatorios.pasta(contexto.cacheDir).exists())
        assertTrue(outroCache.exists())
    }

    /**
     * Fase 5a: as notas cifradas do usuário (`noBackupFilesDir/comprovantes/<userId>/`)
     * e a pasta da câmera do sistema saem; as notas de outra conta do aparelho ficam.
     */
    @Test fun apagaAsNotasDoUsuarioEMantemAsDoOutro() = runTest {
        val notas = NotasCifradas(contexto.noBackupFilesDir, ComprovanteCrypto(ArmazemDeChaveEmMemoria(), registrar = {}), registrar = {})
        notas.gravar("u1", byteArrayOf(1, 2, 3))
        notas.gravar("u1", byteArrayOf(4))
        val deOutro = notas.gravar("u2", byteArrayOf(5))
        val camera = File(contexto.cacheDir, "camera").apply { mkdirs() }
        File(camera, "foto.jpg").writeBytes(byteArrayOf(9))

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertFalse(notas.pasta("u1").exists())
        assertTrue(notas.ler("u2", deOutro) is ResultadoLeitura.Aberta)
        assertFalse(camera.exists())
    }

    /**
     * Fase 5e: as compras da fila "sem viagem" do usuário
     * (`noBackupFilesDir/compras-aguardando-viagem.json`) saem; as de outra
     * conta do aparelho ficam no arquivo.
     */
    @Test fun apagaAFilaSemViagemDoUsuarioEMantemADoOutro() = runTest {
        val fila = ComprasAguardandoViagem(
            File(contexto.noBackupFilesDir, ComprasAguardandoViagem.NOME_ARQUIVO),
        )
        fila.adicionar(compraDeTeste("u1"))
        fila.adicionar(compraDeTeste("u1"))
        fila.adicionar(compraDeTeste("u2"))

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        val depois = ComprasAguardandoViagem(
            File(contexto.noBackupFilesDir, ComprasAguardandoViagem.NOME_ARQUIVO),
        )
        assertTrue(depois.ler("u1").isEmpty())
        assertEquals(1, depois.ler("u2").size)
        assertEquals(1, depois.todas().size)
    }

    /**
     * As cópias de quarentena misturam usuários (o banco inteiro e a fila
     * inteira, com estabelecimento e valor): `filesDir/softspend-backup-*` e
     * `noBackupFilesDir/compras-aguardando-viagem.json.corrompido-*` saem
     * todas; arquivos e pastas de outro nome ficam.
     */
    @Test fun apagaAQuarentenaDoBancoEOsCorrompidosDaFila() = runTest {
        val backup = File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261201-000000").apply { mkdirs() }
        File(backup, "softspend.db").writeText("gastos")
        val corrompido = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-20261201-000000-abc12345",
        ).apply { writeText("fila") }
        // Nomes parecidos que não são quarentena: ficam.
        val outraPasta = File(contexto.filesDir, "softspend-outra").apply { mkdirs() }
        val arquivoComNomeDeBackup = File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261202-000000")
            .apply { writeText("não é pasta") }
        val outroCorrompido = File(contexto.noBackupFilesDir, "outro.json.corrompido-1").apply { writeText("fica") }
        val corrompidoSemCarimbo = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido",
        ).apply { writeText("fica") }

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        assertFalse(backup.exists())
        assertFalse(corrompido.exists())
        assertTrue(outraPasta.exists())
        assertTrue(arquivoComNomeDeBackup.exists())
        assertTrue(outroCorrompido.exists())
        assertTrue(corrompidoSemCarimbo.exists())
    }

    /** Várias quarentenas (inclusive a de nome com UUID e a com subpasta): saem todas. */
    @Test fun apagaTodasAsCopiasDeQuarentena() = runTest {
        val backups = listOf("20261201-000000", "20261201-000000-1a2b3c4d", "20261203-101010").map { carimbo ->
            File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}$carimbo").apply {
                mkdirs()
                listOf("", "-wal", "-shm").forEach { File(this, BancoLocal.NOME_ARQUIVO + it).writeText("gastos") }
                File(this, "sub").mkdirs()
                File(this, "sub/extra").writeText("gastos")
            }
        }
        val corrompidos = (1..QuarentenaArquivo.MAXIMO_GUARDADAS).map { i ->
            File(
                contexto.noBackupFilesDir,
                "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-2026120$i-000000-abc1234$i",
            ).apply { writeText("fila") }
        }

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { aberturaNoArquivo() }

        backups.forEach { assertFalse(it.name, it.exists()) }
        corrompidos.forEach { assertFalse(it.name, it.exists()) }
    }

    /**
     * Pasta de backup que não sai é falha crítica: sobe no fim, depois de o
     * resto (preferências, cofre, corrompidos da fila) ter saído — e a
     * exclusão fica pendente para tentar de novo.
     */
    @Test fun falhaNaQuarentenaDoBancoChegaAoFim() = runTest {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u1"}""").commit()
        val backup = File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261201-000000").apply { mkdirs() }
        File(backup, BancoLocal.NOME_ARQUIVO).writeText("gastos")
        val corrompido = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-20261201-000000-abc12345",
        ).apply { writeText("fila") }

        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, cofre,
                banco = { aberturaNoArquivo() },
                apagarCopiaDeQuarentena = { copia ->
                    if (copia.name.startsWith(BancoLocal.PREFIXO_BACKUP)) false else copia.deleteRecursively()
                },
            )
            fail("a falha da quarentena do banco tinha que subir")
        } catch (e: IllegalStateException) {
            assertEquals("Pastas de backup que não saíram: ${backup.name}", e.message)
        }

        assertTrue(backup.exists())
        assertFalse(corrompido.exists())
        assertEquals(emptyList<String>(), cofre.nomes())
        assertNull(
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
                .getString(GuardaUsuarioSalvo.CHAVE, null),
        )
    }

    /** Cópia corrompida da fila que não sai também é falha crítica e sobe no fim. */
    @Test fun falhaNosCorrompidosDaFilaChegaAoFim() = runTest {
        val backup = File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261201-000000").apply { mkdirs() }
        val corrompido = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-20261201-000000-abc12345",
        ).apply { writeText("fila") }

        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, CofreEmMemoria(),
                banco = { aberturaNoArquivo() },
                apagarCopiaDeQuarentena = { copia ->
                    if (copia.name.contains(".corrompido-")) false else copia.deleteRecursively()
                },
            )
            fail("a falha dos corrompidos da fila tinha que subir")
        } catch (e: IllegalStateException) {
            assertEquals("Cópias corrompidas da fila que não saíram: ${corrompido.name}", e.message)
        }

        assertTrue(corrompido.exists())
        assertFalse(backup.exists())
    }

    /**
     * `filesDir` existe, mas não lista (aqui um arquivo comum no lugar da
     * pasta): a limpeza informa a falha no fim — não dá por apagada uma cópia
     * do banco que não conseguiu ver.
     */
    @Test fun filesDirQueExisteMasNaoListaInformaFalhaNoFim() = runTest {
        val arquivoNoLugarDaPasta = File(contexto.filesDir, "files-dir-como-arquivo").apply { writeText("x") }
        assertTrue(arquivoNoLugarDaPasta.exists())
        assertNull(arquivoNoLugarDaPasta.listFiles())
        val contextoDaLimpeza = contextoComPastas(filesDir = arquivoNoLugarDaPasta)
        val minha = banco.semearViagem("u1")
        BloqueioSalvo(contexto).gravar(true)
        check(BloqueioSalvo(contexto).ler())

        val resultado = excluirContaComLimpezaReal(contextoDaLimpeza)

        assertEquals(
            "Não deu para listar a pasta ${arquivoNoLugarDaPasta.name}.",
            resultado.falhaDaLimpeza?.message,
        )
        assertNull(banco.gastoDao().buscar(minha.gasto.id, "u1"))
        assertFalse(BloqueioSalvo(contexto).ler())
        assertEquals(emptyList<String>(), resultado.cofre.nomes())
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), resultado.exclusoes.ler())
    }

    /**
     * `noBackupFilesDir` existe, mas não lista: idem para as cópias
     * corrompidas da fila — a falha sobe no fim e o marcador fica.
     */
    @Test fun noBackupFilesDirQueExisteMasNaoListaInformaFalhaNoFim() = runTest {
        val arquivoNoLugarDaPasta = File(contexto.noBackupFilesDir, "no-backup-como-arquivo").apply { writeText("x") }
        assertTrue(arquivoNoLugarDaPasta.exists())
        assertNull(arquivoNoLugarDaPasta.listFiles())
        val contextoDaLimpeza = contextoComPastas(noBackupFilesDir = arquivoNoLugarDaPasta)
        val minha = banco.semearViagem("u1")
        BloqueioSalvo(contexto).gravar(true)
        check(BloqueioSalvo(contexto).ler())

        val resultado = excluirContaComLimpezaReal(contextoDaLimpeza)

        assertEquals(
            "Não deu para listar a pasta ${arquivoNoLugarDaPasta.name}.",
            resultado.falhaDaLimpeza?.message,
        )
        assertNull(banco.gastoDao().buscar(minha.gasto.id, "u1"))
        assertFalse(BloqueioSalvo(contexto).ler())
        assertEquals(emptyList<String>(), resultado.cofre.nomes())
        assertEquals(listOf(ExclusaoPendente("u1", confirmada = true)), resultado.exclusoes.ler())
    }

    /** Limpeza retomada com outra conta logada: as quarentenas (que misturam usuários) saem também. */
    @Test fun somenteDaContaTambemApagaAsQuarentenas() = runTest {
        val backup = File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261201-000000").apply { mkdirs() }
        File(backup, BancoLocal.NOME_ARQUIVO).writeText("gastos")
        val corrompido = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-20261201-000000-abc12345",
        ).apply { writeText("fila") }

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria(), somenteDaConta = true) { aberturaNoArquivo() }

        assertFalse(backup.exists())
        assertFalse(corrompido.exists())
    }

    /** Com outra conta logada, a falha na quarentena sobe do mesmo jeito. */
    @Test fun somenteDaContaFalhaNaQuarentenaChegaAoFim() = runTest {
        File(contexto.filesDir, "${BancoLocal.PREFIXO_BACKUP}20261201-000000").mkdirs()

        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, CofreEmMemoria(),
                somenteDaConta = true,
                apagarCopiaDeQuarentena = { false },
            ) { aberturaNoArquivo() }
            fail("a falha da quarentena tinha que subir")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.startsWith("Pastas de backup que não saíram"))
        }
    }

    /** Falha ao apagar as notas sobe no fim — depois de tudo o mais ter rodado. */
    @Test fun falhaDasNotasChegaAoFim() = runTest {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u1"}""").commit()
        val corrompido = File(
            contexto.noBackupFilesDir,
            "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-20261201-000000-abc12345",
        ).apply { writeText("fila") }

        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, cofre,
                banco = { aberturaNoArquivo() },
                apagarNotasDoUsuario = { _, _ -> false },
            )
            fail("a falha das notas tinha que subir")
        } catch (e: IllegalStateException) {
            assertEquals("As notas cifradas não saíram.", e.message)
        }

        // Subiu no fim: preferências, cofre e as quarentenas saíram mesmo assim.
        assertNull(
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
                .getString(GuardaUsuarioSalvo.CHAVE, null),
        )
        assertEquals(emptyList<String>(), cofre.nomes())
        assertFalse(corrompido.exists())
    }

    /** Falha ao tirar as compras da fila também sobe no fim. */
    @Test fun falhaDaFilaChegaAoFim() = runTest {
        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, CofreEmMemoria(),
                banco = { aberturaNoArquivo() },
                removerComprasDoUsuario = { _, _ -> false },
            )
            fail("a falha da fila tinha que subir")
        } catch (e: IllegalStateException) {
            assertEquals("A fila sem viagem não saiu.", e.message)
        }
    }

    /**
     * Fase 9b: o resumo do widget (`noBackupFilesDir/painel-hoje.json`) sai, e
     * o widget é avisado para voltar a "Sem viagem" na hora.
     */
    @Test fun apagarContaApagaOResumo() = runTest {
        val arquivo = PainelHoje.arquivo(contexto)
        PainelHoje.gravar(painelDeTeste(), arquivo)
        var avisos = 0

        ApagarDadosLocais.apagar(
            "u1", contexto, CofreEmMemoria(),
            avisadorDoWidget = object : AvisadorDoWidget {
                override suspend fun avisar() {
                    avisos++
                }
            },
        ) { aberturaNoArquivo() }

        assertFalse(arquivo.exists())
        assertNull(PainelHoje.ler(arquivo))
        assertEquals(1, avisos)
    }

    /** O resumo que não sai sobe no fim — depois de o resto ter saído e de o widget ser avisado. */
    @Test fun falhaDoResumoChegaAoFim() = runTest {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        val minha = banco.semearViagem("u1")
        var avisos = 0

        try {
            ApagarDadosLocais.apagar(
                "u1", contexto, cofre,
                apagarResumoDoWidget = { throw java.io.IOException("O resumo do widget não saiu.") },
                avisadorDoWidget = object : AvisadorDoWidget {
                    override suspend fun avisar() {
                        avisos++
                    }
                },
                banco = { aberturaNoArquivo() },
            )
            fail("a falha do resumo tinha que subir")
        } catch (e: java.io.IOException) {
            assertEquals("O resumo do widget não saiu.", e.message)
        }

        assertNull(banco.gastoDao().buscar(minha.gasto.id, "u1"))
        assertEquals(emptyList<String>(), cofre.nomes())
        assertEquals(1, avisos)
    }

    private fun painelDeTeste() = PainelHoje(
        userId = "u1",
        cicloId = java.util.UUID.randomUUID(),
        cidade = "Cuiabá, MT",
        diaria = java.math.BigDecimal("180"),
        dias = listOf(DiaPainel(java.time.LocalDate.of(2026, 7, 11), java.math.BigDecimal("96"))),
    )

    private fun compraDeTeste(userId: String) = CompraAguardandoViagem(
        id = java.util.UUID.randomUUID(),
        userId = userId,
        valor = java.math.BigDecimal("43.10"),
        estabelecimento = "Spoleto",
        cartao = null,
        categoria = br.com.softspend.app.models.Categoria.ALIMENTACAO,
        recebidaEm = java.time.Instant.parse("2026-11-14T14:32:00Z"),
    )

    /** O banco não abriu: as preferências e o cofre saem do mesmo jeito, e o erro sobe no fim. */
    @Test fun falhaNoBancoNaoImpedePreferenciasECofre() = runTest {
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u1"}""").commit()

        try {
            ApagarDadosLocais.apagar("u1", contexto, cofre) { throw IllegalStateException("banco") }
            fail("devia repassar o erro do banco")
        } catch (e: IllegalStateException) {
            assertEquals("banco", e.message)
        }

        assertNull(
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
                .getString(GuardaUsuarioSalvo.CHAVE, null),
        )
        assertEquals(emptyList<String>(), cofre.nomes())
    }

    /** Segredo que não sai do cofre é falha: a exclusão fica pendente em vez de deixar token no aparelho. */
    @Test fun segredoQueNaoSaiDoCofreSobeNoFim() = runTest {
        val teimoso = object : br.com.softspend.app.network.Cofre by CofreEmMemoria() {
            override fun apagar(nome: String) {
                throw IllegalStateException("keystore")
            }
        }
        teimoso.gravar("refresh_token", "r".encodeToByteArray())

        try {
            ApagarDadosLocais.apagar("u1", contexto, teimoso) { aberturaNoArquivo() }
            fail("o segredo que ficou tinha que subir")
        } catch (e: IllegalStateException) {
            assertEquals("Segredos do cofre que não saíram: 1", e.message)
        }
    }

    /**
     * Retomada com outra conta logada (docs/exclusao-de-conta.md): saem só as
     * linhas, notas e compras da conta excluída; as preferências, o cofre, os
     * relatórios, a câmera e o resumo do widget são da conta de agora e ficam.
     */
    @Test fun somenteDaContaNaoTocaNaSessaoDaOutra() = runTest {
        banco.semearViagem("u1")
        val outra = banco.semearViagem("u2")
        val cofre = CofreEmMemoria()
        cofre.gravar("refresh_token", "r2".encodeToByteArray())
        contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE)
            .edit().putString(GuardaUsuarioSalvo.CHAVE, """{"id":"u2"}""").commit()
        val notas = NotasCifradas(contexto.noBackupFilesDir, ComprovanteCrypto(ArmazemDeChaveEmMemoria(), registrar = {}), registrar = {})
        notas.gravar("u1", byteArrayOf(1))
        val relatorio = PastaDeRelatorios.gravar(contexto.cacheDir, "relatorio.pdf", byteArrayOf(1))
        val camera = File(contexto.cacheDir, "camera").apply { mkdirs() }
        val resumo = PainelHoje.arquivo(contexto)
        PainelHoje.gravar(painelDeTeste().copy(userId = "u2"), resumo)

        ApagarDadosLocais.apagar("u1", contexto, cofre, somenteDaConta = true) { aberturaNoArquivo() }

        assertEquals(emptyList<Any>(), banco.cicloDao().listar("u1"))
        assertEquals(listOf(outra.ciclo), banco.cicloDao().listar("u2"))
        assertFalse(notas.pasta("u1").exists())
        assertEquals(listOf("refresh_token"), cofre.nomes())
        assertEquals(
            """{"id":"u2"}""",
            contexto.getSharedPreferences("usuario", Context.MODE_PRIVATE).getString(GuardaUsuarioSalvo.CHAVE, null),
        )
        assertTrue(relatorio.exists())
        assertTrue(camera.exists())
        assertTrue(resumo.exists())
    }

    /** Só da conta, com o banco só em memória: o arquivo do disco é da conta de agora também — falha e fica para depois. */
    @Test fun somenteDaContaComBancoSoEmMemoriaFalhaSemApagarOArquivo() = runTest {
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        arquivo.parentFile!!.mkdirs()
        arquivo.writeText("dados")
        val abertura = BancoLocal.Abertura(banco, semEspacoNoDisco = true, pastaDeBackup = null)

        try {
            ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria(), somenteDaConta = true) { abertura }
            fail("devia falhar para tentar de novo depois")
        } catch (e: IllegalStateException) {
            assertTrue(arquivo.exists())
        }
    }

    /**
     * O banco abriu só em memória por falta de espaço: a limpeza por `userId`
     * não alcançaria o `softspend.db` do disco, então a conta excluída apaga o
     * arquivo com o `-wal` e o `-shm` — e não toca arquivos de outro nome.
     */
    @Test fun bancoSoEmMemoriaApagaOsArquivosDoBancoNoDisco() = runTest {
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        arquivo.parentFile!!.mkdirs()
        val doBanco = listOf("", "-wal", "-shm")
            .map { File(arquivo.parentFile, BancoLocal.NOME_ARQUIVO + it).apply { writeText("dados") } }
        val outro = File(arquivo.parentFile, "outro.db").apply { writeText("fica") }
        val abertura = BancoLocal.Abertura(banco, semEspacoNoDisco = true, pastaDeBackup = null)

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { abertura }

        doBanco.forEach { assertFalse(it.exists()) }
        assertTrue(outro.exists())
    }

    /** Só em memória por erro passageiro: a exclusão de conta faz o mesmo que na falta de espaço. */
    @Test fun bancoPassageiroApagaOsArquivosDoBancoNoDisco() = runTest {
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        arquivo.parentFile!!.mkdirs()
        arquivo.writeText("dados")
        val abertura = BancoLocal.Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = null, aberturaPassageira = true)

        ApagarDadosLocais.apagar("u1", contexto, CofreEmMemoria()) { abertura }

        assertFalse(arquivo.exists())
    }
}
