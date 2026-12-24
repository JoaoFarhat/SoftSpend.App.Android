package br.com.softspend.app.models

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.room.Room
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
 * - **Falta de espaço** ([acaoAposFalhaDeAbertura]): nenhum arquivo é tocado e
 *   o banco abre **só em memória** ([Abertura.semEspacoNoDisco]). Ao liberar
 *   espaço e reabrir, o banco de verdade volta intacto, inclusive o que ainda
 *   não subiu.
 * - **Erro passageiro** (banco ocupado ou sem permissão por um instante, com o
 *   arquivo existindo): também não move nada e abre só em memória
 *   ([Abertura.aberturaPassageira]). O [ContadorDePassageiras] conta as
 *   aberturas assim seguidas, sem contar de novo as a menos de 30 segundos
 *   uma da outra; na [MAXIMO_PASSAGEIRAS_SEGUIDAS]ª, quarentena
 *   como nos outros erros. Uma abertura boa zera a conta.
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

    /** Na 3ª abertura passageira seguida o banco vai para a quarentena (já não é "um instante"). */
    const val MAXIMO_PASSAGEIRAS_SEGUIDAS = 3

    /** Aberturas passageiras a menos disto uma da outra são o mesmo episódio e contam uma vez. */
    const val JANELA_MESMA_ABERTURA_MS = 30_000L

    /** Arquivo de `SharedPreferences` do contador de aberturas passageiras. */
    const val ARQUIVO_PREFERENCIAS = "banco_local"
    const val CHAVE_PASSAGEIRAS_SEGUIDAS = "aberturas_passageiras_seguidas"
    const val CHAVE_ULTIMA_PASSAGEIRA_MS = "ultima_abertura_passageira_ms"

    private const val TAG = "BancoLocal"
    private const val SEM_ULTIMA_PASSAGEIRA = -1L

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
        /**
         * `true` quando o banco de verdade não abriu por um erro passageiro
         * (ocupado, sem permissão) e este é só em memória; o arquivo ficou intocado.
         */
        val aberturaPassageira: Boolean = false,
    ) {
        /** Banco só em memória (falta de espaço ou erro passageiro): o que gravar some ao fechar o app. */
        val soEmMemoria: Boolean get() = semEspacoNoDisco || aberturaPassageira
    }

    /**
     * Quantas aberturas passageiras seguidas já houve, nas `SharedPreferences`
     * ([CHAVE_PASSAGEIRAS_SEGUIDAS]): cada abertura é um processo novo. A
     * última que contou guarda o horário ([CHAVE_ULTIMA_PASSAGEIRA_MS]): app
     * e atalho/widget abrindo juntos não viram duas falhas.
     */
    class ContadorDePassageiras(private val preferencias: SharedPreferences) {
        constructor(contexto: Context) :
            this(contexto.getSharedPreferences(ARQUIVO_PREFERENCIAS, Context.MODE_PRIVATE))

        fun ler(): Int = preferencias.getInt(CHAVE_PASSAGEIRAS_SEGUIDAS, 0)

        /**
         * Conta esta abertura passageira e devolve quantas seguidas há. A
         * menos de [JANELA_MESMA_ABERTURA_MS] ms da última que contou é o
         * mesmo episódio: não soma nem move o horário (ele continua na última
         * que contou). Relógio para trás conta de novo, para uma data trocada
         * não segurar a contagem para sempre.
         */
        fun registrar(agora: Instant): Int {
            val agoraMs = agora.toEpochMilli()
            val ultimaMs = preferencias.getLong(CHAVE_ULTIMA_PASSAGEIRA_MS, SEM_ULTIMA_PASSAGEIRA)
            val seguidas = ler()
            val dentroDaMesma = seguidas > 0 &&
                ultimaMs != SEM_ULTIMA_PASSAGEIRA &&
                agoraMs >= ultimaMs &&
                agoraMs - ultimaMs < JANELA_MESMA_ABERTURA_MS
            if (dentroDaMesma) return seguidas
            return (seguidas + 1).also { gravar(it, agoraMs) }
        }

        /** `commit`: a próxima abertura pode ser outro processo logo depois. */
        private fun gravar(valor: Int, agoraMs: Long) {
            preferencias.edit()
                .putInt(CHAVE_PASSAGEIRAS_SEGUIDAS, valor)
                .putLong(CHAVE_ULTIMA_PASSAGEIRA_MS, agoraMs)
                .commit()
        }

        /** Nunca lança: falhar aqui não pode derrubar uma abertura que deu certo (no pior caso a conta sobra). */
        fun zerar() {
            runCatching {
                if (preferencias.contains(CHAVE_PASSAGEIRAS_SEGUIDAS) || preferencias.contains(CHAVE_ULTIMA_PASSAGEIRA_MS)) {
                    preferencias.edit()
                        .remove(CHAVE_PASSAGEIRAS_SEGUIDAS)
                        .remove(CHAVE_ULTIMA_PASSAGEIRA_MS)
                        .commit()
                }
            }
        }
    }

    /** O que fazer quando o banco não abre (o `AcaoFalhaAbertura` do iOS). */
    enum class AcaoFalhaAbertura {
        /** Falta de espaço: não mexe em arquivo nenhum; abre só em memória. */
        EM_MEMORIA_SEM_ESPACO,

        /** Banco ocupado ou sem permissão por um instante: não mexe em arquivo nenhum; abre só em memória. */
        EM_MEMORIA_PASSAGEIRO,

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
     *
     * Erro passageiro ([ehPassageiro]), também em qualquer ponto da cadeia,
     * só conta quando [arquivoExiste]: sem arquivo não há dado a proteger.
     * A falta de espaço vence o passageiro. Todo o resto vai para a quarentena.
     */
    fun acaoAposFalhaDeAbertura(erro: Throwable, arquivoExiste: Boolean): AcaoFalhaAbertura {
        val causas = cadeia(erro)
        return when {
            causas.any(::ehFaltaDeEspaco) -> AcaoFalhaAbertura.EM_MEMORIA_SEM_ESPACO
            arquivoExiste && causas.any(::ehPassageiro) -> AcaoFalhaAbertura.EM_MEMORIA_PASSAGEIRO
            else -> AcaoFalhaAbertura.QUARENTENA
        }
    }

    /**
     * Banco ocupado, sem permissão ou que não abriu (com o arquivo lá), e os
     * mesmos casos um andar abaixo: `EACCES`, `EPERM` e `EAGAIN`.
     */
    private fun ehPassageiro(erro: Throwable): Boolean = when (erro) {
        is SQLiteDatabaseLockedException, is SQLiteAccessPermException, is SQLiteCantOpenDatabaseException -> true
        is ErrnoException ->
            erro.errno == OsConstants.EACCES || erro.errno == OsConstants.EPERM || erro.errno == OsConstants.EAGAIN
        else -> false
    }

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
        contador = ContadorDePassageiras(contexto),
    )

    /**
     * Abre o banco (que mora em [arquivo]) e decide o que fazer se não abrir.
     * As funções de abrir entram por parâmetro para o teste simular a falta
     * de espaço e o erro passageiro.
     */
    internal fun abrir(
        arquivo: File,
        pastaDeBackups: File,
        agora: () -> Instant,
        abrirNoArquivo: () -> SoftSpendDatabase,
        abrirEmMemoria: () -> SoftSpendDatabase,
        contador: ContadorDePassageiras,
    ): Abertura {
        val erro = try {
            val banco = abrirNoArquivo()
            contador.zerar()
            return Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = null)
        } catch (e: Exception) {
            e
        }
        val instanteDaFalha = agora()
        Log.e(TAG, "Falha ao abrir o banco local em ${arquivo.path}: ${erro::class.java.name}", erro)

        when (acaoAposFalhaDeAbertura(erro, arquivoExiste = arquivo.exists())) {
            AcaoFalhaAbertura.EM_MEMORIA_SEM_ESPACO -> {
                Log.w(TAG, "Sem espaço no celular: ${arquivo.path} intocado, banco abre só em memória.")
                return Abertura(emMemoria(abrirEmMemoria), semEspacoNoDisco = true, pastaDeBackup = null)
            }
            AcaoFalhaAbertura.EM_MEMORIA_PASSAGEIRO -> {
                val seguidas = contador.registrar(instanteDaFalha)
                if (seguidas < MAXIMO_PASSAGEIRAS_SEGUIDAS) {
                    Log.w(TAG, "Erro passageiro nº $seguidas seguido: ${arquivo.path} intocado, banco abre só em memória.")
                    return Abertura(
                        emMemoria(abrirEmMemoria),
                        semEspacoNoDisco = false,
                        pastaDeBackup = null,
                        aberturaPassageira = true,
                    )
                }
                Log.w(TAG, "Erro passageiro $seguidas vezes seguidas: o banco vai para a quarentena.")
            }
            AcaoFalhaAbertura.QUARENTENA -> Unit
        }

        val backup = moverParaQuarentena(arquivo, pastaDeBackups, instanteDaFalha)
        if (backup != null) {
            Log.w(TAG, "Banco antigo em quarentena (backup) em ${backup.path}. Criando banco novo.")
            podar(pastaDeBackups)
        }
        val banco = try {
            abrirNoArquivo()
        } catch (e: Exception) {
            throw IllegalStateException("Não foi possível criar o banco local", e)
        }
        contador.zerar()
        return Abertura(banco, semEspacoNoDisco = false, pastaDeBackup = backup)
    }

    private fun emMemoria(abrirEmMemoria: () -> SoftSpendDatabase): SoftSpendDatabase = try {
        abrirEmMemoria()
    } catch (e: Exception) {
        throw IllegalStateException("Não foi possível criar o banco local em memória", e)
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
