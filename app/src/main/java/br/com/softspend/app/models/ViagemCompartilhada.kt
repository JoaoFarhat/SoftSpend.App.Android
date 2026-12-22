package br.com.softspend.app.models

import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.lerDataDaAPI
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// A viagem compartilhada (docs/viagem-compartilhada-android.md; regra 8 do
// `docs/viagem-compartilhada.md` do servidor): o papel de quem está logado na
// viagem, quem participa dela e o convite.

/** O papel de quem está logado numa viagem (o `papel` do `CicloResponse`). */
object PapelNaViagem {
    /** Criou a viagem: faz tudo. Padrão de viagem antiga e de resposta sem o campo. */
    const val DONO = "dono"

    /** Entrou por convite: lança, edita e apaga gastos; não mexe na viagem nem nos dias. */
    const val CONVIDADO = "convidado"

    /** Só "convidado" é convidado: ausente, nulo ou texto desconhecido vira [DONO]. */
    fun normalizar(texto: String?): String = if (texto == CONVIDADO) CONVIDADO else DONO
}

/**
 * Quem participa da viagem, como o aparelho guarda (coluna `ciclo.membros`,
 * só leitura): o id e o nome de usuário da conta — nunca o e-mail —, o
 * [papel] dela e quando entrou ([entrouEm] `null` no dono).
 */
data class MembroDaViagem(
    val id: String,
    val username: String,
    val papel: String,
    val entrouEm: Instant? = null,
)

/**
 * Um participante na resposta do servidor (`ParticipanteResponse`). Lido
 * pelo [MembrosDaAPI], que pula o item ilegível em vez de derrubar a lista.
 */
data class MembroResponse(
    val id: String,
    val username: String,
    val papel: String,
    val entrouEm: Instant? = null,
) {
    fun paraMembro() = MembroDaViagem(id = id, username = username, papel = PapelNaViagem.normalizar(papel), entrouEm = entrouEm)

    companion object {
        /** Um item da lista; `null` se não tem `id` e `username` em texto. */
        internal fun ler(elemento: kotlinx.serialization.json.JsonElement): MembroResponse? {
            val objeto = elemento as? JsonObject ?: return null
            fun texto(chave: String) = (objeto[chave] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = texto("id") ?: return null
            val username = texto("username") ?: return null
            return MembroResponse(
                id = id,
                username = username,
                papel = PapelNaViagem.normalizar(texto("papel")),
                entrouEm = texto("entrou_em")?.let(::lerDataDaAPI),
            )
        }
    }
}

/**
 * A lista `membros` da viagem (ou a resposta de `GET /ciclos/{id}/participantes`),
 * tolerante: não lista (ou `null`) vira `null` — "não carregado", nunca "sem
 * membros" —, e um item ilegível sai da lista sem derrubar a viagem.
 */
object MembrosDaAPI : KSerializer<List<MembroResponse>?> {
    @OptIn(ExperimentalSerializationApi::class)
    override val descriptor: SerialDescriptor =
        ListSerializer(MembroGravado.serializer()).nullable.descriptor

    override fun deserialize(decoder: Decoder): List<MembroResponse>? {
        val json = decoder as? JsonDecoder ?: return null
        val lista = json.decodeJsonElement() as? JsonArray ?: return null
        return lista.mapNotNull(MembroResponse::ler)
    }

    /** Só os testes escrevem: o mesmo formato do servidor (data em ISO 8601). */
    override fun serialize(encoder: Encoder, value: List<MembroResponse>?) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("Os membros só saem em JSON")
        if (value == null) {
            json.encodeJsonElement(JsonNull)
            return
        }
        json.encodeJsonElement(
            JsonArray(
                value.map { membro ->
                    buildJsonObject {
                        put("id", membro.id)
                        put("username", membro.username)
                        put("papel", membro.papel)
                        membro.entrouEm?.let { put("entrou_em", DateTimeFormatter.ISO_INSTANT.format(it)) }
                    }
                },
            ),
        )
    }
}

/** `POST /ciclos/{id}/convites`: o código que o dono compartilha e quando ele vence. */
@Serializable
data class ConviteResponse(
    val codigo: String,
    @SerialName("expira_em") @Serializable(with = DataDaAPI::class) val expiraEm: Instant,
) {
    /** O código é segredo de quem convida: nunca no log. */
    override fun toString(): String = "ConviteResponse(***)"
}

/** `POST /convites/aceitar`. */
@Serializable
data class AceitarConviteRequest(val codigo: String) {
    override fun toString(): String = "AceitarConviteRequest(***)"
}

/**
 * O formato da coluna `ciclo.membros` (TEXT com um JSON): a data de entrada em
 * milissegundos UTC. Também é o formato que o [MembrosDaAPI] escreve nos testes.
 */
@Serializable
internal data class MembroGravado(
    val id: String,
    val username: String,
    val papel: String,
    @SerialName("entrou_em") val entrouEm: Long? = null,
)

/** A coluna `ciclo.membros` ↔ lista. Texto ilegível vira lista vazia: a viagem nunca deixa de abrir por isso. */
object MembrosNoBanco {
    const val VAZIO = "[]"

    private val json = Json { ignoreUnknownKeys = true }
    private val serializador = ListSerializer(MembroGravado.serializer())

    fun paraTexto(membros: List<MembroDaViagem>): String =
        if (membros.isEmpty()) {
            VAZIO
        } else {
            json.encodeToString(serializador, membros.map { MembroGravado(it.id, it.username, it.papel, it.entrouEm?.toEpochMilli()) })
        }

    fun deTexto(texto: String?): List<MembroDaViagem> {
        if (texto.isNullOrBlank() || texto == VAZIO) return emptyList()
        return try {
            json.decodeFromString(serializador, texto).map {
                MembroDaViagem(it.id, it.username, PapelNaViagem.normalizar(it.papel), it.entrouEm?.let(Instant::ofEpochMilli))
            }
        } catch (e: IllegalArgumentException) {
            // `SerializationException` é um `IllegalArgumentException`.
            emptyList()
        }
    }
}
