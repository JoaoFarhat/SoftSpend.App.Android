package br.com.softspend.app.services

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.io.ByteArrayOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** O resultado de abrir uma nota. Abrir nunca lança por "não abre". */
sealed interface ResultadoLeitura {
    class Aberta(val bytes: ByteArray) : ResultadoLeitura {
        /** Nunca imprime a nota. */
        override fun toString() = "Aberta(***)"
    }

    /** Tag inválida, arquivo curto, chave sumiu ou ponteiro sem arquivo: não há o que enviar. */
    data object NaoAbre : ResultadoLeitura

    /** O Keystore não respondeu agora (por exemplo, logo após o boot). Não é "não abre". */
    class Indisponivel(val causa: Throwable) : ResultadoLeitura {
        override fun toString() = "Indisponivel(${causa::class.simpleName})"
    }
}

/** Falhas ao **gravar** uma nota (docs/comprovante-android.md §3). */
sealed class ErroDeComprovante(mensagem: String, causa: Throwable?) : Exception(mensagem, causa) {
    /** A nota não foi gravada: o gasto não é salvo com ela e a tela avisa. */
    class FalhaAoProteger(causa: Throwable?) : ErroDeComprovante(MENSAGEM_FALHA_AO_PROTEGER, causa)

    /** A chave existe e não volta (`UnrecoverableKeyException` / `KeyPermanentlyInvalidatedException`). */
    class ChaveInutilizavel(causa: Throwable?) : ErroDeComprovante("Chave das notas inutilizável", causa)

    companion object {
        /** A frase da tela (§3). */
        const val MENSAGEM_FALHA_AO_PROTEGER =
            "Não foi possível proteger o comprovante neste aparelho. Tente de novo ou lance sem foto."
    }
}

/**
 * A cifra das notas (`Services/ComprovanteCrypto.swift` do iOS;
 * docs/comprovante-android.md §3). Formato igual ao `combined` do CryptoKit:
 * `nonce (12) ‖ texto cifrado ‖ tag (16)`, AES-256-GCM, sem AAD (a
 * deduplicação copia a nota de um gasto para outro).
 *
 * - Só [ResultadoBuscaChave.NaoExiste] cria uma chave. Leitura passageira
 *   ([ResultadoBuscaChave.Indisponivel]) repete **uma vez** e, se falhar de
 *   novo, desiste sem criar nada.
 * - O log leva só a classe da exceção: nunca bytes nem tamanho.
 */
