package br.com.softspend.app.network

import java.math.BigDecimal
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonObject

/**
 * Decimais da API como [BigDecimal], nunca `Double` (docs/sync-android.md §3).
 *
 * - Leitura: aceita número (`12.50`) ou texto (`"12.50"`) e usa o texto cru do
 *   JSON, sem passar por ponto flutuante — `0.1` continua `0.1` e `1.10`
 *   continua com duas casas.
 * - Escrita: número JSON sem aspas e sem notação científica, como o
 *   `JSONEncoder` do iOS manda o `Decimal`.
 *
 * Uso: `@Serializable(with = DecimalDaAPI::class) val valor: BigDecimal`.
 */
object DecimalDaAPI : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.network.DecimalDaAPI", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): BigDecimal {
        val texto = if (decoder is JsonDecoder) {
            val elemento = decoder.decodeJsonElement()
            (elemento as? JsonPrimitive)?.takeUnless { it.content == "null" }?.content
                ?: throw SerializationException("Decimal inválido: $elemento")
        } else {
            decoder.decodeString()
        }
        return try {
            BigDecimal(texto.trim())
        } catch (e: NumberFormatException) {
            throw SerializationException("Decimal inválido: $texto")
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal) {
        val texto = value.toPlainString()
        if (encoder is JsonEncoder) {
            encoder.encodeJsonElement(JsonUnquotedLiteral(texto))
        } else {
            encoder.encodeString(texto)
        }
    }
}

/**
 * Decimal opcional e tolerante (o `decimalFlexivel` do iOS), para os campos de
 * moeda do gasto: lê número (`10`) ou texto (`"5.432100"`, como o Pydantic
 * manda o `Decimal`); ausente, `null` ou ilegível vira `null` sem derrubar a
 * leitura da lista. Escreve como o [DecimalDaAPI].
 *
 * Uso: `@Serializable(with = DecimalOuNuloDaAPI::class) val cotacao: BigDecimal? = null`.
 */
object DecimalOuNuloDaAPI : KSerializer<BigDecimal?> {
    @OptIn(ExperimentalSerializationApi::class)
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.network.DecimalOuNuloDaAPI", PrimitiveKind.STRING).nullable

    override fun deserialize(decoder: Decoder): BigDecimal? {
        val texto = if (decoder is JsonDecoder) {
            val primitivo = decoder.decodeJsonElement() as? JsonPrimitive ?: return null
            if (primitivo is JsonNull) return null
            primitivo.content
        } else {
            decoder.decodeString()
        }
        return texto.trim().toBigDecimalOrNull()
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal?) {
        if (value == null) encoder.encodeNull() else DecimalDaAPI.serialize(encoder, value)
    }
}

/**
 * Texto opcional e tolerante (o `try? decodeIfPresent(String.self)` do iOS):
 * ausente, `null` ou outro tipo (número, objeto) vira `null` sem derrubar a
 * leitura. Uso: `@Serializable(with = TextoOuNuloDaAPI::class) val moeda: String? = null`.
 */
object TextoOuNuloDaAPI : KSerializer<String?> {
    @OptIn(ExperimentalSerializationApi::class)
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.network.TextoOuNuloDaAPI", PrimitiveKind.STRING).nullable

    override fun deserialize(decoder: Decoder): String? {
        if (decoder !is JsonDecoder) return decoder.decodeString()
        val primitivo = decoder.decodeJsonElement() as? JsonPrimitive ?: return null
        return primitivo.takeIf { it.isString }?.content
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }
}

/**
 * Garante as [chaves] no corpo, com `null` explícito quando o valor é nulo.
 * O [jsonDaAPI] omite `null` (`explicitNulls = false`, o `encodeIfPresent` do
 * iOS); nos campos de moeda do gasto a chave ausente faz o servidor manter o
 * valor antigo — um gasto editado de euros para reais ficaria com a cotação
 * velha. Só as [chaves] ganham o `null`; o resto do corpo fica igual.
 */
class ComChavesNulas<T : Any>(serializador: KSerializer<T>, private val chaves: List<String>) :
    JsonTransformingSerializer<T>(serializador) {
    override fun transformSerialize(element: JsonElement): JsonElement {
        val objeto = element.jsonObject
        val faltando = chaves.filter { it !in objeto }
        if (faltando.isEmpty()) return objeto
        return JsonObject(objeto + faltando.associateWith { JsonNull })
    }
}
