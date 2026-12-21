package br.com.softspend.app.network

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Cotação sugerida pelo servidor para lançar um gasto em outra moeda: reais
 * por 1 unidade da moeda ([cotacao]), do Banco Central, sem IOF
 * (`CotacaoSugerida` do `Network/CotacaoAPI.swift` do iOS).
 */
data class CotacaoSugerida(
    val moeda: String,
    val cotacao: BigDecimal,
    /** Dia da cotação lido do `"yyyy-MM-dd"` do servidor, quando ele vem legível. Nunca passa por fuso. */
    val data: LocalDate? = null,
)

private val formatoDaDataDaCotacao = Regex("^\\d{4}-\\d{2}-\\d{2}$")

/** `"yyyy-MM-dd"` da cotação → dia de calendário; ausente, fora do formato ou impossível = `null`. */
internal fun lerDiaDaCotacao(texto: String?): LocalDate? {
    if (texto == null || !formatoDaDataDaCotacao.matches(texto)) return null
    return runCatching { LocalDate.parse(texto) }.getOrNull()
}

/**
 * Busca da cotação sugerida (`GET /cotacao/{moeda}`), e só ela
 * (`CotacaoAPI` do iOS). Existe para o Lançar ser testado com uma API falsa;
 * em produção quem implementa é o [NetworkManager].
 *
 * Qualquer erro (sem internet, 404 de moeda sem cotação, 503 do Banco Central
 * fora) é tratado do mesmo jeito pela tela: usa a última cotação usada ou
 * deixa o campo vazio, sem mensagem de erro.
 */
interface CotacaoApi {
    suspend fun cotacao(moeda: String): CotacaoSugerida
}

/**
 * Resposta de `GET /cotacao/{moeda}`: `{moeda, cotacao (texto, 6 casas),
 * data, fonte}`. A `cotacao` também é aceita como número, e a data também
 * como `data_cotacao`, para o app não depender do detalhe do formato.
 */
@Serializable
internal data class CotacaoResponse(
    @Serializable(with = TextoOuNuloDaAPI::class) val moeda: String? = null,
    @Serializable(with = DecimalOuNuloDaAPI::class) val cotacao: BigDecimal? = null,
    @Serializable(with = TextoOuNuloDaAPI::class) val data: String? = null,
    @SerialName("data_cotacao")
    @Serializable(with = TextoOuNuloDaAPI::class) val dataCotacao: String? = null,
) {
    /** A sugestão, ou `null` quando a cotação veio ausente, ilegível, não positiva ou de outra moeda. */
    fun sugestao(moedaPedida: String): CotacaoSugerida? {
        val valor = cotacao?.takeIf { it > BigDecimal.ZERO } ?: return null
        if (moeda != null && moeda.uppercase() != moedaPedida.uppercase()) return null
        return CotacaoSugerida(
            moeda = moeda ?: moedaPedida,
            cotacao = valor,
            data = lerDiaDaCotacao(data ?: dataCotacao),
        )
    }

    companion object {
        /** Só código ISO de 3 letras maiúsculas entra no caminho do endereço. */
        val CODIGO_VALIDO = Regex("^[A-Z]{3}$")
    }
}

/** Cotação sem número utilizável na resposta (o `URLError(.cannotParseResponse)` do iOS). */
class CotacaoIlegivel : Exception("Cotação sugerida ilegível")
