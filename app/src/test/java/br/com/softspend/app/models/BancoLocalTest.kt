package br.com.softspend.app.models

import android.content.Context
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.BancoLocal.AcaoFalhaAbertura.EM_MEMORIA_PASSAGEIRO
import br.com.softspend.app.models.BancoLocal.AcaoFalhaAbertura.EM_MEMORIA_SEM_ESPACO
import br.com.softspend.app.models.BancoLocal.AcaoFalhaAbertura.QUARENTENA
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Abertura do banco (docs/sync-android.md §2.7 e §8.1): `FaltaDeEspacoBancoTests`
 * e `QuarentenaArquivoTests` do iOS. Os arquivos são os de verdade do Robolectric
 * (`databases/softspend.db` e `filesDir`), novos a cada teste.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class BancoLocalTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val arquivo: File = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
    private val pastaDeBackups: File = contexto.filesDir
    private val agora = Instant.parse("2026-12-07T04:29:45Z")
    private val abertos = mutableListOf<SoftSpendDatabase>()
    private val contador = BancoLocal.ContadorDePassageiras(contexto)

    @After fun fechar() {
        abertos.forEach { it.close() }
        BancoLocal.esquecerParaTestes()
    }

    // MARK: - Decisão pelo erro (`FaltaDeEspacoBancoTests`)

    @Test fun sqliteCheio() {
        // SQLITE_FULL (13), a forma que o Android dá ao disco cheio no SQLite.
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(SQLiteFullException("database or disk is full")))
    }

    @Test fun discoIoComSqliteFull() {
        val erro = SQLiteDiskIOException("disk I/O error (code 13 SQLITE_FULL)")
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(erro))
        // Outro erro de disco não é falta de espaço.
        assertEquals(QUARENTENA, acao(SQLiteDiskIOException("disk I/O error (code 10)")))
    }

    @Test fun enospc() {
        // ENOSPC direto, um andar abaixo do SQLite.
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(ErrnoException("write", OsConstants.ENOSPC)))
        assertEquals(QUARENTENA, acao(ErrnoException("write", OsConstants.EIO)))
    }

    @Test fun arquivoSemEspaco() {
        // A escrita de arquivo recusada por disco cheio, como o libcore escreve.
        val erro = IOException("write failed: ENOSPC (No space left on device)")
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(erro))
    }

    @Test fun espacoEmErroSubjacente() {
        // O erro que chega costuma embrulhar a falta de espaço em outro maior.
        val sqlite = IllegalStateException("falha ao abrir", SQLiteException("erro", SQLiteFullException("cheio")))
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(sqlite))

        val errno = RuntimeException("falha", IOException("write failed", ErrnoException("write", OsConstants.ENOSPC)))
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(errno))
    }

    @Test fun bancoIncompativelMoveParaQuarentena() {
        // O erro do Room para banco de versão sem migração.
        val erro = IllegalStateException("A migration from 7 to 1 was required but not found.")
        assertEquals(QUARENTENA, acao(erro))
    }

    @Test fun sqliteOcupadoSemArquivoMoveParaQuarentena() {
        // SQLITE_BUSY não é falta de espaço (como no iOS); sem arquivo não há o que proteger.
        assertEquals(QUARENTENA, acao(SQLiteDatabaseLockedException("database is locked")))
    }

    // MARK: - Erro passageiro

    /** Os erros passageiros: banco ocupado, sem permissão, que não abriu, e o `errno` de cada um. */
    private fun errosPassageiros(): List<Throwable> = listOf(
        SQLiteDatabaseLockedException("database is locked"),
        SQLiteAccessPermException("attempt to write a readonly database"),
        SQLiteCantOpenDatabaseException("unable to open database file"),
        ErrnoException("open", OsConstants.EACCES),
        ErrnoException("open", OsConstants.EPERM),
        ErrnoException("open", OsConstants.EAGAIN),
    )

    @Test fun passageiroDiretoComArquivoAbreEmMemoria() {
        for (erro in errosPassageiros()) {
            assertEquals(erro.toString(), EM_MEMORIA_PASSAGEIRO, acao(erro, arquivoExiste = true))
            assertEquals(erro.toString(), QUARENTENA, acao(erro, arquivoExiste = false))
        }
    }

    @Test fun passageiroComoCausaComArquivoAbreEmMemoria() {
        for (erro in errosPassageiros()) {
            val embrulhado = IllegalStateException("falha ao abrir", IOException("por baixo", erro))
            assertEquals(erro.toString(), EM_MEMORIA_PASSAGEIRO, acao(embrulhado, arquivoExiste = true))
            assertEquals(erro.toString(), QUARENTENA, acao(embrulhado, arquivoExiste = false))
        }
    }

    @Test fun outroErrnoComArquivoMoveParaQuarentena() {
        assertEquals(QUARENTENA, acao(ErrnoException("read", OsConstants.EIO), arquivoExiste = true))
        assertEquals(QUARENTENA, acao(RuntimeException("qualquer"), arquivoExiste = true))
    }

    @Test fun faltaDeEspacoVenceOPassageiro() {
        val erro = ErrnoException("write", OsConstants.ENOSPC, SQLiteDatabaseLockedException("database is locked"))
        assertEquals(EM_MEMORIA_SEM_ESPACO, acao(erro, arquivoExiste = true))
    }

    @Test fun erroQualquerMoveParaQuarentena() {
        assertEquals(QUARENTENA, acao(RuntimeException("qualquer")))
    }

    @Test fun causaCircularNaoTrava() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertEquals(QUARENTENA, acao(a))
    }

    // MARK: - Abertura de verdade

    @Test fun semArquivoAbreBancoNovoSemQuarentena() {
        val abertura = abrir()

        assertFalse(abertura.semEspacoNoDisco)
        assertNull(abertura.pastaDeBackup)
        assertTrue(arquivo.exists())
        assertEquals(emptyList<String>(), backups())
    }

    @Test fun abreUmaVezSo() {
        val primeira = BancoLocal.abertura(contexto)
        val segunda = BancoLocal.abertura(contexto)

        assertSame(primeira, segunda)
        assertFalse(primeira.semEspacoNoDisco)
    }

    /** Sem espaço: o banco abre só em memória e nenhum arquivo é tocado (nem movido, nem apagado, nem escrito). */
    @Test fun semEspacoAbreEmMemoriaSemTocarArquivos() = runTest {
        val conteudos = escreverArquivosDoBanco()

        val abertura = abrir(abrirNoArquivo = { throw SQLiteFullException("database or disk is full") })

        assertTrue(abertura.semEspacoNoDisco)
        assertNull(abertura.pastaDeBackup)
        assertEquals(conteudos, lerArquivosDoBanco())
        assertEquals(emptyList<String>(), backups())
        // O banco em memória responde (vazio).
        assertEquals(emptyList<CicloSoftex>(), abertura.banco.cicloDao().listar("u1"))
    }

    /** Banco de uma versão que este app não sabe migrar (aqui, a 7): vai inteiro para a quarentena e um novo abre. */
    @Test fun bancoDeVersaoSemMigracaoVaiParaQuarentena() = runTest {
        arquivo.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(arquivo, null).use { db ->
            db.execSQL("CREATE TABLE pendente (texto TEXT)")
            db.execSQL("INSERT INTO pendente VALUES ('não subiu')")
            db.version = 7
        }

        val abertura = abrir()

        val backup = abertura.pastaDeBackup
        assertNotNull(backup)
        assertEquals("softspend-backup-20261207-042945", backup!!.name)
        assertEquals(pastaDeBackups, backup.parentFile)
        // O antigo está no backup, inteiro.
        SQLiteDatabase.openDatabase(File(backup, BancoLocal.NOME_ARQUIVO).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(7, db.version)
            db.rawQuery("SELECT texto FROM pendente", emptyArray<String>()).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("não subiu", c.getString(0))
            }
        }
        // E o novo é um banco vazio na versão atual.
        assertFalse(abertura.semEspacoNoDisco)
        assertEquals(SoftSpendDatabase.VERSAO, abertura.banco.openHelper.writableDatabase.version)
        assertEquals(emptyList<CicloSoftex>(), abertura.banco.cicloDao().listar("u1"))
    }

    /** Arquivo corrompido não é apagado pelo Android (o `onCorruption` padrão apagaria): vai com os mesmos bytes para a quarentena. */
    @Test fun arquivoCorrompidoVaiParaQuarentenaSemApagar() {
        val lixo = ByteArray(8192) { (it % 251).toByte() }
        arquivo.parentFile!!.mkdirs()
        arquivo.writeBytes(lixo)

        val abertura = abrir()

        val backup = abertura.pastaDeBackup!!
        assertArrayEquals(lixo, File(backup, BancoLocal.NOME_ARQUIVO).readBytes())
        assertFalse(abertura.semEspacoNoDisco)
        assertEquals(SoftSpendDatabase.VERSAO, abertura.banco.openHelper.writableDatabase.version)
    }

    /** Erro qualquer: `softspend.db`, `-wal` e `-shm` vão juntos para a pasta com carimbo UTC; nada é apagado. */
    @Test fun erroQualquerMoveOsTresArquivosParaAQuarentena() {
        val conteudos = escreverArquivosDoBanco()
        var tentativas = 0

        val abertura = abrir(
            abrirNoArquivo = {
                tentativas += 1
                if (tentativas == 1) throw RuntimeException("qualquer")
                BancoLocal.construir(contexto)
            },
        )

        val backup = abertura.pastaDeBackup!!
        assertEquals("softspend-backup-20261207-042945", backup.name)
        assertEquals(
            conteudos,
            conteudos.keys.associateWith { File(backup, it).readText() },
        )
        assertEquals(2, tentativas)
    }

    /** Se nem o banco novo abre, falha com erro claro (o `fatalError` do iOS), sem apagar nada. */
    @Test fun quarentenaQueNaoResolveFalhaComErroClaro() {
        val conteudos = escreverArquivosDoBanco()

        try {
            abrir(abrirNoArquivo = { throw RuntimeException("sempre") })
            fail("devia falhar")
        } catch (e: IllegalStateException) {
            assertEquals("Não foi possível criar o banco local", e.message)
        }
        val backup = File(pastaDeBackups, "softspend-backup-20261207-042945")
        assertEquals(conteudos, conteudos.keys.associateWith { File(backup, it).readText() })
    }

    /** A quarentena poda: com 6 backups velhos, depois de mais um ficam só os 5 mais novos (o novo entre eles). */
    @Test fun quarentenaPodaDepoisDeMover() {
        val velhos = (1..6).map { criarBackup("softspend-backup-2026110$it-000000") }
        escreverArquivosDoBanco()

        val abertura = abrir(
            abrirNoArquivo = {
                if (arquivo.exists()) throw RuntimeException("qualquer")
                BancoLocal.construir(contexto)
            },
        )

        assertEquals(
            velhos.drop(2).map { it.name } + abertura.pastaDeBackup!!.name,
            backups(),
        )
    }

    /**
     * Banco ocupado com o arquivo lá: as duas primeiras aberturas separadas
     * abrem só em memória sem tocar arquivo nenhum e o contador soma; na 3ª
     * o banco vai para a quarentena, como hoje, e o novo abre — o que zera o contador.
     */
    @Test fun passageiroAbreEmMemoriaDuasVezesEQuarentenaNaTerceira() = runTest {
        val conteudos = escreverArquivosDoBanco()
        val contadorEmCadaTentativa = mutableListOf<Int>()
        var instante = agora.minusSeconds(62)
        val relogio = { instante }
        val ocupado: () -> SoftSpendDatabase = {
            contadorEmCadaTentativa += contador.ler()
            if (arquivo.exists()) throw SQLiteDatabaseLockedException("database is locked")
            BancoLocal.construir(contexto)
        }

        for (vez in 1..2) {
            val abertura = abrir(abrirNoArquivo = ocupado, agora = relogio)

            assertTrue(abertura.aberturaPassageira)
            assertTrue(abertura.soEmMemoria)
            assertFalse(abertura.semEspacoNoDisco)
            assertNull(abertura.pastaDeBackup)
            assertEquals(vez, contador.ler())
            assertEquals(vez, preferencias().getInt(BancoLocal.CHAVE_PASSAGEIRAS_SEGUIDAS, -1))
            // Nenhum arquivo movido, apagado ou escrito.
            assertEquals(conteudos, lerArquivosDoBanco())
            assertEquals(emptyList<String>(), backups())
            // O banco em memória responde (vazio).
            assertEquals(emptyList<CicloSoftex>(), abertura.banco.cicloDao().listar("u1"))
            instante = instante.plusSeconds(31)
        }

        val terceira = abrir(abrirNoArquivo = ocupado, agora = relogio)

        // A 3ª tentou o arquivo com o contador em 2, somou para 3 e foi para a
        // quarentena; a abertura do banco novo ainda viu o 3, e o sucesso zerou.
        assertEquals(listOf(0, 1, 2, 3), contadorEmCadaTentativa)
        assertFalse(terceira.aberturaPassageira)
        assertFalse(terceira.soEmMemoria)
        val backup = terceira.pastaDeBackup!!
        assertEquals("softspend-backup-20261207-042945", backup.name)
        assertEquals(conteudos, conteudos.keys.associateWith { File(backup, it).readText() })
        assertEquals(0, contador.ler())
        assertFalse(preferencias().contains(BancoLocal.CHAVE_PASSAGEIRAS_SEGUIDAS))
        assertFalse(preferencias().contains(BancoLocal.CHAVE_ULTIMA_PASSAGEIRA_MS))
    }

    /** App e atalho/widget abrindo juntos são o mesmo episódio: a segunda abertura em menos de 30 s não soma. */
    @Test fun passageirasEmMenosDe30sContamComoUmaSo() {
        val conteudos = escreverArquivosDoBanco()
        var instante = agora
        val relogio = { instante }
        val ocupado: () -> SoftSpendDatabase = { throw SQLiteDatabaseLockedException("database is locked") }

        val primeira = abrir(abrirNoArquivo = ocupado, agora = relogio)
        instante = instante.plusSeconds(1)
        val segunda = abrir(abrirNoArquivo = ocupado, agora = relogio)
        instante = agora.plusSeconds(29)
        val terceira = abrir(abrirNoArquivo = ocupado, agora = relogio)

        assertTrue(primeira.aberturaPassageira)
        assertTrue(segunda.aberturaPassageira)
        assertTrue(terceira.aberturaPassageira)
        assertEquals(1, contador.ler())
        assertEquals(agora.toEpochMilli(), preferencias().getLong(BancoLocal.CHAVE_ULTIMA_PASSAGEIRA_MS, -1))
        assertEquals(conteudos, lerArquivosDoBanco())
        assertEquals(emptyList<String>(), backups())

        // Passados 30 s da que contou, já é outra abertura: volta a somar e guarda o horário novo.
        instante = agora.plusSeconds(30)
        val depoisDaJanela = abrir(abrirNoArquivo = ocupado, agora = relogio)
        assertTrue(depoisDaJanela.aberturaPassageira)
        assertEquals(2, contador.ler())
        assertEquals(
            agora.plusSeconds(30).toEpochMilli(),
            preferencias().getLong(BancoLocal.CHAVE_ULTIMA_PASSAGEIRA_MS, -1),
        )
        assertEquals(emptyList<String>(), backups())
    }

    /** Se a 3ª quarentena não resolve, o contador fica em 3 e o erro é o de sempre. */
    @Test fun terceiraPassageiraQueNaoResolveDeixaOContadorEm3() {
        escreverArquivosDoBanco()
        contador.registrar(agora.minusSeconds(62))
        contador.registrar(agora.minusSeconds(31))

        try {
            abrir(abrirNoArquivo = { throw SQLiteDatabaseLockedException("database is locked") })
            fail("devia falhar")
        } catch (e: IllegalStateException) {
            assertEquals("Não foi possível criar o banco local", e.message)
        }
        assertEquals(3, contador.ler())
        assertEquals(listOf("softspend-backup-20261207-042945"), backups())
    }

    /** Uma abertura boa zera o contador: a próxima passageira volta a contar do 1 e não vai para a quarentena. */
    @Test fun aberturaBoaZeraOContador() {
        val conteudos = escreverArquivosDoBanco()
        val ocupado: () -> SoftSpendDatabase = { throw SQLiteAccessPermException("attempt to write a readonly database") }
        var instante = agora
        val relogio = { instante }
        abrir(abrirNoArquivo = ocupado, agora = relogio)
        instante = instante.plusSeconds(31)
        abrir(abrirNoArquivo = ocupado, agora = relogio)
        assertEquals(2, contador.ler())

        abrir(abrirNoArquivo = { BancoLocal.construirEmMemoria(contexto) })
        assertEquals(0, contador.ler())
        assertFalse(preferencias().contains(BancoLocal.CHAVE_PASSAGEIRAS_SEGUIDAS))
        assertFalse(preferencias().contains(BancoLocal.CHAVE_ULTIMA_PASSAGEIRA_MS))

        val depois = abrir(abrirNoArquivo = ocupado)
        assertTrue(depois.aberturaPassageira)
        assertEquals(1, contador.ler())
        assertEquals(conteudos, lerArquivosDoBanco())
        assertEquals(emptyList<String>(), backups())
    }

    /** Relógio para trás não segura a contagem para sempre: conta como outra abertura. */
    @Test fun relogioParaTrasContaComoOutraAbertura() {
        assertEquals(1, contador.registrar(agora))
        assertEquals(2, contador.registrar(agora.minusSeconds(1)))
    }

    /** Como causa (um `ErrnoException` por baixo) vale o mesmo: só em memória, nada movido. */
    @Test fun passageiroComoCausaAbreEmMemoria() {
        val conteudos = escreverArquivosDoBanco()

        val abertura = abrir(
            abrirNoArquivo = {
                throw IllegalStateException("falha ao abrir", IOException("open", ErrnoException("open", OsConstants.EAGAIN)))
            },
        )

        assertTrue(abertura.aberturaPassageira)
        assertEquals(1, contador.ler())
        assertEquals(conteudos, lerArquivosDoBanco())
        assertEquals(emptyList<String>(), backups())
    }

    /** Sem arquivo, o "ocupado" não é passageiro: segue o caminho de sempre e o contador não soma. */
    @Test fun passageiroSemArquivoNaoContaNemAbreEmMemoria() {
        var tentativas = 0

        val abertura = abrir(
            abrirNoArquivo = {
                tentativas += 1
                if (tentativas == 1) throw SQLiteCantOpenDatabaseException("unable to open database file")
                BancoLocal.construir(contexto)
            },
        )

        assertFalse(abertura.aberturaPassageira)
        assertFalse(abertura.soEmMemoria)
        assertNull(abertura.pastaDeBackup)
        assertEquals(2, tentativas)
        assertEquals(0, contador.ler())
    }

    /** A falta de espaço segue igual: não soma no contador das passageiras. */
    @Test fun faltaDeEspacoNaoMexeNoContador() {
        escreverArquivosDoBanco()
        contador.registrar(agora.minusSeconds(31))

        val abertura = abrir(abrirNoArquivo = { throw SQLiteFullException("database or disk is full") })

        assertTrue(abertura.semEspacoNoDisco)
        assertFalse(abertura.aberturaPassageira)
        assertEquals(1, contador.ler())
    }

    // MARK: - Nome e poda das pastas (`QuarentenaArquivoTests`)

    /** Mesmo carimbo: o segundo destino ganha o sufixo de 8 caracteres e não colide com o primeiro. */
    @Test fun mesmoCarimboGeraDoisNomesDiferentes() {
        val primeiro = BancoLocal.destinoQuarentena(pastaDeBackups, agora)
        assertTrue(primeiro.mkdirs())

        val segundo = BancoLocal.destinoQuarentena(pastaDeBackups, agora)

        assertNotEquals(primeiro, segundo)
        assertEquals("softspend-backup-20261207-042945", primeiro.name)
        assertTrue(segundo.name.startsWith("softspend-backup-20261207-042945-"))
        assertEquals("softspend-backup-20261207-042945-".length + 8, segundo.name.length)
    }

    /** A poda deixa só as 5 pastas mais novas (o carimbo ordena pelo nome) e não toca o resto de `filesDir`. */
    @Test fun podaMantemSoOsCincoMaisNovos() {
        val pastas = (0..6).map { criarBackup("softspend-backup-2026112$it-000000") }
        File(pastaDeBackups, "outro.json").writeText("outro")
        File(pastaDeBackups, "outra-pasta").mkdirs()

        BancoLocal.podar(pastaDeBackups)

        assertEquals(pastas.takeLast(BancoLocal.MAXIMO_BACKUPS).map { it.name }, backups())
        assertTrue(File(pastaDeBackups, "outro.json").exists())
        assertTrue(File(pastaDeBackups, "outra-pasta").isDirectory)
    }

    /** Até 5 pastas a poda não apaga nada; pasta inexistente também não lança. */
    @Test fun podaSemExcessoNaoApagaNada() {
        (0..2).forEach { criarBackup("softspend-backup-2026112$it-000000") }

        BancoLocal.podar(pastaDeBackups)

        assertEquals(3, backups().size)
        BancoLocal.podar(File(pastaDeBackups, "inexistente"))
    }

    /**
     * O carimbo é fixo em UTC, não no fuso do aparelho: 2026-07-21 01:30 UTC
     * dá "20260721-013000"; em São Paulo o mesmo instante sairia
     * "20260720-223000", um nome que ordena antes de um instante anterior.
     */
    @Test fun carimboEhUtcIndependenteDoFusoDoAparelho() {
        assertEquals(ZoneOffset.UTC, BancoLocal.carimbo.zone)

        val instante = Instant.ofEpochSecond(1_784_597_400) // 2026-07-21 01:30 UTC
        assertEquals("20260721-013000", BancoLocal.carimbo.format(instante))
        assertEquals(
            "20260720-223000",
            BancoLocal.carimbo.withZone(ZoneId.of("America/Sao_Paulo")).format(instante),
        )
    }

    /** Datas crescentes geram carimbos em ordem alfabética crescente — é o que faz a poda guardar os mais novos. */
    @Test fun carimbosDeDatasCrescentesOrdenamPeloNome() {
        val base = Instant.ofEpochSecond(1_784_597_400)
        val carimbos = (0L until 5L)
            .map { base.plusSeconds(it * 90_000) } // 25 h, cruza dias
            .map { BancoLocal.carimbo.format(it) }

        assertEquals(5, carimbos.toSet().size)
        assertEquals(carimbos.sorted(), carimbos)
    }

    // MARK: - Ajudantes

    private fun abrir(
        abrirNoArquivo: () -> SoftSpendDatabase = { BancoLocal.construir(contexto) },
        agora: () -> Instant = { this.agora },
    ): BancoLocal.Abertura =
        BancoLocal.abrir(
            arquivo = arquivo,
            pastaDeBackups = pastaDeBackups,
            agora = agora,
            abrirNoArquivo = abrirNoArquivo,
            abrirEmMemoria = { BancoLocal.construirEmMemoria(contexto) },
            contador = contador,
        ).also { abertos += it.banco }

    private fun acao(erro: Throwable, arquivoExiste: Boolean = false): BancoLocal.AcaoFalhaAbertura =
        BancoLocal.acaoAposFalhaDeAbertura(erro, arquivoExiste)

    private fun preferencias() = contexto.getSharedPreferences(BancoLocal.ARQUIVO_PREFERENCIAS, Context.MODE_PRIVATE)

    /** Os três arquivos do banco com um conteúdo conhecido; devolve nome → conteúdo. */
    private fun escreverArquivosDoBanco(): Map<String, String> {
        arquivo.parentFile!!.mkdirs()
        val conteudos = listOf("", "-wal", "-shm").associate { sufixo ->
            val nome = BancoLocal.NOME_ARQUIVO + sufixo
            nome to "conteúdo de $nome ${UUID.randomUUID()}"
        }
        conteudos.forEach { (nome, texto) -> File(arquivo.parentFile, nome).writeText(texto) }
        return conteudos
    }

    private fun lerArquivosDoBanco(): Map<String, String> =
        listOf("", "-wal", "-shm").associate { sufixo ->
            val nome = BancoLocal.NOME_ARQUIVO + sufixo
            nome to File(arquivo.parentFile, nome).readText()
        }

    private fun criarBackup(nome: String): File =
        File(pastaDeBackups, nome).also {
            it.mkdirs()
            File(it, BancoLocal.NOME_ARQUIVO).writeText("backup $nome")
        }

    private fun backups(): List<String> =
        pastaDeBackups.listFiles { f -> f.isDirectory && f.name.startsWith(BancoLocal.PREFIXO_BACKUP) }
            .orEmpty()
            .map { it.name }
            .sorted()
}
