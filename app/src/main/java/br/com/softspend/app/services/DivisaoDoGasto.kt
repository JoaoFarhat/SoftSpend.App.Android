package br.com.softspend.app.services

import br.com.softspend.app.network.DecimalDaAPI
import br.com.softspend.app.tema.formatarBRL
import java.math.BigDecimal
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.decodeFromJsonElement

// `Services/DivisaoDoGasto.swift` do iOS: só as contas da divisão da viagem,
// sem banco nem tela. O JSON é o do servidor (`ciclos.participantes` e
// `gastos.divisao`); a partilha em si fica no `AcertoViagem`.

/**
 * Pessoa da viagem além do dono, no JSON de `ciclos.participantes` do
 * servidor (`{"id": "ana", "nome": "Ana"}`). O dono não entra nesta lista:
 * na divisão ele é sempre o id reservado `eu`.
 */
@Serializable
data class Participante(
    val id: String,
    val nome: String,
)

/**
 * Divisão de um gasto no JSON de `gastos.divisao` do servidor:
 * `{pago_por, modo: "igual"|"valores", entre: [ids], partes: {id: valor}}`.
 * `partes` só existe no modo `valores`; no modo `igual` a conta é refeita a
 * cada leitura, porque o resto dos centavos depende da ordem do grupo.
 */
@Serializable(with = SerializadorDivisaoDoGasto::class)
data class DivisaoDoGasto(
    val pagoPor: String,
    val modo: Modo,
    val entre: List<String>,
    val partes: Map<String, BigDecimal>? = null,
) {
    /** O texto do modo no JSON do servidor. */
    enum class Modo(val valor: String) {
        IGUAL("igual"),
        VALORES("valores"),
    }
}

/**
 * JSON da [DivisaoDoGasto]. A leitura aceita `partes` em número ou texto (o
 * servidor pode serializar decimal das duas formas) e recusa valor que não é
 * decimal. A escrita nunca manda `partes` no modo `igual` — mesmo se um
 * objeto montado à mão tiver algo nela.
 */
object SerializadorDivisaoDoGasto : KSerializer<DivisaoDoGasto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("br.com.softspend.app.services.DivisaoDoGasto") {
        element("pago_por", String.serializer().descriptor)
        element("modo", String.serializer().descriptor)
        element("entre", ListSerializer(String.serializer()).descriptor)
        element("partes", MapSerializer(String.serializer(), DecimalDaAPI).descriptor, isOptional = true)
    }

    private fun erroDeJson(trecho: String): Nothing =
        throw SerializationException("DivisaoDoGasto inválida: $trecho")

    override fun deserialize(decoder: Decoder): DivisaoDoGasto {
        if (decoder !is JsonDecoder) erroDeJson("só pode ser lida de JSON")
        val objeto = decoder.decodeJsonElement() as? JsonObject ?: erroDeJson("esperava um objeto")

        fun textoObrigatorio(chave: String): String {
            val primitivo = objeto[chave] as? JsonPrimitive ?: erroDeJson("$chave ausente")
            if (!primitivo.isString) erroDeJson("$chave deve ser texto")
            return primitivo.content
        }

        val pagoPor = textoObrigatorio("pago_por")
        val modoTexto = textoObrigatorio("modo")
        val modo = DivisaoDoGasto.Modo.entries.firstOrNull { it.valor == modoTexto }
            ?: erroDeJson("modo deve ser igual ou valores")

        val entreJson = objeto["entre"] as? JsonArray ?: erroDeJson("entre deve ser uma lista")
        val entre = entreJson.map { elemento ->
            val primitivo = elemento as? JsonPrimitive ?: erroDeJson("entre deve ter só textos")
            if (!primitivo.isString) erroDeJson("entre deve ter só textos")
            primitivo.content
        }

        val partes = when (val elementoPartes = objeto["partes"]) {
            null, JsonNull -> null
            is JsonObject -> elementoPartes.mapValues { (_, elemento) ->
                decoder.json.decodeFromJsonElement(DecimalDaAPI, elemento)
            }
            else -> erroDeJson("partes deve ser um objeto")
        }

        return DivisaoDoGasto(pagoPor = pagoPor, modo = modo, entre = entre, partes = partes)
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: DivisaoDoGasto) {
        if (encoder !is JsonEncoder) erroDeJson("só pode ser escrita em JSON")
        val conteudo = linkedMapOf<String, JsonElement>(
            "pago_por" to JsonPrimitive(value.pagoPor),
            "modo" to JsonPrimitive(value.modo.valor),
            "entre" to JsonArray(value.entre.map { JsonPrimitive(it) }),
        )
        if (value.modo == DivisaoDoGasto.Modo.VALORES) {
            value.partes?.let { partes ->
                conteudo["partes"] = JsonObject(
                    partes.mapValues { (_, parte) -> JsonUnquotedLiteral(parte.toPlainString()) }
                )
            }
        }
        encoder.encodeJsonElement(JsonObject(conteudo))
    }
}

