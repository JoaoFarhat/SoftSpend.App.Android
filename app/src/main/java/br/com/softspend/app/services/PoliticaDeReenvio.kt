package br.com.softspend.app.services

import br.com.softspend.app.network.APIError
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.pow
import kotlin.math.roundToLong

/** Que tipo de erro voltou de uma chamada à API (o `ClasseDoErro` de `PoliticaDeReenvio.swift`). */
sealed interface ClasseDoErro {
    /**
     * Todo pedido seguinte daria o mesmo erro: o `sync` inteiro para (as
     * etapas não chamam mais a API e as passadas restantes não rodam).
     */
    val paraOSync: Boolean get() = false

    /** `429` do limite por minuto (com ou sem `request_id`): esperar 60 s resolve. */
    data object LimitePorMinuto : ClasseDoErro {
        override val paraOSync: Boolean get() = true
    }

    /** `403 subscription_required`. */
    data object AssinaturaNecessaria : ClasseDoErro

    /** `404` **vindo da API** (com `request_id`): o item ou o pai sumiu lá. */
    data object NaoEncontrado : ClasseDoErro

    /**
     * `403` que não é `subscription_required`: a conta é convidada e o pedido
     * é só do dono (editar ou apagar a viagem, criar ou apagar dia). Não é
     * falha nem backoff: repetir daria o mesmo 403. O motor desfaz a alteração
     * local (relendo a viagem) e a tela diz [MENSAGEM].
     */
    data object SemPermissao : ClasseDoErro {
        /** A frase da tela (a `SO_O_DONO` do servidor, com ponto final). */
        const val MENSAGEM = "Só quem criou a viagem pode fazer isso."
    }

    /**
     * Todo o resto: rede, 5xx, `429 daily_ai_limit`, 404 sem `request_id`
     * (rota inexistente: não prova que o item sumiu).
     */
    data class Falha(val mensagem: String) : ClasseDoErro
}

/**
 * A regra de reenvio do sync, sem rede, banco nem Android: como cada erro é
 * classificado, quanto o item espera e o freio "servidor fora". É a mesma
 * fronteira do iPhone (`Services/Sync/PoliticaDeReenvio.swift`), com a mesma
 * tabela de casos (`PoliticaDeReenvioTest` ↔ `PoliticaDeReenvioTests.swift`).
 *
 * Diferença aceita (docs/tratamento-erros-rede.md §9.3): não existe o
 * `tokenTrancado` do iPhone; no Android a chave não depende da tela.
 * O estado gravado em cada item fica no [EstadoSync], que usa [espera].
 */
object PoliticaDeReenvio {
    /** Primeira espera depois de uma falha comum. */
    val ESPERA_BASE: Duration = Duration.ofSeconds(60)

    /** Teto da espera crescente (aplicado depois do sorteio). */
    val ESPERA_MAXIMA: Duration = Duration.ofSeconds(3600)

    /** Espera fixa dos casos que não são falha (429 por minuto, nota indisponível). */
    val ESPERA_SEM_FALHA: Duration = Duration.ofSeconds(60)

    /** Falhas seguidas de transporte/5xx, em alvos diferentes, que caracterizam servidor ou rede fora. */
    const val FALHAS_SEGUIDAS_PARA_SERVIDOR_FORA = 3

    /** `syncError` de um erro de transporte, letra por letra igual à do iPhone. */
    const val MENSAGEM_SEM_CONEXAO = "Sem conexão com o servidor. O app tenta de novo sozinho."

    /** `syncError` de um erro sem frase própria para a tela, letra por letra igual à do iPhone. */
    const val MENSAGEM_GENERICA_DE_ENVIO = "Não foi possível enviar. O app tenta de novo sozinho."

    // region Classificar o erro

    fun classificar(erro: Throwable): ClasseDoErro {
        if (erro is APIError) {
            if (erro.assinaturaNecessaria) return ClasseDoErro.AssinaturaNecessaria
            if (erro is APIError.ServerError) {
                if (erro.statusCode == 429 && !erro.limiteDiarioIA) return ClasseDoErro.LimitePorMinuto
                if (erro.statusCode == 404 && erro.requestId != "-") return ClasseDoErro.NaoEncontrado
                if (erro.statusCode == 403) return ClasseDoErro.SemPermissao
            }
        }
        return ClasseDoErro.Falha(mensagem(erro))
    }

    /**
     * Falha que indica servidor ou rede fora: erro de transporte
     * (`IOException`, inclusive timeout) ou resposta 5xx. 4xx (inclusive 404
     * e 429) não conta para o freio, mas também não zera a sequência.
     */
    fun ehFalhaDeTransporteOuServidor(erro: Throwable): Boolean =
        ehErroDeTransporte(erro) || (erro is APIError.ServerError && erro.statusCode in 500..599)

