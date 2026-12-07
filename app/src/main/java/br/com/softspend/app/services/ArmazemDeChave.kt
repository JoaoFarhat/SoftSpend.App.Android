package br.com.softspend.app.services

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * O que a busca da chave das notas encontrou (docs/comprovante-android.md §3).
 *
 * **Só [NaoExiste] autoriza criar uma chave nova.** Qualquer outra falha de
 * leitura é [Indisponivel]: criar outra chave por causa de um soluço do
 * Keystore deixaria todas as notas já guardadas ilegíveis para sempre.
 */
sealed interface ResultadoBuscaChave {
    class Achou(val chave: SecretKey) : ResultadoBuscaChave {
        override fun toString() = "Achou(***)"
    }

    /** O Keystore abriu e não tem o alias (`containsAlias == false`). */
    data object NaoExiste : ResultadoBuscaChave

    /** O Keystore não respondeu agora (`KeyStoreException`, `ProviderException`, `IOException`…). */
    class Indisponivel(val causa: Throwable) : ResultadoBuscaChave {
        override fun toString() = "Indisponivel(${causa::class.simpleName})"
    }

    /** A chave existe e não volta (`UnrecoverableKeyException`): as notas antigas já se perderam. */
    class Inutilizavel(val causa: Throwable) : ResultadoBuscaChave {
        override fun toString() = "Inutilizavel(${causa::class.simpleName})"
    }
}

/**
 * Onde mora a chave AES-256 das notas. No app é o [ArmazemDeChaveKeystore];
 * nos testes, uma chave de software (o AndroidKeyStore não existe no JVM).
 * Não existe "apagar" de propósito (o iOS também não tem `SecItemDelete`).
 */
interface ArmazemDeChave {
    fun buscar(): ResultadoBuscaChave

    /**
     * Cria a chave. À prova de corrida: se o alias já existe quando a criação
     * roda (outra chamada criou antes), devolve a que está lá — duas chamadas
     * juntas acabam com **uma** chave (o `errSecDuplicateItem` do iOS).
     * Lança se não conseguir criar nem ler.
     */
    fun criar(): SecretKey
}

/**
 * A chave das notas no Android Keystore, alias [ALIAS] (D2: a do cofre de
 * tokens é outra, então trocar uma nunca deixa a outra ilegível).
 * AES-256-GCM, nonce sempre aleatório e sem exigir autenticação.
 */
class ArmazemDeChaveKeystore(private val alias: String = ALIAS) : ArmazemDeChave {
    private val trava = Any()

    override fun buscar(): ResultadoBuscaChave = synchronized(trava) {
        try {
            val ks = abrirKeystore()
            if (!ks.containsAlias(alias)) return ResultadoBuscaChave.NaoExiste
            val chave = ks.getKey(alias, null) as? SecretKey
                // O alias existe mas não devolveu a chave: não é "não existe".
                ?: return ResultadoBuscaChave.Indisponivel(IllegalStateException("chave sem conteúdo"))
            ResultadoBuscaChave.Achou(chave)
        } catch (e: UnrecoverableKeyException) {
            ResultadoBuscaChave.Inutilizavel(e)
        } catch (e: Exception) {
            ResultadoBuscaChave.Indisponivel(e)
        }
    }

    override fun criar(): SecretKey = synchronized(trava) {
        val ks = abrirKeystore()
        if (ks.containsAlias(alias)) {
            // Outra chamada criou antes: vale o que está lá.
            return (ks.getKey(alias, null) as? SecretKey) ?: throw IllegalStateException("chave sem conteúdo")
        }
        val gerador = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gerador.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        gerador.generateKey()
    }

    private fun abrirKeystore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    companion object {
        /** O alias da chave das notas (D2). */
        const val ALIAS = "softspend.comprovante"
        private const val KEYSTORE = "AndroidKeyStore"
    }
}
