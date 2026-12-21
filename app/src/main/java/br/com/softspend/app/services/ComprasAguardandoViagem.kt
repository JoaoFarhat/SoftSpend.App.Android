package br.com.softspend.app.services

import android.util.Log
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.network.DataDaAPI
import br.com.softspend.app.network.gravarArquivoAtomico
import br.com.softspend.app.network.jsonDaAPI
import java.io.File
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

// `Services/ComprasAguardandoViagem.swift` do iOS (§10.1 de
// docs/comprovante-android.md): a fila "sem viagem" das compras que chegam
// sem viagem aberta. Fica num JSON em `noBackupFilesDir/` — fora do Room de
// propósito: mexer numa entidade exigiria schema novo e migração, custo e
// risco grandes para uma lista pequena e passageira.

/**
 * Compra que chegou sem viagem aberta. Fica na fila até o usuário lançar numa
 * viagem ou descartar; nunca sai sozinha por tempo. O `valor` vai para o JSON
 * como **texto** (`"43.10"`), nunca número — ponto flutuante não perde casa.
 */
@Serializable
data class CompraAguardandoViagem(
    @Serializable(with = UuidDaFila::class) val id: UUID,
    val userId: String,
    @Serializable(with = DecimalDaFila::class) val valor: BigDecimal,
    val estabelecimento: String,
    val cartao: String? = null,
    @Serializable(with = CategoriaDaFila::class) val categoria: Categoria,
    @Serializable(with = DataDaAPI::class) val recebidaEm: Instant,
)

/** UUID como texto (`"3f7c…"`), no formato que o iOS grava. */
private object UuidDaFila : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.services.UuidDaFila", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): UUID =
        try {
            UUID.fromString(decoder.decodeString())
        } catch (e: IllegalArgumentException) {
            throw SerializationException("UUID inválido", e)
        }
    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())
}

/** [BigDecimal] como texto no JSON (§10.1); na leitura aceita também número solto. */
private object DecimalDaFila : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.services.DecimalDaFila", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): BigDecimal {
        val texto = if (decoder is JsonDecoder) {
            (decoder.decodeJsonElement() as? JsonPrimitive)?.content
                ?: throw SerializationException("Decimal inválido")
        } else {
            decoder.decodeString()
        }
        return try {
            BigDecimal(texto.trim())
        } catch (e: NumberFormatException) {
            throw SerializationException("Decimal inválido: $texto")
        }
    }
    override fun serialize(encoder: Encoder, value: BigDecimal) = encoder.encodeString(value.toPlainString())
}

/** [Categoria] pelo `valorServidor`; desconhecido não decodifica (o arquivo vai para a quarentena). */
private object CategoriaDaFila : KSerializer<Categoria> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("br.com.softspend.app.services.CategoriaDaFila", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): Categoria =
        Categoria.deValorServidor(decoder.decodeString())
            ?: throw SerializationException("Categoria desconhecida")
    override fun serialize(encoder: Encoder, value: Categoria) = encoder.encodeString(value.valorServidor)
}

/**
 * O que o Início e o "Lançar" precisam da fila "sem viagem". A implementação
 * de produção é o arquivo JSON [ComprasAguardandoViagem]; os testes usam uma
 * fila falsa em memória.
 */
interface FilaDeComprasAguardandoViagem {
    /**
     * Itens do usuário, na ordem da fila (quem mostra ordena por `recebidaEm`).
     * Arquivo ausente devolve lista vazia; JSON corrompido vai para a quarentena
     * e devolve lista vazia. Arquivo que existe mas não lê lança — quem chama
     * avisa em vez de mostrar uma fila vazia que não é verdade.
     */
    fun ler(userId: String): List<CompraAguardandoViagem>

    /**
     * O [id] ainda está na fila? Arquivo ausente devolve `false`; JSON
     * corrompido vai para a quarentena e devolve `false`. Arquivo que existe
     * mas não lê lança — quem chama avisa em vez de tratar a compra como se
     * já tivesse saído da fila.
     */
    fun contem(id: UUID): Boolean

    /** Guarda a compra e lança quando a gravação falha. */
    fun adicionar(compra: CompraAguardandoViagem)

    /** Tira o item da fila e devolve se ele existia e saiu de verdade. */
    fun remover(id: UUID): Boolean
}

