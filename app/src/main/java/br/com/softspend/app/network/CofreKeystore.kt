package br.com.softspend.app.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Copiado de `core/security/CofreKeystore.kt` do Safeel Android (no lugar da
 * `EncryptedSharedPreferences`, descontinuada). Equivalente do Keychain do
 * iOS: cada segredo é um arquivo em `noBackupFilesDir/cofre/`, cifrado com
 * AES-256-GCM sob uma chave do Android Keystore que nunca sai do aparelho.
 * Conteúdo do arquivo: `nonce(12) ‖ cifrado ‖ tag(16)`.
 *
 * Arquivo ilegível de vez (corrompido, ou a chave do Keystore sumiu) é apagado
 * e a leitura lança [CofreIlegivel] (o Safeel devolvia `null`). Qualquer outra
 * falha (Keystore ocupado, erro de I/O) lança [CofreIndisponivel] e não apaga
 * nada. O log leva só a classe do erro, nunca o conteúdo.
 */
class CofreKeystore(contexto: Context, private val aliasChave: String = "softspend.cofre") : Cofre {
    private val pasta = File(contexto.noBackupFilesDir, "cofre").apply { mkdirs() }
    private val trava = Any()

    override fun ler(nome: String): ByteArray? = synchronized(trava) {
        val arquivo = arquivo(nome)
        if (!arquivo.exists()) return null
        try {
            val bruto = arquivo.readBytes()
            if (bruto.size < NONCE + TAG) throw ArquivoCurto()
            val chave = chaveExistente() ?: throw SemChave()
            val cifra = Cipher.getInstance(TRANSFORMACAO)
            cifra.init(Cipher.DECRYPT_MODE, chave, GCMParameterSpec(TAG * 8, bruto, 0, NONCE))
            cifra.doFinal(bruto, NONCE, bruto.size - NONCE)
        } catch (e: Exception) {
            if (!ilegivelDeVez(e)) {
                Log.w("Cofre", "cofre indisponível agora: ${e::class.simpleName}")
                throw CofreIndisponivel(e)
            }
            Log.w("Cofre", "segredo ilegível, apagado: ${e::class.simpleName}")
            arquivo.delete()
            throw CofreIlegivel(e)
        }
    }

    override fun gravar(nome: String, dados: ByteArray): Unit = synchronized(trava) {
        val cifrado = try {
            val cifra = Cipher.getInstance(TRANSFORMACAO)
            cifra.init(Cipher.ENCRYPT_MODE, chaveExistente() ?: criarChave())
            cifra.iv + cifra.doFinal(dados)
        } catch (e: Exception) {
            throw CofreIndisponivel(e)
        }
        gravarArquivoAtomico(pasta, nome, cifrado)
    }

    override fun apagar(nome: String): Unit = synchronized(trava) {
        arquivo(nome).delete()
    }

    override fun nomes(): List<String> = synchronized(trava) {
        pasta.list().orEmpty().filterNot { it.endsWith(".tmp") }
    }

    private fun arquivo(nome: String) = File(pasta, nome)

    private fun chaveExistente(): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return (ks.getEntry(aliasChave, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun criarChave(): SecretKey {
        val gerador = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gerador.init(
            KeyGenParameterSpec.Builder(aliasChave, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return gerador.generateKey()
    }

    class ArquivoCurto : GeneralSecurityException("arquivo curto")
    class SemChave : GeneralSecurityException("sem chave no Keystore")

    companion object {
        /** Só o que nunca vai abrir justifica apagar: tag inválida, arquivo truncado ou chave apagada. */
        fun ilegivelDeVez(e: Exception): Boolean = e is AEADBadTagException || e is ArquivoCurto || e is SemChave

        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMACAO = "AES/GCM/NoPadding"
        private const val NONCE = 12
        private const val TAG = 16
    }
}

/**
 * Grava `dados` em `pasta/nome` sem deixar arquivo cortado: escreve `nome.tmp`,
 * força a ida para o disco (`fd.sync()`) e só então faz a troca atômica pelo
 * destino (`ATOMIC_MOVE` + `REPLACE_EXISTING`). Falha de escrita ou de troca
 * apaga o `.tmp` e lança [CofreIndisponivel]: quem chamou nunca acha que
 * gravou sem ter gravado, e o arquivo antigo fica intacto.
 */
internal fun gravarArquivoAtomico(
    pasta: File,
    nome: String,
    dados: ByteArray,
    trocar: (Path, Path) -> Unit = { origem, destino ->
        Files.move(origem, destino, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    val temporario = File(pasta, "$nome.tmp")
    val destino = File(pasta, nome)
    try {
        FileOutputStream(temporario).use { saida ->
            saida.write(dados)
            saida.fd.sync()
        }
        trocar(temporario.toPath(), destino.toPath())
    } catch (e: Exception) {
        temporario.delete()
        throw CofreIndisponivel(e)
    }
}