    /** Códigos em que o servidor recusa o pedido pelo conteúdo: repetir o mesmo pedido dá o mesmo erro (P4). */
    private val CODIGOS_DE_CONTEUDO = setOf(400, 409, 413, 422)

    /**
     * O servidor recusou o pedido pelo que ele leva (400, 409, 413 ou 422):
     * na falha nº [FALHAS_ATE_PARAR] o gasto para de ser tentado
     * (docs/tratamento-erros-rede.md §6, P4). Nenhum outro código conta: rede,
     * 5xx, 401, 403, 404 e 429 (inclusive `daily_ai_limit`) nunca param.
     */
    fun ehErroDeConteudo(erro: Throwable): Boolean =
        erro is APIError.ServerError && erro.statusCode in CODIGOS_DE_CONTEUDO

    /** Falhas seguidas por erro de conteúdo até o gasto parar (P4). */
    const val FALHAS_ATE_PARAR = 3

    /** Erro de transporte, o mesmo caso que conta como rede fora em [ehFalhaDeTransporteOuServidor]. */
    private fun ehErroDeTransporte(erro: Throwable): Boolean = erro is IOException

    /**
     * O texto do erro que vai no `syncError`, sem o texto cru da exceção (que
     * costuma ser técnico e em inglês): transporte vira a frase de conexão,
     * `APIError` com frase própria a mantém e todo o resto vira a genérica.
     * Nunca vai para o log.
     */
    fun mensagem(erro: Throwable): String = when {
        ehErroDeTransporte(erro) -> MENSAGEM_SEM_CONEXAO
        erro is APIError && erro.message.isNotEmpty() -> erro.message
        else -> MENSAGEM_GENERICA_DE_ENVIO
    }

    // endregion

    // region Espera

    /**
     * Espera depois da falha número [tentativas]: 60 s × 2^tentativas ×
     * (1 + [sorteio]), com o teto de 3600 s aplicado depois do acréscimo.
     * [sorteio] (0 a 0,2) espalha as retentativas de itens que falharam juntos.
     */
    fun espera(tentativas: Int, sorteio: Double = 0.0): Duration {
        val base = ESPERA_BASE.seconds * 2.0.pow(tentativas.coerceAtLeast(0))
        val segundos = minOf(base * (1.0 + sorteio), ESPERA_MAXIMA.seconds.toDouble())
        return Duration.ofNanos((segundos * 1_000_000_000.0).roundToLong())
    }

    /**
     * O item já pode ser tentado? [forcar] (abrir o app, a rede voltar, a
     * compra da assinatura) ignora qualquer espera; senão, sem prazo ou prazo
     * já vencido (`<= agora`).
     */
    fun deveTentar(proximaTentativaEm: Instant?, agora: Instant, forcar: Boolean): Boolean =
        forcar || proximaTentativaEm == null || !proximaTentativaEm.isAfter(agora)

    // endregion

    // region Freio "servidor fora"

    /**
     * O alvo de um pedido para a contagem do freio. O lote de dias é um alvo
     * só: quando o pedido inteiro falha, conta 1, não uma falha por dia.
     */
    sealed interface AlvoDoEnvio {
        /** Uma viagem, um dia ou um gasto (o `id` local): envio, recuperação do id e `DELETE`. */
        data class Item(val id: UUID) : AlvoDoEnvio

        /** Um `POST .../dias/lote` da viagem [cicloId] (o `backendId`) com os dias [ids]. */
        data class LoteDias(val cicloId: Long, val ids: List<UUID>) : AlvoDoEnvio
    }

    /**
     * Conta as falhas seguidas de transporte/5xx de uma rodada. A sequência é
     * de alvos **diferentes**: o mesmo item falhando de novo (numa passada
     * forçada, ou no POST de recuperação seguido do `DELETE`) não aumenta a
     * conta. Qualquer sucesso zera; erro que não é transporte nem 5xx não
     * conta nem zera.
     */
    class ContadorDeServidorFora {
        var seguidas: Int = 0
            private set

        private val alvosNaSequencia = mutableSetOf<AlvoDoEnvio>()

        val servidorFora: Boolean get() = seguidas >= FALHAS_SEGUIDAS_PARA_SERVIDOR_FORA

        fun registrarSucesso() {
            seguidas = 0
            alvosNaSequencia.clear()
        }

        /**
         * Registra uma falha e devolve `true` quando ela completa a 3ª seguida.
         * Só soma se [erro] é de transporte/5xx **e** [alvo] ainda não está na sequência.
         */
        fun registrarFalha(erro: Throwable, alvo: AlvoDoEnvio): Boolean {
            if (!ehFalhaDeTransporteOuServidor(erro)) return false
            if (!alvosNaSequencia.add(alvo)) return false
            seguidas++
            return servidorFora
        }
    }

    // endregion
}
