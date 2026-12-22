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

// MARK: O que as telas mostram da viagem compartilhada

/**
 * A viagem tem mais alguém além do dono (ou quem está logado é convidado).
 * Viagem só do dono (`membros` vazio ou só ele) não muda nada nas telas.
 */
val Viagem.ehCompartilhada: Boolean
    get() = ehConvidado || membros.any { it.papel == PapelNaViagem.CONVIDADO }

/** Dono primeiro; depois os convidados na ordem em que entraram (empate: nome). */
fun membrosEmOrdem(membros: List<MembroDaViagem>): List<MembroDaViagem> =
    membros.sortedWith(
        compareBy<MembroDaViagem>(
            { it.papel != PapelNaViagem.DONO },
            { it.entrouEm ?: Instant.MIN },
            { it.username.lowercase() },
        ),
    )

/** "Dono" ou "Convidado", ao lado do nome na lista "Quem está na viagem". */
fun rotuloDoPapel(papel: String): String = if (papel == PapelNaViagem.DONO) "Dono" else "Convidado"

/** "Compartilhada · 3 pessoas" no cartão da lista; `null` na viagem só do dono. */
fun rotuloCompartilhada(viagem: Viagem): String? {
    if (!viagem.ehCompartilhada) return null
    val pessoas = viagem.membros.size
    return if (pessoas >= 2) "Compartilhada · $pessoas pessoas" else "Compartilhada"
}

const val LANCADO_POR_VOCE = "Lançado por você"

/**
 * "Lançado por Ana" / "Lançado por você" no Detalhe do gasto, ou `null`:
 * viagem só do dono, gasto antigo (sem `lancado_por`) ou conta que já não
 * está na lista (o nome não é conhecido). Gasto ainda não enviado
 * ([Gasto.backendId] `null`, sem `lancadoPor`) só pode ter sido lançado
 * neste aparelho, pela conta logada.
 */
fun textoLancadoPor(gasto: Gasto, viagem: Viagem, meuId: String?): String? {
    if (!viagem.ehCompartilhada) return null
    val autor = gasto.lancadoPor
        ?: return if (gasto.backendId == null) LANCADO_POR_VOCE else null
    if (meuId != null && autor == meuId) return LANCADO_POR_VOCE
    val nome = viagem.membros.firstOrNull { it.id == autor }?.username ?: return null
    return "Lançado por $nome"
}
