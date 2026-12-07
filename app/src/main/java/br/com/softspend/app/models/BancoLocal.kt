package br.com.softspend.app.models

import android.content.Context
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * O banco único do app, o `BancoLocal.swift` do iOS (docs/sync-android.md §2.7).
 *
 * - Abre **uma vez só** ([abertura]) e um erro de abertura nunca apaga dado.
 * - **Falta de espaço** ([acaoAposFalhaDeAbertura]): nenhum arquivo é tocado,
 *   o banco abre **só em memória** ([Abertura.semEspacoNoDisco]) e o app avisa
 *   [AVISO_SEM_ESPACO]. Em memória nada é gravado ([Abertura.gravar] recusa):
 *   ao liberar espaço e reabrir, o banco de verdade volta intacto, inclusive o
 *   que ainda não subiu.
 * - **Qualquer outro erro** (migração impossível, corrupção): `softspend.db`,
 *   `-wal` e `-shm` vão para `filesDir/softspend-backup-<yyyyMMdd-HHmmss UTC>/`
 *   (nunca apaga) e um banco novo é criado. O que já estava sincronizado volta
 *   do servidor; o que estava pendente fica só no backup (como no iOS).
 *   Ficam as [MAXIMO_BACKUPS] pastas de backup mais novas.
 */
object BancoLocal {
    const val NOME_ARQUIVO = "softspend.db"
    const val PREFIXO_BACKUP = "softspend-backup-"
    const val MAXIMO_BACKUPS = 5

    /** O `avisoSemEspaco` do iOS, com "celular" no lugar de "iPhone". */
    const val AVISO_SEM_ESPACO = "Sem espaço no celular; libere espaço e abra de novo"

    private const val TAG = "BancoLocal"

    /**
     * Carimbo das pastas de backup, fixo em UTC: a poda ordena pelo nome, e
     * no fuso do aparelho a ordem quebraria quando o usuário muda de fuso (a
     * cópia mais nova podia parecer velha e ser apagada).
     */
    val carimbo: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    /** O resultado da abertura. */
    class Abertura internal constructor(
        val banco: SoftSpendDatabase,
        /** `true` quando o banco de verdade não abriu por falta de espaço e este é só em memória. */
        val semEspacoNoDisco: Boolean,
        /** A pasta para onde o banco antigo foi movido, se esta abertura fez quarentena. */
        val pastaDeBackup: File?,
    ) {
        /**
         * Toda escrita do app passa por aqui: recusa com [SemEspacoNoDisco]
         * **antes** de gravar quando o banco é só em memória (gravar ali
         * perderia o dado ao fechar o app e o "salvo" enganaria a pessoa) e
         * roda o [bloco] numa transação.
         */
        suspend fun <T> gravar(bloco: suspend (SoftSpendDatabase) -> T): T {
            if (semEspacoNoDisco) throw SemEspacoNoDisco()
            return banco.withTransaction { bloco(banco) }
        }
    }

    /** Escrita recusada porque o banco está só em memória (sem espaço no celular). */
    class SemEspacoNoDisco : IllegalStateException(AVISO_SEM_ESPACO)

    /** O que fazer quando o banco não abre (o `AcaoFalhaAbertura` do iOS). */
    enum class AcaoFalhaAbertura {
        /** Falta de espaço: não mexe em arquivo nenhum; abre só em memória. */
        EM_MEMORIA_SEM_ESPACO,

        /** Outro erro: o banco vai para a quarentena e um novo é criado. */
        QUARENTENA,
    }

    @Volatile private var aberto: Abertura? = null

    /** O banco do app, aberto na primeira chamada (fora da thread principal: abrir lê e grava disco). */
    fun abertura(contexto: Context): Abertura =
        aberto ?: synchronized(this) {
            aberto ?: abrirNoAparelho(contexto.applicationContext).also { aberto = it }
        }

    /** Só para testes: fecha e esquece o banco aberto, para a próxima [abertura] abrir de novo. */
    @VisibleForTesting
    internal fun esquecerParaTestes() = synchronized(this) {
        aberto?.banco?.close()
        aberto = null
    }

