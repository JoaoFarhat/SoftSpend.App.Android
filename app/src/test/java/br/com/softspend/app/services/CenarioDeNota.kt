package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.network.FakeListasAPI
import java.io.File
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * A chave das notas em software (o AndroidKeyStore não existe no JVM), com os
 * defeitos que o Keystore de verdade pode ter: leitura passageira que falha
 * ([falhasDeLeitura]), chave que não volta ([inutilizavel]) e outra chamada
 * criando a chave no meio ([antesDeCriar]).
 */
internal class ArmazemDeChaveEmMemoria(chaveInicial: SecretKey? = null) : ArmazemDeChave {
    @Volatile var chave: SecretKey? = chaveInicial

    /** Quantas chaves este armazém criou de fato. */
    val adicionadas = AtomicInteger(0)

    /** Quantas vezes [buscar] foi chamado. */
    val buscas = AtomicInteger(0)

    /** As próximas N buscas falham com "Keystore ocupado". */
    @Volatile var falhasDeLeitura = 0

    /** A chave existe e não volta (`UnrecoverableKeyException`). */
    @Volatile var inutilizavel = false

    /** Roda no começo de [criar], fora da trava (o teste simula a corrida aqui). */
    @Volatile var antesDeCriar: (() -> Unit)? = null

    override fun buscar(): ResultadoBuscaChave {
        buscas.incrementAndGet()
        synchronized(this) {
            if (falhasDeLeitura > 0) {
                falhasDeLeitura--
                return ResultadoBuscaChave.Indisponivel(KeyStoreException("Keystore ocupado"))
            }
            if (inutilizavel) return ResultadoBuscaChave.Inutilizavel(UnrecoverableKeyException("não volta"))
            return chave?.let { ResultadoBuscaChave.Achou(it) } ?: ResultadoBuscaChave.NaoExiste
        }
    }

    override fun criar(): SecretKey {
        antesDeCriar?.invoke()
        synchronized(this) {
            chave?.let { return it }
            val nova = gerarChave()
            chave = nova
            adicionadas.incrementAndGet()
            return nova
        }
    }

    companion object {
        fun gerarChave(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

/**
 * Montagem dos testes da nota: o [CenarioDeSync] (banco em memória e
 * `FakeSyncApi`), as notas cifradas de verdade no `noBackupFilesDir` do
 * Robolectric com uma chave de software, o motor com o
 * [EnvioDeComprovanteDoAparelho] e o [RepositorioViagens] com as notas.
 */
internal class CenarioDeNota : AutoCloseable {
    val s = CenarioDeSync()
    val api = s.api
    val contexto: Context = ApplicationProvider.getApplicationContext()
    val armazem = ArmazemDeChaveEmMemoria()
    val crypto = ComprovanteCrypto(armazem, registrar = {})
    val raiz: File = contexto.noBackupFilesDir
    val notas = NotasCifradas(raiz, crypto, registrar = {})
    val engine = SyncEngine(s.banco, api, s.relogio, { s.usuario.id }, EnvioDeComprovanteDoAparelho(api, notas), sorteio = semSorteio, registrar = {})
    var conectado = true
    var semEspaco = false
    var envios = 0
    val listas = FakeListasAPI()

    /** O DAO real com os ganchos de cancelar e de falhar dentro da transação. */
    val gastoDao = GastoDaoContador(s.banco.gastoDao())
    val repo = RepositorioViagens(
        banco = s.banco,
        api = listas,
        usuarioAtual = { s.usuario.id },
        estaConectado = { conectado },
        semEspaco = { semEspaco },
        relogio = s.relogio,
        pedirEnvio = { envios++ },
        notas = notas,
        gastoDaoParaTeste = gastoDao,
    )

    override fun close() = s.close()

    suspend fun sync(forcar: Boolean = false): Int = engine.sync(s.userId, forcar)

    fun CoroutineScope.iniciarSync(forcar: Boolean = false): Deferred<Int> = async { sync(forcar) }

    /** Os arquivos `.enc` (e `.tmp`) da pasta de notas do usuário. */
    fun arquivosDeNota(userId: String = s.userId): List<File> = notas.pasta(userId).listFiles().orEmpty().toList()

    /** O gasto (único) do usuário, relido do banco. */
    suspend fun gasto(): GastosDia = s.gastos().single()

    /** Viagem, dia e gasto já no servidor (`synced`), sem nota. */
    suspend fun subirGastoSemNota(): GastosDia {
        s.criarViagemOffline()
        check(sync(forcar = true) == 0)
        api.limparChamadas()
        return gasto()
    }

    companion object {
        /** Uma "foto" reconhecível: o teste procura estes bytes em todo arquivo do aparelho. */
        fun foto(marca: String = "NOTA-FISCAL-EM-TEXTO-PURO", tamanho: Int = 4096): ByteArray {
            val base = marca.encodeToByteArray()
            return ByteArray(tamanho) { base[it % base.size] }
        }
    }
}
