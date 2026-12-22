package br.com.softspend.app.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * O gasto (`GastosDia` do iOS), tabela `gasto` (docs/sync-android.md §2.4).
 *
 * - [diaId]: chave estrangeira para `dia.id` com `ON DELETE CASCADE`.
 * - [categoriaRaw]: o texto cru da coluna `categoria`; [categoria] lê sem
 *   quebrar (desconhecida vira [Categoria.OUTROS]) e o texto original não se
 *   perde ao regravar a linha.
 * - Comprovante: [comprovanteDataCriptografado] guarda só o **ponteiro** (16
 *   bytes de um UUID por anexo) do arquivo cifrado em
 *   `noBackupFilesDir/comprovantes/<userId>/` (docs/comprovante-android.md D1:
 *   a nota no BLOB passaria da janela de 2 MB do `CursorWindow`). O
 *   [ComprovanteCifrado] compara pelo conteúdo, então o `equals` do
 *   `data class` funciona (um `ByteArray` solto compararia a referência).
 * - Open Finance: vêm na resposta do servidor (`copiarOpenFinance`, fase 3b).
 * - Moeda ([moedaOriginal] em ISO 4217, [valorOriginal] nela e a [cotacao]
 *   usada para chegar ao [valor] em reais): `null` no gasto em reais. Sobem no
 *   POST/PUT (sempre as três chaves) e voltam na leitura do servidor.
 * - Quem pagou ([pagoPor], texto cru do `pago_por`; [quemPagou] lê sem
 *   quebrar): `null` = não informado. [pagoPorMexido] diz que a pessoa mexeu
 *   na marca desde o último envio — só então o `PUT` leva a chave `pago_por`
 *   (sem ela, o servidor mantém a gravada). Volta a `false` quando o envio
 *   dá certo sem mudança no meio.
 */