    /**
     * Falta de espaço é `SQLiteFullException` (`SQLITE_FULL`), um
     * `SQLiteDiskIOException` que fala em `SQLITE_FULL`, ou `ENOSPC` (a
     * mesma coisa um andar abaixo) — em qualquer ponto da cadeia de `cause`.
     * Todo o resto vai para a quarentena.
     */
    fun acaoAposFalhaDeAbertura(erro: Throwable): AcaoFalhaAbertura =
        if (cadeia(erro).any(::ehFaltaDeEspaco)) AcaoFalhaAbertura.EM_MEMORIA_SEM_ESPACO else AcaoFalhaAbertura.QUARENTENA

    private fun ehFaltaDeEspaco(erro: Throwable): Boolean = when (erro) {
        is SQLiteFullException -> true
        is ErrnoException -> erro.errno == OsConstants.ENOSPC
        is SQLiteDiskIOException -> erro.message.orEmpty().contains("SQLITE_FULL")
        // O `IOException` do libcore costuma vir como "write failed: ENOSPC (...)".
        else -> erro.message.orEmpty().contains("ENOSPC")
    }

    /** O erro e as causas dele, sem repetir (uma causa circular não trava). */
    private fun cadeia(erro: Throwable): List<Throwable> {
        val vistos = mutableListOf<Throwable>()
        var atual: Throwable? = erro
        while (true) {
            val e = atual ?: break
            if (vistos.any { it === e }) break
            vistos += e
            atual = e.cause
        }
        return vistos
    }

    private fun abrirNoAparelho(contexto: Context): Abertura = abrir(
        arquivo = contexto.getDatabasePath(NOME_ARQUIVO),
        pastaDeBackups = contexto.filesDir,
        agora = Instant::now,
        abrirNoArquivo = { construir(contexto) },
        abrirEmMemoria = { construirEmMemoria(contexto) },
    )

