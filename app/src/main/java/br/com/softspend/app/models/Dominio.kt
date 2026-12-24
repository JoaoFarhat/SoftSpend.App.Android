package br.com.softspend.app.models

import br.com.softspend.app.services.DiaDoCalendario
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.services.SyncEngine
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

// Modelos de domínio imutáveis das telas (docs/telas-android.md §3): as telas
// nunca veem a entidade do Room. Dinheiro em [BigDecimal], datas de calendário
// em [LocalDate] puro, sem fuso (docs/fuso-horario.md §3).

/** `temAlteracaoLocal` do iOS (`CicloSoftex.temAlteracaoLocal`): edição ou exclusão ainda não enviada. */
fun temAlteracaoLocal(status: SyncStatus, deletadoEm: Instant?): Boolean =
    status != SyncStatus.SYNCED || deletadoEm != null

/** `temComprovanteValido` do iOS: remoção pendente já conta como "sem comprovante". */
val GastosDia.temComprovanteValido: Boolean
    get() = !comprovanteParaRemover && (comprovanteUrl != null || comprovanteDataCriptografado != null)

/** A viagem com os dias vivos e, em cada um, os gastos vivos (o `allCiclos` de tela do iOS). */
data class Viagem(
    val id: UUID,
    val backendId: Long?,
    val titulo: String,
    val valorTotal: BigDecimal,
    val gastoTotal: BigDecimal,
    val diaria: BigDecimal,
    val periodo: String,
    val criadoEm: Instant,
    val syncStatus: SyncStatus,
    val syncError: String?,
    val podeTerSidoCriadoNoServidor: Boolean,
    val dias: List<Dia>,
    /** A moeda que vem marcada ao lançar um gasto (ISO 4217; total e diária seguem em reais). */
    val moeda: String = CicloSoftex.MOEDA_PADRAO,
    /** Viagem compartilhada: o papel de quem está logado ("dono" ou "convidado"). */
    val papel: String = PapelNaViagem.DONO,
    /** Quem participa (dono primeiro); vazia na viagem nunca compartilhada. */
    val membros: List<MembroDaViagem> = emptyList(),
) {
    /** Entrou por convite: não edita nem apaga a viagem, nem muda as datas. */
    val ehConvidado: Boolean get() = papel == PapelNaViagem.CONVIDADO
}

/** Um dia da viagem com os gastos vivos. */
data class Dia(
    val id: UUID,
    val backendId: Long?,
    val data: LocalDate,
    val saldo: BigDecimal,
    val gastos: List<Gasto>,
)

/** Um gasto com o que a linha e o estado de envio precisam. */
data class Gasto(
    val id: UUID,
    val backendId: Long?,
    val diaId: UUID,
    val titulo: String,
    val valor: BigDecimal,
    val categoria: Categoria,
    val criadoEm: Instant,
    val syncStatus: SyncStatus,
    val syncError: String?,
    /** Já descontada a remoção pendente (`temComprovanteValido` do iOS). */
    val comprovanteAnexado: Boolean,
    /** `syncError` da viagem (o marcador "assinatura necessária" fica nela). */
    val syncErrorDaViagem: String?,
    /** A nota é PDF (`comprovanteEhPdf` do iOS): a miniatura do Confirmar mostra o "doc". */
    val comprovantePdf: Boolean = false,
    /** A foto enviada (o `comprovanteUrl` do iOS): o Detalhe a baixa sem token quando não há nota local. */
    val comprovanteUrl: String? = null,
    /** O ponteiro da nota cifrada no aparelho; no domínio só marca quando a nota mudou. */
    val ponteiroDoComprovante: ComprovanteCifrado? = null,
    /** Gasto em outra moeda: o código ISO, o valor nela e a cotação usada (os três ou nenhum). */
    val moedaOriginal: String? = null,
    val valorOriginal: BigDecimal? = null,
    val cotacao: BigDecimal? = null,
    /** Id da conta que lançou (viagem compartilhada); `null` = do dono ou ainda não enviado. */
    val lancadoPor: String? = null,
    /** Quem pagou (o `pago_por`); `null` = "não informado". */
    val quemPagou: QuemPagou? = null,
) {
    /** "€ 12,50 a 6,21" do gasto em outra moeda; `null` no gasto em reais. */
    val textoConversao: String?
        get() = MoedaNaTela.textoConversao(moedaOriginal, valorOriginal, cotacao)

    /** `EstadoEnvio.de` do iOS, derivado só de leitura. */
    val estadoEnvio: EstadoEnvio
        get() = EstadoEnvio.de(syncStatus, syncError, syncErrorDaViagem)
}

/** O gasto com o dia e a viagem dele (o `observarGasto`). */
data class GastoComViagem(val gasto: Gasto, val dia: Dia, val viagem: Viagem)

/** A leitura do servidor em andamento (`isLoading`/`hasMorePages` do iOS). */
data class EstadoDaLeitura(val carregando: Boolean = true, val temMaisPaginas: Boolean = true)

