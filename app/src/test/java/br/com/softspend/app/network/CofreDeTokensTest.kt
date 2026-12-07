package br.com.softspend.app.network

import br.com.softspend.app.models.AuthResponse
import br.com.softspend.app.models.LoginRequest
import br.com.softspend.app.models.LogoutRequest
import br.com.softspend.app.models.RedefinirSenhaRequest
import br.com.softspend.app.models.RefreshTokenRequest
import br.com.softspend.app.models.RegisterRequest
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CofreDeTokensTest {
    /** Cofre que falha sob comando, para ver o que o [CofreDeTokensNoCofre] faz com cada falha. */
    private class CofreQueFalha : Cofre {
        val dentro = CofreEmMemoria()
        var erroNaLeitura: Exception? = null

        /** Quantas leituras falham com [erroNaLeitura] antes de ler de verdade (o padrão é falhar sempre). */
        var leiturasQueFalham = Int.MAX_VALUE
        var recusarGravacao = false
        var leituras = 0

        override fun ler(nome: String): ByteArray? {
            leituras++
            erroNaLeitura?.takeIf { leituras <= leiturasQueFalham }?.let { throw it }
            return dentro.ler(nome)
        }

        override fun gravar(nome: String, dados: ByteArray) {
            if (recusarGravacao) throw CofreIndisponivel(KeyStoreException("ocupado"))
            dentro.gravar(nome, dados)
        }

        override fun apagar(nome: String) = dentro.apagar(nome)
        override fun nomes() = dentro.nomes()
    }

    @Test fun gravaELeOsDoisTokensSeparados() {
        val tokens = CofreDeTokensNoCofre(CofreEmMemoria())
        assertEquals(ResultadoLeituraToken.NaoExiste, tokens.buscarAccessToken())
        assertEquals(ResultadoGravacaoToken.Gravou, tokens.gravarRefreshToken("r1"))
        assertEquals(ResultadoGravacaoToken.Gravou, tokens.gravarAccessToken("a1"))
        assertEquals(ResultadoLeituraToken.Achou("a1"), tokens.buscarAccessToken())
        assertEquals(ResultadoLeituraToken.Achou("r1"), tokens.buscarRefreshToken())
        tokens.apagarTokens()
        assertEquals(ResultadoLeituraToken.NaoExiste, tokens.buscarRefreshToken())
    }

    @Test fun qualquerFalhaDeLeituraEhIlegivel() {
        for (erro in listOf<Exception>(CofreIndisponivel(ProviderException("boot")), CofreIlegivel(AEADBadTagException()))) {
            val cofre = CofreQueFalha().apply { dentro.gravar("access_token", "a1".toByteArray()) }
            cofre.erroNaLeitura = erro
            val lido = CofreDeTokensNoCofre(cofre).buscarAccessToken()
            assertTrue(lido is ResultadoLeituraToken.Ilegivel)
            assertEquals(null, lido.token)
        }
    }

    @Test fun falhaPassageiraRepeteALeituraUmaVez() {
        // Soluço do Keystore — cofre indisponível ou chave ocupada: uma tentativa a mais antes de deslogar.
        for (erro in listOf<Exception>(CofreIndisponivel(ProviderException("boot")), KeyStoreException("ocupado"))) {
            val cofre = CofreQueFalha().apply {
                dentro.gravar("access_token", "a1".toByteArray())
                erroNaLeitura = erro
                leiturasQueFalham = 1
            }

            assertEquals(ResultadoLeituraToken.Achou("a1"), CofreDeTokensNoCofre(cofre).buscarAccessToken())
            assertEquals(2, cofre.leituras)
        }
    }

    @Test fun falhaPassageiraInsistindoDeslogaUmaVezSo() {
        val cofre = CofreQueFalha().apply { erroNaLeitura = CofreIndisponivel(ProviderException("boot")) }

        assertTrue(CofreDeTokensNoCofre(cofre).buscarAccessToken() is ResultadoLeituraToken.Ilegivel)
        assertEquals(2, cofre.leituras)
    }

    @Test fun chaveApagadaDeslogaSemRepetir() {
        val cofre = CofreQueFalha().apply { erroNaLeitura = CofreIlegivel(CofreKeystore.SemChave()) }

        assertTrue(CofreDeTokensNoCofre(cofre).buscarAccessToken() is ResultadoLeituraToken.Ilegivel)
        assertEquals(1, cofre.leituras)
    }

    @Test fun gravacaoRecusadaNaoTrocaOQueEstaGuardado() {
        val cofre = CofreQueFalha()
        val tokens = CofreDeTokensNoCofre(cofre)
        tokens.gravarRefreshToken("r1")
        cofre.recusarGravacao = true

        assertTrue(tokens.gravarRefreshToken("r2") is ResultadoGravacaoToken.Recusou)
        assertEquals(ResultadoLeituraToken.Achou("r1"), tokens.buscarRefreshToken())
    }

    @Test fun leituraFicaEmMemoriaDepoisDaPrimeira() {
        val cofre = CofreQueFalha().apply { dentro.gravar("access_token", "a1".toByteArray()) }
        val tokens = CofreDeTokensNoCofre(cofre)
        tokens.buscarAccessToken()
        tokens.buscarAccessToken()
        assertEquals(1, cofre.leituras)
    }

    @Test fun soDadoIlegivelDeVerdadeEApagado() {
        assertTrue(CofreKeystore.ilegivelDeVez(AEADBadTagException()))
        assertTrue(CofreKeystore.ilegivelDeVez(CofreKeystore.ArquivoCurto()))
        assertTrue(CofreKeystore.ilegivelDeVez(CofreKeystore.SemChave()))
        assertFalse(CofreKeystore.ilegivelDeVez(KeyStoreException("ocupado")))
        assertFalse(CofreKeystore.ilegivelDeVez(ProviderException("boot")))
    }

    @Test fun textoDosTiposNuncaMostraTokenOuSenha() {
        val textos = listOf(
            ResultadoLeituraToken.Achou("segredo-1").toString(),
            ParDeTokensPendente("segredo-1", "segredo-2").toString(),
            DecisaoApos401.ReenviarCom("segredo-1").toString(),
            AuthResponse("u1", "Ana", "ana", "ana@x.com", "segredo-1", "segredo-2", 900, "bearer").toString(),
            LoginRequest.de("ana@x.com", "segredo-1").toString(),
            RegisterRequest.de("Ana", "ana", "ana@x.com", "segredo-1").toString(),
            RefreshTokenRequest("segredo-1").toString(),
            LogoutRequest("segredo-1").toString(),
            RedefinirSenhaRequest.de("ana@x.com", "123456", "segredo-1").toString(),
        )
        textos.forEach { assertFalse(it.contains("segredo")) }
    }
}