/**
 * A fila é um arquivo JSON (`noBackupFilesDir/compras-aguardando-viagem.json`)
 * com escrita atômica pelo [gravarArquivoAtomico] do cofre.
 *
 * - Arquivo ausente lê como lista vazia, sem derrubar o app. Arquivo
 *   corrompido (JSON que não decodifica) é movido para
 *   `<nome>.corrompido-<data>-<uuid>` ([QuarentenaArquivo], poda nas 5 mais
 *   novas) e lê como lista vazia — sobrescrever direto perderia os itens de
 *   todos os usuários.
 * - Arquivo que existe mas não lê (permissão, I/O) faz [ler] e [contem]
 *   lançarem e [adicionar]/[remover] abortarem: ler como vazio deixaria a
 *   tela esconder a fila ou a gravação apagar a fila inteira.
 * - Toda leitura e gravação passa por [trava]: [adicionar]/[remover] leem e
 *   regravam o arquivo inteiro e, sem serializar, duas escritas juntas
 *   perderiam itens.
 * - Teto de [TETO_POR_USUARIO] por usuário; passando, a mais antiga
 *   (`recebidaEm`) sai. Tudo filtra por `userId`: itens de outro usuário
 *   ficam no arquivo, intocados e escondidos.
 */
class ComprasAguardandoViagem(
    private val arquivo: File,
    private val registrar: (String) -> Unit = { Log.w(TAG, it) },
    /** O carimbo da quarentena (o teste fixa para provar a unicidade do nome). */
    private val agora: () -> Instant = { Instant.now() },
) : FilaDeComprasAguardandoViagem {

    /** Serializa ler+regravar o arquivo inteiro. */
    private val trava = Any()

    /**
     * Itens do usuário, na ordem do arquivo (quem mostra ordena por
     * `recebidaEm`). Arquivo que existe mas não lê **lança** — o Início mostra
     * a falha com "Tentar de novo" e o registro rápido desiste de gravar.
     */
    override fun ler(userId: String): List<CompraAguardandoViagem> = synchronized(trava) {
        try {
            todasTrancado().filter { it.userId == userId }
        } catch (e: Exception) {
            registrar("Não leu a fila: ${e::class.simpleName}")
            throw e
        }
    }

    /**
     * Todos os itens, de todos os usuários. Versão tolerante para a limpeza e
     * os testes: uma falha vira lista vazia no log, nunca exceção. Quem decide
     * pela pessoa (o Início, o registro rápido) usa [ler], que lança.
     */
    fun todas(): List<CompraAguardandoViagem> = synchronized(trava) {
        try {
            todasTrancado()
        } catch (e: Exception) {
            registrar("Não leu a fila: ${e::class.simpleName}")
            emptyList()
        }
    }

    /**
     * O [id] ainda está na fila? Conferido antes do "Lançar" gravar: a lista
     * da folha é uma cópia e um toque duplo lançaria a mesma compra duas
     * vezes. Arquivo ausente (ou corrompido, movido para a quarentena)
     * devolve `false`; arquivo que existe mas não lê **lança** — engolir a
     * falha faria o `lancar` sair calado, como se a compra já tivesse saído
     * da fila.
     */
    override fun contem(id: UUID): Boolean = synchronized(trava) {
        todasTrancado().any { it.id == id }
    }

    /** Guarda a compra e **lança** quando a gravação falha — quem chama (a
     *  fase 6) responde "lance no app" em vez de "guardado" com a compra
     *  perdida. */
    override fun adicionar(compra: CompraAguardandoViagem) {
        synchronized(trava) {
            val lista = todasTrancado().toMutableList()
            lista.add(compra)

            val doUsuario = lista.filter { it.userId == compra.userId }
            val excedente = doUsuario.size - TETO_POR_USUARIO
            if (excedente > 0) {
                val maisAntigas = doUsuario.sortedBy { it.recebidaEm }.take(excedente).mapTo(HashSet()) { it.id }
                lista.removeAll { it.id in maisAntigas }
            }

            gravar(lista)
        }
    }

    /**
     * Tira o item da fila e devolve se ele existia e saiu de verdade do
     * arquivo. Id ausente, falha na leitura ou na gravação devolvem `false`
     * (a falha sai no log) e nada é regravado — o usuário pode tentar de
     * novo; nunca some compra sem querer (nem grava uma lista "vazia" por
     * cima de um arquivo ilegível). Quem precisa saber se a compra ficou
     * para trás (o `lancar`, o `apagarDadosLocais`) olha o retorno; quem só
     * descarta ignora.
     */
    override fun remover(id: UUID): Boolean = synchronized(trava) {
        val lista = try {
            todasTrancado()
        } catch (e: Exception) {
            registrar("Não leu a fila para remover: ${e::class.simpleName}")
            return@synchronized false
        }
        val restantes = lista.filterNot { it.id == id }
        if (restantes.size == lista.size) return@synchronized false
        try {
            gravar(restantes)
            true
        } catch (e: Exception) {
            registrar("Não gravou a fila depois de remover: ${e::class.simpleName}")
            false
        }
    }

    /**
     * Tira da fila todos os itens do [userId] — excluir a conta apaga os dados
     * locais dela (`apagarDadosLocais`). Os de outros usuários ficam. Mesmas
     * regras de falha do [remover]: devolve `false` e deixa o arquivo como
     * está (nada para tirar já conta como `true`).
     */
    fun removerTodos(userId: String): Boolean = synchronized(trava) {
        val lista = try {
            todasTrancado()
        } catch (e: Exception) {
            registrar("Não leu a fila para remover todos: ${e::class.simpleName}")
            return@synchronized false
        }
        val restantes = lista.filter { it.userId != userId }
        if (restantes.size == lista.size) return@synchronized true
        try {
            gravar(restantes)
            true
        } catch (e: Exception) {
            registrar("Não gravou a fila depois de remover todos: ${e::class.simpleName}")
            false
        }
    }

    // MARK: - Arquivo (sempre chamado sob `trava`)

    /**
     * Lê o arquivo. Ausente lê como lista vazia. Corrompido (JSON que não
     * decodifica) é movido para `….corrompido-<data>-<uuid>` e lê como vazio.
     * Arquivo que existe mas não lê **lança**: tratar como vazio deixaria
     * `adicionar`/`remover` regravarem `[]` por cima e a fila se perderia.
     */
    private fun todasTrancado(): List<CompraAguardandoViagem> {
        val dados = try {
            arquivo.readBytes()
        } catch (e: Exception) {
            if (!arquivo.exists()) return emptyList()
            throw e
        }
        return try {
            jsonDaAPI.decodeFromString<List<CompraAguardandoViagem>>(dados.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            quarentenar()
            emptyList()
        }
    }

    /**
     * Move o arquivo ilegível para `<nome>.corrompido-<data>-<uuid>` e poda as
     * cópias além das mais novas. Se o move falha, lança — o arquivo ruim não
     * pode ficar para ser sobrescrito na próxima gravação.
     */
    private fun quarentenar() {
        val copia = QuarentenaArquivo.destino(para = arquivo, agora = agora())
        try {
            Files.move(arquivo.toPath(), copia.toPath())
            registrar("Fila corrompida movida para ${copia.name}")
        } catch (e: Exception) {
            registrar("Fila corrompida; não deu para mover: ${e::class.simpleName}")
            throw e
        }
        QuarentenaArquivo.podar(de = arquivo)
    }

    private fun gravar(lista: List<CompraAguardandoViagem>) {
        val dados = jsonDaAPI.encodeToString(lista).toByteArray(Charsets.UTF_8)
        gravarArquivoAtomico(arquivo.absoluteFile.parentFile!!, arquivo.name, dados)
    }

    companion object {
        const val NOME_ARQUIVO = "compras-aguardando-viagem.json"

        /** Teto de itens por usuário; passando, a mais antiga sai. */
        const val TETO_POR_USUARIO = 50

        private const val TAG = "ComprasAguardandoViagem"

        /** `removerTodos` sem abrir a fila do usuário (o `apagarDadosLocais`,
         *  como o `NotasCifradas.apagarDoUsuario`). [raiz] é o
         *  `noBackupFilesDir`. `false` quando a fila não leu ou não gravou. */
        fun removerDoUsuario(raiz: File, userId: String): Boolean =
            ComprasAguardandoViagem(File(raiz, NOME_ARQUIVO)).removerTodos(userId)
    }
}