class ComprovanteCrypto(
    private val armazem: ArmazemDeChave,
    private val registrar: (String) -> Unit = { Log.w(LOG_TAG, it) },
) {
    private val trava = Any()

    /** Cifra [dados]. Lança [ErroDeComprovante.FalhaAoProteger] (nada foi gravado). */
    fun criptografar(dados: ByteArray): ByteArray {
        val chave = chaveParaGravar()
        return try {
            val cifra = Cipher.getInstance(TRANSFORMACAO)
            cifra.init(Cipher.ENCRYPT_MODE, chave)
            val nonce = cifra.iv
            if (nonce == null || nonce.size != NONCE) throw IllegalStateException("nonce inesperado")
            nonce + cifra.executarEmPedacos(dados, 0, dados.size)
        } catch (e: KeyPermanentlyInvalidatedException) {
            registrar("criptografar: chave inutilizável (${e::class.simpleName})")
            throw ErroDeComprovante.FalhaAoProteger(ErroDeComprovante.ChaveInutilizavel(e))
        } catch (e: Exception) {
            registrar("criptografar: falhou (${e::class.simpleName})")
            throw ErroDeComprovante.FalhaAoProteger(e)
        }
    }

    /**
     * Abre [cifrado]. Bytes que a chave atual não abre (outra chave, curto,
     * tag adulterada, chave sumida ou inutilizável) = [ResultadoLeitura.NaoAbre];
     * Keystore ocupado = [ResultadoLeitura.Indisponivel] (depois de repetir uma vez).
     */
    fun descriptografar(cifrado: ByteArray): ResultadoLeitura {
        val primeira = tentarAbrir(cifrado)
        if (primeira !is ResultadoLeitura.Indisponivel) return primeira
        return tentarAbrir(cifrado).also {
            if (it is ResultadoLeitura.Indisponivel) registrar("descriptografar: indisponível (${it.causa::class.simpleName})")
        }
    }

    private fun tentarAbrir(cifrado: ByteArray): ResultadoLeitura {
        if (cifrado.size < NONCE + TAG) return ResultadoLeitura.NaoAbre
        val chave = when (val busca = armazem.buscar()) {
            is ResultadoBuscaChave.Achou -> busca.chave
            // Sem chave nenhuma, nenhuma nota guardada abre. Não cria aqui: ler não é gravar.
            ResultadoBuscaChave.NaoExiste -> return ResultadoLeitura.NaoAbre
            is ResultadoBuscaChave.Inutilizavel -> return ResultadoLeitura.NaoAbre
            is ResultadoBuscaChave.Indisponivel -> return ResultadoLeitura.Indisponivel(busca.causa)
        }
        return try {
            val cifra = Cipher.getInstance(TRANSFORMACAO)
            cifra.init(Cipher.DECRYPT_MODE, chave, GCMParameterSpec(TAG * 8, cifrado, 0, NONCE))
            ResultadoLeitura.Aberta(cifra.executarEmPedacos(cifrado, NONCE, cifrado.size - NONCE))
        } catch (e: AEADBadTagException) {
            ResultadoLeitura.NaoAbre
        } catch (e: KeyPermanentlyInvalidatedException) {
            ResultadoLeitura.NaoAbre
        } catch (e: Exception) {
            ResultadoLeitura.Indisponivel(e)
        }
    }

    /**
     * A chave para gravar: a que existe ou, **só** se o Keystore disse que não
     * existe, uma nova. Indisponível repete uma vez; inutilizável não tem volta.
     */
    private fun chaveParaGravar(): SecretKey = synchronized(trava) {
        var busca = armazem.buscar()
        if (busca is ResultadoBuscaChave.Indisponivel) busca = armazem.buscar()
        when (busca) {
            is ResultadoBuscaChave.Achou -> busca.chave
            ResultadoBuscaChave.NaoExiste -> try {
                armazem.criar()
            } catch (e: Exception) {
                registrar("criar chave: falhou (${e::class.simpleName})")
                throw ErroDeComprovante.FalhaAoProteger(e)
            }
            is ResultadoBuscaChave.Inutilizavel -> {
                registrar("criptografar: chave inutilizável (${busca.causa::class.simpleName})")
                throw ErroDeComprovante.FalhaAoProteger(ErroDeComprovante.ChaveInutilizavel(busca.causa))
            }
            is ResultadoBuscaChave.Indisponivel -> {
                registrar("criptografar: chave indisponível (${busca.causa::class.simpleName})")
                throw ErroDeComprovante.FalhaAoProteger(busca.causa)
            }
        }
    }

    /**
     * Roda a cifra alimentando a entrada em pedaços via `update`. Na API 26 o
     * `doFinal` de uma vez com chave do AndroidKeyStore trunca entradas
     * grandes (> 128 KiB) e ainda assim devolve um GCM **válido** só do
     * começo: a nota ia para o disco cortada sem erro nenhum. A saída é byte
     * a byte a mesma — o streamer do próprio Keystore já fala em pedaços com
     * o Keymaster.
     */
    private fun Cipher.executarEmPedacos(dados: ByteArray, inicio: Int, tamanho: Int): ByteArray {
        val saida = ByteArrayOutputStream(tamanho + TAG)
        var pos = inicio
        val fim = inicio + tamanho
        while (fim - pos > PEDACO) {
            update(dados, pos, PEDACO)?.let { saida.write(it) }
            pos += PEDACO
        }
        saida.write(doFinal(dados, pos, fim - pos))
        return saida.toByteArray()
    }

    companion object {
        private const val LOG_TAG = "ComprovanteCrypto"
        private const val TRANSFORMACAO = "AES/GCM/NoPadding"

        /** Bytes por chamada de `update`, sempre abaixo do limite que trunca na API 26. */
        private const val PEDACO = 16 * 1024

        /** Bytes do nonce do GCM. */
        const val NONCE = 12

        /** Bytes da tag do GCM. */
        const val TAG = 16
    }
}