/**
 * Monta o acerto da viagem a partir das divisões gravadas nos gastos. Só
 * cálculo puro sobre [BigDecimal], sem banco nem tela; a divisão em si fica
 * no [AcertoViagem], que aqui ganha a ordem do grupo e a tolerância a gastos
 * com pendência (eles viram "a refazer" em vez de derrubar o acerto inteiro).
 */
object AcertoDaViagem {
    /** Id reservado ao dono da viagem no JSON da divisão. */
    const val idDono = "eu"

    /** Nome do dono na lista do grupo e no texto compartilhado. */
    const val nomeDono = "Você"

    /** O gasto como o cálculo precisa dele, já desligado do banco. */
    data class Gasto(
        val id: UUID,
        val titulo: String,
        /** Valor do gasto em reais (já convertido, quando em outra moeda). */
        val valor: BigDecimal,
        val divisao: DivisaoDoGasto?,
    )

    /** Saldo de uma pessoa do grupo: positivo é a receber, negativo a pagar. */
    data class Saldo(
        val id: String,
        val nome: String,
        val saldo: BigDecimal,
    )

    /**
     * O acerto montado. [saldos] segue sempre a ordem do grupo ("Você" e
     * depois os participantes na ordem gravada); [suaPartePorGasto] tem uma
     * entrada para cada gasto que entrou no acerto, mesmo quando a parte de
     * "eu" é zero. Gastos cuja divisão não fecha ficam fora das duas contas
     * e aparecem em [aRefazer], na ordem recebida.
     */
    data class Resultado(
        val saldos: List<Saldo>,
        val transferencias: List<AcertoViagem.Transferencia>,
        val suaPartePorGasto: Map<UUID, BigDecimal>,
        val aRefazer: List<Gasto>,
    ) {
        /**
         * Texto do botão "Compartilhar": uma linha por transferência, com
         * nomes em vez de ids e valores em pt-BR.
         * Ex.: `Acerto da viagem Praia\nBeto paga R$ 40,00 a Ana`.
         */
        fun textoCompartilhar(titulo: String): String {
            val nomes = saldos.associate { it.id to it.nome }
            fun nome(id: String, noInicioDaFrase: Boolean): String {
                val nome = nomes[id] ?: id
                return if (id == idDono && !noInicioDaFrase) nome.lowercase() else nome
            }

            val linhas = mutableListOf("Acerto da viagem $titulo")
            for (transferencia in transferencias) {
                val de = nome(transferencia.de, noInicioDaFrase = true)
                val para = nome(transferencia.para, noInicioDaFrase = false)
                linhas.add("$de paga ${formatarBRL(transferencia.valor)} a $para")
            }
            return linhas.joinToString("\n")
        }
    }

