package br.com.softspend.app.services

import android.database.sqlite.SQLiteException
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.PoliticaDeReenvio.AlvoDoEnvio
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tabela de casos da [PoliticaDeReenvio], a mesma do iPhone
 * (`SoftSpendTests/PoliticaDeReenvioTests.swift`), linha a linha. Fora daqui:
 * o `tokenTrancado` e o `aguardandoDesbloqueio` do iPhone (sem par no
 * Android, docs/tratamento-erros-rede.md §9.3); a nota indisponível usa o
 * mesmo estado do limite por minuto.
 */
class PoliticaDeReenvioTest {

    // region Classificar o erro

    private class CasoErro(
        val nome: String,
        val erro: Exception,
        val classe: ClasseDoErro?,
        val paraOSync: Boolean,
        val mensagem: String? = null,
    )

    /** `classe` nula = falha comum; [CasoErro.mensagem] só quando difere da mensagem do erro. */
    private val casosErro = listOf(
        CasoErro("429 por minuto", APIError.ServerError("Too Many Requests", "r1", 429), ClasseDoErro.LimitePorMinuto, true),
        CasoErro("429 por minuto sem request_id", APIError.ServerError("Too Many Requests", "-", 429), ClasseDoErro.LimitePorMinuto, true),
        CasoErro("429 teto diário de IA", APIError.ServerError(APIError.CODIGO_LIMITE_DIARIO_IA, "r1", 429), null, false),
        CasoErro("403 sem assinatura", APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "r1", 403), ClasseDoErro.AssinaturaNecessaria, false),
        // Viagem compartilhada: o 403 que não é de assinatura é o "só o dono" (o motor decide pelo papel).
        CasoErro("403 outro", APIError.ServerError("forbidden", "r1", 403), ClasseDoErro.SemPermissao, false),
        CasoErro("403 só o dono", APIError.ServerError("Só quem criou a viagem pode fazer isso", "r1", 403), ClasseDoErro.SemPermissao, false),
        CasoErro("404 da API", APIError.ServerError("Não encontrado", "r1", 404), ClasseDoErro.NaoEncontrado, false),
        CasoErro("404 de rota inexistente", APIError.ServerError("Erro no servidor", "-", 404), null, false),
        CasoErro("500", APIError.ServerError("Falha", "r1", 500), null, false),
        CasoErro("sem rede", IOException("sem rede"), null, false, PoliticaDeReenvio.MENSAGEM_SEM_CONEXAO),
    )

    @Test fun classificar() {
        for (caso in casosErro) {
            val classe = PoliticaDeReenvio.classificar(caso.erro)
            val esperada = caso.classe ?: ClasseDoErro.Falha(caso.mensagem ?: checkNotNull(caso.erro.message))
            assertEquals(caso.nome, esperada, classe)
            assertEquals(caso.nome, caso.paraOSync, classe.paraOSync)
        }
    }

    // endregion

    // region Texto do syncError

    @Test fun frasesDeErroSaoAsDoIphone() {
        assertEquals("Sem conexão com o servidor. O app tenta de novo sozinho.", PoliticaDeReenvio.MENSAGEM_SEM_CONEXAO)
        assertEquals("Não foi possível enviar. O app tenta de novo sozinho.", PoliticaDeReenvio.MENSAGEM_GENERICA_DE_ENVIO)
        assertEquals("Não foi possível enviar o gasto. Vamos tentar de novo.", SyncEngine.ERRO_GASTO_NAO_ENCONTRADO)
        assertEquals("Só quem criou a viagem pode fazer isso.", ClasseDoErro.SemPermissao.MENSAGEM)
    }

    @Test fun erroDeTransporteViraFraseDeConexao() {
        val frase = "Sem conexão com o servidor. O app tenta de novo sozinho."

        assertEquals(frase, PoliticaDeReenvio.mensagem(SocketTimeoutException("timeout")))
        assertEquals(frase, PoliticaDeReenvio.mensagem(UnknownHostException("Unable to resolve host softspend.com.br")))
    }

    @Test fun apiErrorComMensagemMantemAPropriaMensagem() {
        val erro = APIError.ServerError("Valor inválido", "r1", 422)

        assertEquals("Valor inválido", PoliticaDeReenvio.mensagem(erro))
    }

    @Test fun erroSemFrasePropriaViraFraseGenerica() {
        val frase = "Não foi possível enviar. O app tenta de novo sozinho."

        assertEquals(frase, PoliticaDeReenvio.mensagem(APIError.ServerError("", "r1", 500)))
        assertEquals(frase, PoliticaDeReenvio.mensagem(IllegalStateException("Required value 'gasto' missing")))
        assertEquals(frase, PoliticaDeReenvio.mensagem(SQLiteException("database is locked")))
    }

    @Test fun frasesDeErroNaoSaoMarcadoresDoSyncEngine() {
        val frases = listOf(PoliticaDeReenvio.MENSAGEM_SEM_CONEXAO, PoliticaDeReenvio.MENSAGEM_GENERICA_DE_ENVIO)
        val marcadores = listOf(
            SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO,
            SyncEngine.ERRO_GASTO_NAO_ENCONTRADO,
            SyncEngine.ERRO_ASSINATURA_NECESSARIA,
            SyncEngine.ERRO_NOTA_NAO_ABRE,
            SyncEngine.ERRO_DIA_AUSENTE,
        )

        for (frase in frases) {
            assertFalse(frase, marcadores.contains(frase))
        }
    }

    // endregion

    // region Estado do item

    private class CasoEstado(
        val nome: String,
        val aplicar: (EstadoSync) -> EstadoSync,
        val status: SyncStatus,
        val tentativas: Int,
        val syncError: String?,
        /** Segundos depois de `agora` (ou do `relogio`, na falha); `null` = sem prazo. */
        val espera: Long?,
        val contaTentativa: Boolean,
    )

    private val agora = Instant.ofEpochSecond(1_000_000)
    private val relogio = Instant.ofEpochSecond(2_000_000)

    /** Item de partida: `tentativas` 2, `failed`, `syncError` "antigo". */
    private val itemDePartida = EstadoSync(SyncStatus.FAILED.valor, "antigo", 2, Instant.ofEpochSecond(1))

    private val casosEstado = listOf(
        CasoEstado("sucesso", { EstadoSync.sucesso() }, SyncStatus.SYNCED, 0, null, null, false),
        CasoEstado("mudou durante o envio", { EstadoSync.mudouDuranteEnvio() }, SyncStatus.PENDING, 0, null, null, false),
        CasoEstado(
            "falha", { EstadoSync.falha(it, "Falha simulada", relogio, semSorteio) },
            SyncStatus.FAILED, 3, "Falha simulada", 480, true,
        ),
        CasoEstado("aguardando limite", { EstadoSync.aguardandoLimite(it, agora) }, SyncStatus.PENDING, 2, null, 60, false),
        CasoEstado(
            "aguardando assinatura", { EstadoSync.aguardandoAssinatura(it) },
            SyncStatus.PENDING, 2, SyncEngine.ERRO_ASSINATURA_NECESSARIA, null, false,
        ),
    )

    @Test fun estadoDoItem() {
        for (caso in casosEstado) {
            val item = caso.aplicar(itemDePartida)
            assertEquals(caso.nome, caso.status, item.syncStatus)
            assertEquals(caso.nome, caso.tentativas, item.tentativas)
            assertEquals(caso.nome, caso.syncError, item.syncError)
            val base = if (caso.contaTentativa) relogio else agora
            assertEquals(caso.nome, caso.espera?.let { base.plusSeconds(it) }, item.proximaTentativaEm)
        }
    }

    // endregion

    // region Espera crescente

    @Test fun esperaCresceAteUmaHora() {
        val casos = listOf(0 to 60L, 1 to 120L, 2 to 240L, 3 to 480L, 5 to 1920L, 6 to 3600L, 10 to 3600L)
        for ((tentativas, segundos) in casos) {
            assertEquals("tentativas $tentativas", Duration.ofSeconds(segundos), PoliticaDeReenvio.espera(tentativas))
        }
    }

    /** O sorteio entra antes do teto: 1920 × 1,2 = 2304; 3600 × 1,2 fica em 3600. */
    @Test fun esperaComSorteioRespeitaOTeto() {
        assertEquals(Duration.ofSeconds(2304), PoliticaDeReenvio.espera(5, 0.2))
        assertEquals(Duration.ofSeconds(3600), PoliticaDeReenvio.espera(6, 0.2))
    }

    /** O `EstadoSync.backoff` é a mesma conta. */
    @Test fun backoffDoEstadoUsaAEspera() {
        for (tentativas in 0..10) {
            assertEquals(PoliticaDeReenvio.espera(tentativas, 0.2), EstadoSync.backoff(tentativas) { 0.2 })
        }
    }

    @Test fun deveTentarRespeitaAEsperaMenosComForcar() {
        val semPrazo: Instant? = null
        val vencido = agora
        val futuro = agora.plusSeconds(1)

        assertTrue(PoliticaDeReenvio.deveTentar(semPrazo, agora, forcar = false))
        assertTrue(PoliticaDeReenvio.deveTentar(vencido, agora, forcar = false))
        assertFalse(PoliticaDeReenvio.deveTentar(futuro, agora, forcar = false))
        assertTrue(PoliticaDeReenvio.deveTentar(futuro, agora, forcar = true))
    }

    // endregion

    // region Freio "servidor fora" (P3)

    @Test fun classificaTransporteE5xxComoFalhaDeServidorFora() {
        assertTrue(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(SocketTimeoutException("timeout")))
        assertTrue(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(IOException("sem rede")))
        assertTrue(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(APIError.ServerError("Indisponível", "r1", 503)))
        assertFalse(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(APIError.ServerError("Conteúdo recusado", "r1", 422)))
        assertFalse(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(APIError.ServerError("Não encontrado", "r1", 404)))
        assertFalse(PoliticaDeReenvio.ehFalhaDeTransporteOuServidor(APIError.Unknown()))
    }

    /**
     * Transporte/5xx contam só uma vez por item; sucesso zera; 4xx não conta
     * nem zera. Na terceira falha seguida de itens diferentes, o contador acusa.
     */
    @Test fun contadorDeServidorForaContaItensDiferentes() {
        val transporte = SocketTimeoutException("timeout")
        val indisponivel = APIError.ServerError("Indisponível", "r1", 503)
        val conteudo = APIError.ServerError("Conteúdo recusado", "r1", 422)
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        val contador = PoliticaDeReenvio.ContadorDeServidorFora()

        assertFalse(contador.registrarFalha(transporte, AlvoDoEnvio.Item(a)))
        assertEquals(1, contador.seguidas)
        assertFalse(contador.registrarFalha(conteudo, AlvoDoEnvio.Item(b)))
        assertEquals(1, contador.seguidas)
        // Repetir o mesmo item não aumenta a sequência.
        assertFalse(contador.registrarFalha(transporte, AlvoDoEnvio.Item(a)))
        assertEquals(1, contador.seguidas)
        assertFalse(contador.registrarFalha(transporte, AlvoDoEnvio.Item(b)))
        assertEquals(2, contador.seguidas)
        assertTrue(contador.registrarFalha(indisponivel, AlvoDoEnvio.Item(c)))
        assertEquals(3, contador.seguidas)
        assertTrue(contador.servidorFora)

        contador.registrarSucesso()
        assertEquals(0, contador.seguidas)
        assertFalse(contador.servidorFora)
        // Depois do sucesso, o mesmo item volta a contar em uma sequência nova.
        assertFalse(contador.registrarFalha(transporte, AlvoDoEnvio.Item(a)))
        assertEquals(1, contador.seguidas)
    }

    /** O lote de dias é um alvo só: falhar inteiro conta 1, e repetir o mesmo lote não soma de novo. */
    @Test fun contadorDeServidorForaTrataLoteDeDiasComoUmaFalha() {
        val contador = PoliticaDeReenvio.ContadorDeServidorFora()
        val lote = AlvoDoEnvio.LoteDias(cicloId = 10, ids = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))

        assertFalse(contador.registrarFalha(SocketTimeoutException("timeout"), lote))
        assertEquals(1, contador.seguidas)
        assertFalse(contador.registrarFalha(SocketTimeoutException("timeout"), lote))
        assertEquals(1, contador.seguidas)
    }

    // endregion

    // region Pode estar no servidor (T7)

    @Test fun podeTerSidoCriadoNoServidor() {
        fun estado(tentativas: Int, status: SyncStatus, erro: String?) = EstadoSync(status.valor, erro, tentativas, null)

        assertFalse(estado(0, SyncStatus.PENDING, null).podeTerSidoCriadoNoServidor)
        assertTrue(estado(1, SyncStatus.PENDING, null).podeTerSidoCriadoNoServidor)
        assertTrue(estado(0, SyncStatus.FAILED, null).podeTerSidoCriadoNoServidor)
        assertTrue(estado(0, SyncStatus.PENDING, "x").podeTerSidoCriadoNoServidor)
        assertFalse(estado(3, SyncStatus.PENDING, SyncEngine.ERRO_ASSINATURA_NECESSARIA).podeTerSidoCriadoNoServidor)
        assertFalse(estado(3, SyncStatus.FAILED, SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO).podeTerSidoCriadoNoServidor)
    }

    // endregion

    // region Erro de conteúdo (P4, docs/tratamento-erros-rede.md §6)

    /** Só 400, 409, 413 e 422 do servidor são erro de conteúdo. */
    @Test fun erroDeConteudoSoNosQuatroCodigos() {
        for (codigo in listOf(400, 409, 413, 422)) {
            assertTrue("$codigo", PoliticaDeReenvio.ehErroDeConteudo(APIError.ServerError("x", "r1", codigo)))
            assertTrue("$codigo sem request_id", PoliticaDeReenvio.ehErroDeConteudo(APIError.ServerError("x", "-", codigo)))
        }
    }

    /** Rede, 5xx, 401, 403 (inclusive assinatura), 404 (com e sem `request_id`) e 429 (inclusive `daily_ai_limit`) nunca param. */
    @Test fun outrosErrosNuncaSaoDeConteudo() {
        val outros = listOf<Exception>(
            IOException("sem rede"),
            SocketTimeoutException("timeout"),
            APIError.ServerError("x", "r1", 500),
            APIError.ServerError("x", "r1", 503),
            APIError.ServerError("x", "r1", 401),
            APIError.ServerError("forbidden", "r1", 403),
            APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "r1", 403),
            APIError.ServerError("x", "r1", 404),
            APIError.ServerError("x", "-", 404),
            APIError.ServerError("x", "r1", 429),
            APIError.ServerError(APIError.CODIGO_LIMITE_DIARIO_IA, "r1", 429),
            APIError.ServerError("x", "r1", 408),
            APIError.ServerError("x", "r1", 415),
            APIError.Authentication(),
            IllegalStateException("outro"),
        )
        for (erro in outros) assertFalse("$erro", PoliticaDeReenvio.ehErroDeConteudo(erro))
    }

    // endregion
}
