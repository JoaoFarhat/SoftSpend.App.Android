package br.com.softspend.app.network

import br.com.softspend.app.models.EsqueciSenhaResponse
import java.util.Collections

/**
 * `FakeRedefinicaoSenhaAPI.swift` dos testes do iOS: `RedefinicaoSenhaAPI` em
 * memória — guarda as chamadas e responde o que o teste mandar.
 */
class FakeRedefinicaoSenhaAPI : RedefinicaoSenhaAPI {
    sealed class Chamada {
        data class Pedir(val email: String) : Chamada() {
            override fun toString() = "pedir(email=$email)"
        }

        class Redefinir(val email: String, val codigo: String, val novaSenha: String) : Chamada() {
            override fun equals(other: Any?) =
                other is Redefinir && other.email == email && other.codigo == codigo && other.novaSenha == novaSenha

            override fun hashCode() = 31 * email.hashCode() + codigo.hashCode()
            override fun toString() = "redefinir(email=$email, codigo=$codigo)"
        }
    }

    private val _chamadas: MutableList<Chamada> = Collections.synchronizedList(mutableListOf())
    val chamadas: List<Chamada> get() = synchronized(_chamadas) { _chamadas.toList() }

    var resposta = EsqueciSenhaResponse(expiresInSeconds = 900, resendAfterSeconds = 60)
    var erroAoPedir: Throwable? = null
    var erroAoRedefinir: Throwable? = null

    override suspend fun pedirCodigoRedefinicao(email: String): EsqueciSenhaResponse {
        _chamadas.add(Chamada.Pedir(email))
        erroAoPedir?.let { throw it }
        return resposta
    }

    override suspend fun redefinirSenha(email: String, codigo: String, novaSenha: String) {
        _chamadas.add(Chamada.Redefinir(email, codigo, novaSenha))
        erroAoRedefinir?.let { throw it }
    }
}