    /**
     * Junta as divisões válidas e calcula o acerto. Um gasto sem `divisao`
     * é só do dono: foi pago por "eu" e consumido por "eu" inteiro. Um gasto
     * cuja divisão menciona alguém de fora do grupo, tem `entre` vazio, traz
     * `partes` no modo errado ou tem valores que não somam o `valor` vai para
     * `aRefazer` e não entra no acerto — os demais continuam fechando.
     */
    fun montar(participantes: List<Participante>, gastos: List<Gasto>): Resultado {
        val grupo = grupoOrdenado(participantes)
        val saldosPorId = LinkedHashMap<String, BigDecimal>()
        val suaParte = LinkedHashMap<UUID, BigDecimal>()
        val refazer = ArrayList<Gasto>()

        for (gasto in gastos) {
            val dividido: AcertoViagem.GastoDividido
            val divisao = gasto.divisao
            if (divisao != null) {
                val partes = partesValidas(divisao, valor = gasto.valor, grupo = grupo)
                if (partes == null) {
                    refazer.add(gasto)
                    continue
                }
                dividido = AcertoViagem.GastoDividido(
                    valor = gasto.valor,
                    pagoPor = divisao.pagoPor,
                    partes = partes,
                )
            } else {
                dividido = AcertoViagem.GastoDividido(
                    valor = gasto.valor,
                    pagoPor = idDono,
                    partes = mapOf(idDono to gasto.valor),
                )
            }

            // Cada gasto fecha a própria conta antes de entrar no total. Se
            // uma divisão inconsistente passar pela validação, só ela vira
            // pendência — nunca zera o acerto dos demais em silêncio.
            try {
                val parcial = AcertoViagem.saldos(listOf(dividido))
                for ((id, saldo) in parcial) {
                    saldosPorId[id] = (saldosPorId[id] ?: BigDecimal.ZERO).add(saldo)
                }
                suaParte[gasto.id] = dividido.partes[idDono] ?: BigDecimal.ZERO
            } catch (e: ErroAcerto.PartesNaoSomamValor) {
                refazer.add(gasto)
            }
        }

        val saldos = grupo.map { pessoa ->
            Saldo(id = pessoa.id, nome = pessoa.nome, saldo = saldosPorId[pessoa.id] ?: BigDecimal.ZERO)
        }
        return Resultado(
            saldos = saldos,
            transferencias = AcertoViagem.acerto(saldosPorId),
            suaPartePorGasto = suaParte,
            aRefazer = refazer,
        )
    }

    /** "Você" primeiro e os participantes na ordem gravada. Id repetido (ou
     *  o reservado "eu") vale uma vez só, como na divisão em partes iguais. */
    private fun grupoOrdenado(participantes: List<Participante>): List<Participante> {
        val grupo = ArrayList<Participante>()
        val vistos = HashSet<String>()
        grupo.add(Participante(id = idDono, nome = nomeDono))
        vistos.add(idDono)
        for (participante in participantes) {
            if (participante.id.isEmpty() || !vistos.add(participante.id)) continue
            grupo.add(participante)
        }
        return grupo
    }

    /**
     * As partes exatas de uma divisão válida, ou `null` quando ela vira
     * pendência. No modo `igual` os ids de `entre` são postos na ordem do
     * grupo antes de chamar [AcertoViagem.dividirIgual] — é essa ordem (não
     * a do JSON) que recebe os centavos do resto.
     */
    private fun partesValidas(
        divisao: DivisaoDoGasto,
        valor: BigDecimal,
        grupo: List<Participante>,
    ): Map<String, BigDecimal>? {
        val idsDoGrupo = grupo.map { it.id }.toSet()
        if (divisao.pagoPor !in idsDoGrupo ||
            divisao.entre.isEmpty() ||
            divisao.entre.any { it !in idsDoGrupo }
        ) {
            return null
        }

        return when (divisao.modo) {
            DivisaoDoGasto.Modo.IGUAL -> {
                if (divisao.partes != null) return null
                val idsEntre = divisao.entre.toSet()
                val emOrdemDoGrupo = grupo.filter { it.id in idsEntre }.map { it.id }
                if (emOrdemDoGrupo.size != idsEntre.size) return null
                val partes = AcertoViagem.dividirIgual(valor, emOrdemDoGrupo)
                // `dividirIgual` arredonda a centavos antes de dividir. Um valor
                // com sub-centavo (10,005) não fecha mais ao somar as partes e
                // precisa virar pendência, nunca um acerto arredondado em segredo.
                if (soma(partes.values).compareTo(valor) != 0) return null
                partes
            }

            DivisaoDoGasto.Modo.VALORES -> {
                val partes = divisao.partes ?: return null
                if (partes.keys != divisao.entre.toSet() ||
                    partes.keys.any { it !in idsDoGrupo } ||
                    partes.values.any { it < BigDecimal.ZERO } ||
                    soma(partes.values).compareTo(valor) != 0
                ) {
                    return null
                }
                partes
            }
        }
    }

    private fun soma(partes: Collection<BigDecimal>): BigDecimal =
        partes.fold(BigDecimal.ZERO) { acc, parte -> acc.add(parte) }
}
