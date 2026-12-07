package br.com.softspend.app.network

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/**
 * O JSON da API, como o `decoder`/`encoder` do `NetworkManager.swift`: chave
 * desconhecida é ignorada e `null` não vai no corpo (o `encodeIfPresent` do
 * Swift).
 */
val jsonDaAPI: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** ISO 8601 com fuso, com ou sem fração (`isoComFracao` e `isoSemFracao` do iOS). */
private val isoComFuso: DateTimeFormatter = DateTimeFormatterBuilder()
    .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
    .optionalStart()
    .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
    .optionalEnd()
    .appendOffset("+HH:MM", "Z")
    .toFormatter()
    .withResolverStyle(ResolverStyle.STRICT)

/** Sem fuso, lido como UTC (`utcSemFuso` do iOS: `yyyy-MM-dd'T'HH:mm:ss`). */
private val utcSemFuso: DateTimeFormatter = DateTimeFormatter
    .ofPattern("uuuu-MM-dd'T'HH:mm:ss")
    .withResolverStyle(ResolverStyle.STRICT)

/** Os três formatos que o servidor manda, na ordem do decoder do iOS; `null` se nenhum serve. */
fun lerDataDaAPI(texto: String): Instant? {
    try {
        return OffsetDateTime.parse(texto, isoComFuso).toInstant()
    } catch (e: DateTimeParseException) {
        // não é ISO com fuso: tenta o sem fuso
    }
    return try {
        LocalDateTime.parse(texto, utcSemFuso).toInstant(ZoneOffset.UTC)
    } catch (e: DateTimeParseException) {
        null
    }
}

/**
 * Datas da API: lê os três formatos de [lerDataDaAPI] (outro formato lança
 * [SerializationException], como o `DecodingError` do iOS) e escreve ISO 8601
 * em UTC sem fração (o `.iso8601` do `encoder` do iOS). Uso:
 * `@Serializable(with = DataDaAPI::class) val data: Instant`.
 */
object DataDaAPI : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.network.DataDaAPI", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): Instant {
        val texto = decoder.decodeString()
        return lerDataDaAPI(texto) ?: throw SerializationException("Data inválida: $texto")
    }

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(DateTimeFormatter.ISO_INSTANT.format(value.truncatedTo(ChronoUnit.SECONDS)))
    }
}