/** Estado de envio de um gasto (`Componentes/EstadoEnvio.swift`, docs/telas-android.md §6.2). */
sealed interface EstadoEnvio {
    data object Enviado : EstadoEnvio
    data object Aguardando : EstadoEnvio
    data class Falhou(val texto: String) : EstadoEnvio { override fun equals(other: Any?) = other is Falhou && texto == other.texto; override fun hashCode() = texto.hashCode() }
    data object ApagadoEmOutroAparelho : EstadoEnvio
    data object AguardandoAssinatura : EstadoEnvio

    /**
     * Erro de conteúdo (400, 409, 413, 422) na 3ª falha seguida: o motor parou
     * de tentar este gasto (docs/tratamento-erros-rede.md §6, P4). O detalhe
     * mostra "Tentar de novo" e "Apagar".
     */
    data object ParouDeEnviar : EstadoEnvio

    /** Ícone nas listas (`simbolo` do iOS): nulo quando enviado. */
    val simbolo: SimboloEnvio?
        get() = when (this) {
            Enviado -> null
            Aguardando -> SimboloEnvio.NUVEM_CORTADA
            AguardandoAssinatura -> SimboloEnvio.CADEADO
            is Falhou, ApagadoEmOutroAparelho, ParouDeEnviar -> SimboloEnvio.ALERTA
        }

    /** Frase do TalkBack; nula quando enviado. */
    val rotuloAcessivel: String?
        get() = when (this) {
            Enviado -> null
            Aguardando -> "Aguardando envio"
            AguardandoAssinatura -> "Assinatura necessária"
            is Falhou -> "Falha ao enviar"
            ApagadoEmOutroAparelho -> SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO
            ParouDeEnviar -> SyncEngine.ERRO_PAROU_DE_ENVIAR
        }

    /** Texto do estado na linha "Envio" do detalhe. */
    val rotulo: String
        get() = when (this) {
            Enviado -> "Enviado"
            Aguardando -> "Aguardando envio"
            AguardandoAssinatura -> "Assinatura necessária"
            is Falhou -> "Falha ao enviar"
            ApagadoEmOutroAparelho -> "Apagado em outro aparelho"
            ParouDeEnviar -> SyncEngine.ERRO_PAROU_DE_ENVIAR
        }

    /** Detalhe embaixo do [rotulo] no detalhe. */
    val detalhe: String?
        get() = when (this) {
            is Falhou -> texto
            ApagadoEmOutroAparelho -> SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO
            AguardandoAssinatura -> SyncEngine.ERRO_ASSINATURA_NECESSARIA
            else -> null
        }

    enum class SimboloEnvio { NUVEM_CORTADA, CADEADO, ALERTA }

    companion object {
        /**
         * Precedência do `EstadoEnvio.de`: "apagado em outro aparelho" >
         * "aguardando assinatura" > "parou de enviar" > `syncStatus`.
         */
        fun de(syncStatus: SyncStatus, syncError: String?, syncErrorDaViagem: String?): EstadoEnvio {
            if (syncError == SyncEngine.ERRO_APAGADO_EM_OUTRO_APARELHO) return ApagadoEmOutroAparelho
            if (syncStatus != SyncStatus.SYNCED && syncErrorDaViagem == SyncEngine.ERRO_ASSINATURA_NECESSARIA) {
                return AguardandoAssinatura
            }
            if (syncStatus == SyncStatus.FAILED && syncError == SyncEngine.ERRO_PAROU_DE_ENVIAR) return ParouDeEnviar
            return when (syncStatus) {
                SyncStatus.SYNCED -> Enviado
                SyncStatus.FAILED -> Falhou(syncError ?: "Não foi possível enviar")
                SyncStatus.PENDING, SyncStatus.SYNCING -> Aguardando
            }
        }
    }
}

/** "1 alteração aguardando envio" / "N alterações aguardando envio" (§6.1). */
fun textoAlteracoesAguardando(quantidade: Int): String =
    if (quantidade == 1) "1 alteração aguardando envio" else "$quantidade alterações aguardando envio"

/** "1 gasto sem foto" / "N gastos sem foto" (§7.1.2). */
fun textoGastosSemFoto(quantidade: Int): String =
    if (quantidade == 1) "1 gasto sem foto" else "$quantidade gastos sem foto"

/** "1 compra esperando uma viagem" / "N compras esperando uma viagem" — o
 *  aviso da fila "sem viagem" no Início (§10.3 de docs/comprovante-android.md;
 *  o `textoComprasApplePay` do iOS, sem o "do Apple Pay" — D8 do doc). */
fun textoComprasSemViagem(quantidade: Int): String =
    if (quantidade == 1) "1 compra esperando uma viagem" else "$quantidade compras esperando uma viagem"

/** A data em que este instante (hora de um gasto, chegada de uma compra) cai no [fuso]; o fuso é sempre de quem chama. */
fun Instant.comoLocalDate(fuso: ZoneId): LocalDate = DiaDoCalendario.diaDoInstante(this, fuso)
