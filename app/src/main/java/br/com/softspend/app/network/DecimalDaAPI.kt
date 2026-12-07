package br.com.softspend.app.network

import java.math.BigDecimal
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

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