@Entity(
    tableName = "gasto",
    foreignKeys = [
        ForeignKey(
            entity = DiaSoftex::class,
            parentColumns = ["id"],
            childColumns = ["diaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["diaId"]),
        Index(value = ["clientId"]),
        Index(value = ["backendId"]),
        Index(value = ["criadoEm"]),
    ],
)
data class GastosDia(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val diaId: UUID,
    val clientId: String = UUID.randomUUID().toString(),
    val backendId: Long? = null,
    val valor: BigDecimal,
    val titulo: String,
    @ColumnInfo(name = "categoria") val categoriaRaw: String,

    val comprovanteUrl: String? = null,
    val comprovanteDataCriptografado: ComprovanteCifrado? = null,
    @ColumnInfo(defaultValue = "0") val comprovanteParaRemover: Boolean = false,
    @ColumnInfo(defaultValue = MIME_PADRAO) val comprovanteMime: String = MIME_PADRAO,

    @ColumnInfo(defaultValue = SYNC_STATUS_PADRAO) val syncStatusRaw: String = SYNC_STATUS_PADRAO,
    val syncError: String? = null,
    @ColumnInfo(defaultValue = "0") val tentativas: Int = 0,
    val proximaTentativaEm: Instant? = null,
    val criadoEm: Instant = agoraNoBanco(),
    val atualizadoEm: Instant = criadoEm,
    val deletadoEm: Instant? = null,

    @ColumnInfo(defaultValue = OPEN_FINANCE_STATUS_PADRAO) val openFinanceStatusRaw: String = OPEN_FINANCE_STATUS_PADRAO,
    val openFinanceMatchBackendId: Long? = null,
    val openFinanceTransactionBackendId: Long? = null,
    val openFinanceProviderTransactionId: String? = null,
    val openFinanceTransactionDescription: String? = null,
    val openFinanceTransactionAmount: BigDecimal? = null,
    val openFinanceTransactionDate: Instant? = null,
    val openFinanceMatchScore: Int? = null,
    @ColumnInfo(defaultValue = "0") val openFinanceMatchConfirmed: Boolean = false,

    val moedaOriginal: String? = null,
    val valorOriginal: BigDecimal? = null,
    val cotacao: BigDecimal? = null,

    val pagoPor: String? = null,
    @ColumnInfo(defaultValue = "0") val pagoPorMexido: Boolean = false,

    /** Id da conta que lançou (viagem compartilhada, só leitura); `null` = do dono ou ainda não enviado. */
    val lancadoPor: String? = null,
) {
    /** Cria com a categoria do enum (o caso de sempre). */
    @Ignore
    constructor(
        diaId: UUID,
        valor: BigDecimal,
        titulo: String,
        categoria: Categoria,
        id: UUID = UUID.randomUUID(),
        clientId: String = UUID.randomUUID().toString(),
        criadoEm: Instant = agoraNoBanco(),
    ) : this(
        id = id,
        diaId = diaId,
        clientId = clientId,
        valor = valor,
        titulo = titulo,
        categoriaRaw = categoria.valorServidor,
        criadoEm = criadoEm,
    )

    /** A categoria lida sem quebrar: texto desconhecido vira [Categoria.OUTROS]. */
    val categoria: Categoria get() = Categoria.deValorServidor(categoriaRaw) ?: Categoria.OUTROS

    /** O status lido sem quebrar: texto desconhecido vira `pending` (como no iOS). */
    val syncStatus: SyncStatus get() = SyncStatus.deValor(syncStatusRaw) ?: SyncStatus.PENDING

    /** O status do Open Finance lido sem quebrar: desconhecido vira `PENDENTE` (como no iOS). */
    val openFinanceStatus: OpenFinanceMatchStatus
        get() = OpenFinanceMatchStatus.deValor(openFinanceStatusRaw) ?: OpenFinanceMatchStatus.PENDENTE

    /** Quem pagou, lido sem quebrar: `null` ou texto desconhecido = não informado (o texto cru fica na coluna). */
    val quemPagou: QuemPagou? get() = QuemPagou.deValorServidor(pagoPor)

    companion object {
        const val MIME_PADRAO = "image/jpeg"
        const val OPEN_FINANCE_STATUS_PADRAO = "PENDENTE"
    }
}

/** A moeda na edição do gasto (o `MoedaDoGasto` do iOS). */
sealed interface MoedaDoGasto {
    /** O gasto com a moeda aplicada (sem mexer no resto). */
    fun aplicar(gasto: GastosDia): GastosDia

    /**
     * Não informado (o padrão): fica a moeda, o valor original e a cotação que
     * o gasto já tem, e o `PUT` os reenvia. A tela de edição de hoje não
     * conhece moeda e não pode voltar para reais um gasto em euros.
     */
    data object Manter : MoedaDoGasto {
        override fun aplicar(gasto: GastosDia) = gasto
    }

    /** Gasto em reais: limpa os três (o `PUT` manda `null` nas três chaves). */
    data object Reais : MoedaDoGasto {
        override fun aplicar(gasto: GastosDia) = gasto.copy(moedaOriginal = null, valorOriginal = null, cotacao = null)
    }

    /** Gasto em outra [moeda] (ISO 4217), com o [valor] nela e a [cotacao] usada. */
    data class Definir(val moeda: String, val valor: BigDecimal, val cotacao: BigDecimal) : MoedaDoGasto {
        override fun aplicar(gasto: GastosDia) = gasto.copy(moedaOriginal = moeda, valorOriginal = valor, cotacao = cotacao)
    }
}

/**
 * Os bytes do comprovante cifrado (coluna BLOB). Embrulho com `equals` e
 * `hashCode` pelo conteúdo (`contentEquals`) — é o que a "foto" do sync
 * (fase 3b) compara — e um `toString` que não despeja os bytes em log.
 */
class ComprovanteCifrado(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ComprovanteCifrado && bytes.contentEquals(other.bytes))

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "ComprovanteCifrado(${bytes.size} bytes)"
}