    /**
     * Abre o banco (que mora em [arquivo]) e decide o que fazer se não abrir.
     * As funções de abrir entram por parâmetro para o teste simular a falta
     * de espaço.
     */
    internal fun abrir(
        arquivo: File,
        pastaDeBackups: File,
        agora: () -> Instant,
        abrirNoArquivo: () -> SoftSpendDatabase,
        abrirEmMemoria: () -> SoftSpendDatabase,
    ): Abertura {
        val erro = try {
            return Abertura(abrirNoArquivo(), semEspacoNoDisco = false, pastaDeBackup = null)
        } catch (e: Exception) {
            e
        }
        Log.e(TAG, "Falha ao abrir o banco local em ${arquivo.path}: ${erro::class.java.name}", erro)

        if (acaoAposFalhaDeAbertura(erro) == AcaoFalhaAbertura.EM_MEMORIA_SEM_ESPACO) {
            Log.w(TAG, "Sem espaço no celular: ${arquivo.path} intocado, banco abre só em memória.")
            val banco = try {
                abrirEmMemoria()
            } catch (e: Exception) {
                throw IllegalStateException("Não foi possível criar o banco local em memória", e)
            }
            return Abertura(banco, semEspacoNoDisco = true, pastaDeBackup = null)
        }

        val backup = moverParaQuarentena(arquivo, pastaDeBackups, agora())
        if (backup != null) {
            Log.w(TAG, "Banco antigo em quarentena (backup) em ${backup.path}. Criando banco novo.")
            podar(pastaDeBackups)
        }
        val banco = try {
            abrirNoArquivo()
        } catch (e: Exception) {
            throw IllegalStateException("Não foi possível criar o banco local", e)
        }
        return Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = backup)
    }

    /**
     * O banco [nome] da pasta de bancos do app, já aberto (o Room abre
     * preguiçoso; abrir aqui faz o erro aparecer na abertura, onde ele é
     * tratado, e não na primeira consulta). Nunca `fallbackToDestructiveMigration`.
     */
    internal fun construir(contexto: Context, nome: String = NOME_ARQUIVO): SoftSpendDatabase =
        Room.databaseBuilder(contexto, SoftSpendDatabase::class.java, nome)
            .addMigrations(*SoftSpendDatabase.MIGRACOES)
            .openHelperFactory(FabricaQueNaoApaga())
            .build()
            .also(::forcarAbertura)

    internal fun construirEmMemoria(contexto: Context): SoftSpendDatabase =
        Room.inMemoryDatabaseBuilder(contexto, SoftSpendDatabase::class.java)
            .build()
            .also(::forcarAbertura)

    private fun forcarAbertura(banco: SoftSpendDatabase) {
        try {
            banco.openHelper.writableDatabase
        } catch (e: Exception) {
            // Fecha antes da quarentena: arquivo aberto não se move em todo sistema.
            runCatching { banco.close() }
            throw e
        }
    }

    /**
     * Destino da quarentena: `softspend-backup-<carimbo UTC>`; se o nome já
     * existe (duas quarentenas no mesmo segundo), ganha 8 caracteres de um UUID.
     */
    fun destinoQuarentena(pastaDeBackups: File, agora: Instant): File {
        val base = File(pastaDeBackups, PREFIXO_BACKUP + carimbo.format(agora))
        if (!base.exists()) return base
        return File(pastaDeBackups, "${base.name}-${UUID.randomUUID().toString().take(8)}")
    }

    /**
     * Move o banco, o `-wal` e o `-shm` (e um `-journal` que sobrar) para uma
     * pasta de backup. Nunca apaga. Devolve a pasta se moveu ao menos um arquivo.
     */
    internal fun moverParaQuarentena(arquivo: File, pastaDeBackups: File, agora: Instant): File? {
        val arquivos = listOf("", "-wal", "-shm", "-journal")
            .map { File(arquivo.parentFile, arquivo.name + it) }
            .filter { it.exists() }
        if (arquivos.isEmpty()) {
            Log.w(TAG, "Nenhum arquivo do banco para pôr em quarentena em ${arquivo.path}.")
            return null
        }

        val destino = destinoQuarentena(pastaDeBackups, agora)
        if (!destino.mkdirs()) {
            Log.e(TAG, "Não conseguiu criar a pasta de backup ${destino.path}.")
            return null
        }

        var moveuAlgum = false
        for (origem in arquivos) {
            try {
                Files.move(origem.toPath(), File(destino, origem.name).toPath())
                moveuAlgum = true
            } catch (e: Exception) {
                Log.e(TAG, "Não conseguiu mover ${origem.name} para o backup: ${e::class.java.name}")
            }
        }
        if (!moveuAlgum) destino.delete()
        return destino.takeIf { moveuAlgum }
    }

    /**
     * Apaga as pastas de backup além das [MAXIMO_BACKUPS] mais novas (o
     * carimbo no nome ordena da mais velha para a mais nova) e não toca o
     * resto da pasta. Falha na poda não derruba a abertura: o pior caso é
     * sobrar backup velho.
     */
    fun podar(pastaDeBackups: File) {
        val backups = pastaDeBackups.listFiles { f -> f.isDirectory && f.name.startsWith(PREFIXO_BACKUP) }
            ?: return
        backups.sortedBy { it.name }.dropLast(MAXIMO_BACKUPS).forEach { pasta ->
            if (!pasta.deleteRecursively()) Log.w(TAG, "Não conseguiu apagar o backup velho ${pasta.name}.")
        }
    }

    /**
     * Fábrica do SQLite que **não apaga** o arquivo quando ele parece
     * corrompido. O padrão do Android (`onCorruption`) apaga o banco e cria um
     * vazio — o que estava pendente sumiria sem quarentena. Aqui a corrupção
     * só sai no log e o erro sobe para o [abrir] mandar o arquivo para o backup.
     */
    private class FabricaQueNaoApaga(
        private val base: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            base.create(
                SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                    .name(configuration.name)
                    .callback(CallbackQueNaoApaga(configuration.callback))
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(false)
                    .build(),
            )
    }

    private class CallbackQueNaoApaga(
        private val original: SupportSQLiteOpenHelper.Callback,
    ) : SupportSQLiteOpenHelper.Callback(original.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) = original.onConfigure(db)
        override fun onCreate(db: SupportSQLiteDatabase) = original.onCreate(db)
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            original.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            original.onDowngrade(db, oldVersion, newVersion)
        override fun onOpen(db: SupportSQLiteDatabase) = original.onOpen(db)
        override fun onCorruption(db: SupportSQLiteDatabase) {
            Log.e(TAG, "Banco local parece corrompido: arquivo mantido para a quarentena.")
        }
    }
}
