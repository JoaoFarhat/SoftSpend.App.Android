package br.com.softspend.app.models

import android.content.Context
import br.com.softspend.app.network.gravarArquivoAtomico
import br.com.softspend.app.services.DiaDoCalendario
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Espelho de `Compartilhado/PainelHoje.swift` do iOS (§3.1 de
// docs/paridade-android.md): o resumo "quanto posso gastar hoje" que o app
// grava para o widget ler. No Android o widget roda no mesmo processo, mas não
// abre o Room (D2): lê só este arquivo, `noBackupFilesDir/painel-hoje.json`.
// Só valores por dia — nenhum título de compra nem estabelecimento.

/** Um dia da viagem no painel: a data de calendário e a soma dos gastos vivos dela. */
data class DiaPainel(val data: LocalDate, val gasto: BigDecimal) {
    // Dinheiro compara por `compareTo` (`96` e `96.00` são o mesmo gasto).
    override fun equals(other: Any?): Boolean =
        other is DiaPainel && data == other.data && gasto.compareTo(other.gasto) == 0

    override fun hashCode(): Int = 31 * data.hashCode() + gasto.stripTrailingZeros().hashCode()
}

private fun mesmoDinheiro(a: BigDecimal?, b: BigDecimal?): Boolean =
    if (a == null || b == null) a == null && b == null else a.compareTo(b) == 0

/** O que o widget mostra para "hoje" (`SituacaoHoje` do iOS). */
sealed interface SituacaoHoje {
    /** Sem resumo gravado ou viagem sem dias. */
    data object SemViagem : SituacaoHoje

    /** A viagem ainda não começou: faltam [diasFaltando] dias de calendário. */
    data class Antes(val diasFaltando: Int) : SituacaoHoje

    /**
     * Viagem em andamento: [livre] (diária menos o gasto do dia — negativo
     * quando passa), [gasto] de hoje, [dia] de [de] e, quando o total está
     * gravado, [saldoPrevisto]. A igualdade compara o dinheiro por `compareTo`.
     */
    data class Durante(
        val livre: BigDecimal,
        val gasto: BigDecimal,
        val dia: Int,
        val de: Int,
        val saldoPrevisto: BigDecimal? = null,
    ) : SituacaoHoje {
        override fun equals(other: Any?): Boolean =
            other is Durante && livre.compareTo(other.livre) == 0 && gasto.compareTo(other.gasto) == 0 &&
                dia == other.dia && de == other.de && mesmoDinheiro(saldoPrevisto, other.saldoPrevisto)

        override fun hashCode(): Int =
            listOf(livre.stripTrailingZeros(), gasto.stripTrailingZeros(), dia, de, saldoPrevisto?.stripTrailingZeros() ?: 0).hashCode()
    }

    /** A viagem já terminou. */
    data object Encerrada : SituacaoHoje
}

/** Uma viagem no painel, sem o `userId` do arquivo — usada na vaga da próxima. */
data class ViagemDoPainel(
    val cicloId: UUID,
    val cidade: String,
    val diaria: BigDecimal,
    val total: BigDecimal? = null,
    val dias: List<DiaPainel>,
) {
    override fun equals(other: Any?): Boolean =
        other is ViagemDoPainel && cicloId == other.cicloId && cidade == other.cidade &&
            diaria.compareTo(other.diaria) == 0 && mesmoDinheiro(total, other.total) && dias == other.dias

    override fun hashCode(): Int =
        listOf(cicloId, cidade, diaria.stripTrailingZeros(), total?.stripTrailingZeros() ?: 0, dias).hashCode()

    override fun toString(): String = "ViagemDoPainel(cicloId=$cicloId, dias=${dias.size})"

    val intervalo: Pair<LocalDate, LocalDate>?
        get() {
            val datas = dias.map { it.data }
            val primeiro = datas.minOrNull() ?: return null
            return primeiro to (datas.maxOrNull() ?: primeiro)
        }

    fun situacaoNoDia(hoje: LocalDate): SituacaoHoje {
        val ordenados = dias.sortedBy { it.data }
        val primeiro = ordenados.firstOrNull() ?: return SituacaoHoje.SemViagem
        val ultimo = ordenados.last()

        if (hoje < primeiro.data) {
            return SituacaoHoje.Antes(ChronoUnit.DAYS.between(hoje, primeiro.data).toInt())
        }
        if (hoje > ultimo.data) return SituacaoHoje.Encerrada

        val saldoPrevisto = total?.let { totalDaViagem ->
            previsaoDoFim(ordenados.map { it.data to it.gasto }, totalDaViagem, hoje)
        }
        val i = ordenados.indexOfFirst { it.data == hoje }
        if (i >= 0) {
            val gasto = ordenados[i].gasto
            return SituacaoHoje.Durante(diaria.subtract(gasto), gasto, i + 1, ordenados.size, saldoPrevisto)
        }
        // Buraco no meio (dia fora da lista): hoje conta como dia sem gasto.
        val posicao = ordenados.count { it.data < hoje } + 1
        return SituacaoHoje.Durante(diaria, BigDecimal.ZERO, posicao, ordenados.size, saldoPrevisto)
    }
}

/**
 * O resumo gravado (`PainelHoje` do iOS), com os mesmos campos e o `total`
 * opcional do Android. A igualdade compara o dinheiro por `compareTo` — é o
 * que decide se o [gravar] mudou alguma coisa.
 */
data class PainelHoje(
    /** Versão do formato guardado: o widget ignora o que não entende. */
    val versao: Int = VERSAO,
    val userId: String,
    val cicloId: UUID,
    val cidade: String,
    val diaria: BigDecimal,
    val total: BigDecimal? = null,
    val dias: List<DiaPainel>,
    val proxima: ViagemDoPainel? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is PainelHoje && versao == other.versao && userId == other.userId && cicloId == other.cicloId &&
            cidade == other.cidade && diaria.compareTo(other.diaria) == 0 && mesmoDinheiro(total, other.total) &&
            dias == other.dias && proxima == other.proxima

    override fun hashCode(): Int =
        listOf(
            versao, userId, cicloId, cidade, diaria.stripTrailingZeros(),
            total?.stripTrailingZeros() ?: 0, dias, proxima,
        ).hashCode()

    // Nada de valor no log (regra do AGENTS.md).
    override fun toString(): String = "PainelHoje(versao=$versao, cicloId=$cicloId, dias=${dias.size})"

    val atual: ViagemDoPainel
        get() = ViagemDoPainel(cicloId, cidade, diaria, total, dias)

    fun viagemDoDia(hoje: LocalDate): ViagemDoPainel {
        val viagemAtual = atual
        val proxima = proxima ?: return viagemAtual
        val intervaloAtual = viagemAtual.intervalo
        val intervaloProxima = proxima.intervalo

        fun contem(intervalo: Pair<LocalDate, LocalDate>?): Boolean =
            intervalo != null && hoje >= intervalo.first && hoje <= intervalo.second

        val antesDeAtual = intervaloAtual != null && hoje < intervaloAtual.first
        val antesDeProxima = intervaloProxima != null && hoje < intervaloProxima.first

        return when {
            contem(intervaloAtual) -> viagemAtual
            contem(intervaloProxima) -> proxima
            // Antes das duas, a que começa primeiro — o que o `cicloDoInicio` mostraria.
            antesDeAtual && antesDeProxima ->
                if (intervaloProxima!!.first < intervaloAtual!!.first) proxima else viagemAtual
            antesDeAtual -> viagemAtual
            antesDeProxima -> proxima
            // Depois das duas, a próxima é sempre a última a encerrar.
            intervaloProxima != null &&
                (intervaloAtual == null || intervaloProxima.second >= intervaloAtual.second) -> proxima
            else -> viagemAtual
        }
    }

    fun viagemDoDia(agora: Instant, fuso: ZoneId): ViagemDoPainel =
        viagemDoDia(DiaDoCalendario.diaDoInstante(agora, fuso))

    /**
     * Situação de [agora] na viagem escolhida para o dia dele. O dia de hoje
     * é a data de calendário de [agora] no [fuso] (nunca o `Instant`
     * comparado direto), a mesma regra do `DiaDoCalendario`: sem dia = sem
     * viagem; antes do primeiro = faltam N dias; depois do último = encerrada;
     * dia achado = `diaria - gasto`; buraco no meio = dia sem gasto, na
     * posição de quantos dias vêm antes de hoje + 1.
     */
    fun situacao(agora: Instant, fuso: ZoneId): SituacaoHoje {
        val hoje = DiaDoCalendario.diaDoInstante(agora, fuso)
        return viagemDoDia(hoje).situacaoNoDia(hoje)
    }

    companion object {
        const val VERSAO = 1

        /** Nome do arquivo dentro do `noBackupFilesDir` (fora do backup do Android). */
        const val NOME_ARQUIVO = "painel-hoje.json"

        /** Acima disto o arquivo é tratado como ilegível (o resumo real tem poucos KB). */
        const val TAMANHO_MAXIMO = 256 * 1024L

        /** Uma trava no processo: o app grava, o widget lê. */
        private val trava = ReentrantLock()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        /** O arquivo do resumo no aparelho: `noBackupFilesDir/painel-hoje.json`. */
        fun arquivo(contexto: Context): File = File(contexto.noBackupFilesDir, NOME_ARQUIVO)

        /**
         * O resumo gravado; `null` sem arquivo ou com conteúdo ilegível (JSON
         * quebrado, versão diferente de [VERSAO], acima de [TAMANHO_MAXIMO]) —
         * o app regrava no próximo ciclo. Nunca lança.
         */
        fun ler(arquivo: File): PainelHoje? = trava.withLock { lerTrancado(arquivo) }

        /**
         * Grava o resumo e devolve `true` só quando o conteúdo mudou — é o que
         * decide se o widget precisa ser avisado. A comparação é pelo valor
         * lido de volta, não pelos bytes. [aindaVale] é conferido dentro da
         * trava, logo antes de escrever: quem saiu da conta enquanto o resumo
         * era montado não tem o resumo regravado por cima da limpeza. Lança se
         * a escrita falhar (o arquivo antigo fica como estava).
         */
        fun gravar(painel: PainelHoje, arquivo: File, aindaVale: () -> Boolean = { true }): Boolean =
            trava.withLock {
                if (!aindaVale()) return@withLock false
                if (lerTrancado(arquivo) == painel) return@withLock false
                val dados = json.encodeToString(PainelHojeJson.serializer(), PainelHojeJson.de(painel))
                gravarArquivoAtomico(arquivo.absoluteFile.parentFile!!, arquivo.name, dados.toByteArray(Charsets.UTF_8))
                true
            }

        /**
         * Tira o resumo (saída da conta, conta excluída, última viagem
         * apagada). Devolve `true` quando havia algo para apagar e **lança**
         * [IOException] quando o arquivo existe e não sai — sair da conta não
         * pode deixar o valor das viagens na tela inicial sem que se saiba.
         */
        fun apagar(arquivo: File): Boolean = trava.withLock {
            File(arquivo.absoluteFile.parentFile, "${arquivo.name}.tmp").delete()
            if (!arquivo.exists()) return@withLock false
            if (!arquivo.delete() && arquivo.exists()) throw IOException("O resumo do widget não saiu.")
            true
        }

        private fun lerTrancado(arquivo: File): PainelHoje? = try {
            if (!arquivo.isFile || arquivo.length() > TAMANHO_MAXIMO) {
                null
            } else {
                val texto = arquivo.readBytes().toString(Charsets.UTF_8)
                json.decodeFromString(PainelHojeJson.serializer(), texto).paraPainel()
            }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * O formato do arquivo, com os nomes de campo do iOS (`versao`, `userId`,
 * `cicloId`, `cidade`, `diaria`, `dias[{data, gasto}]`). Os decimais vão como
 * **texto** (`"180.50"`), nunca `Double`; a data, `"yyyy-MM-dd"`.
 */
@Serializable
private data class PainelHojeJson(
    val versao: Int,
    val userId: String,
    val cicloId: String,
    val cidade: String,
    val diaria: String,
    val total: String? = null,
    val dias: List<DiaPainelJson>,
    val proxima: ViagemDoPainelJson? = null,
) {
    /** `null` quando a versão não é a que este app entende. Lança com campo malformado. */
    fun paraPainel(): PainelHoje? {
        if (versao != PainelHoje.VERSAO) return null
        return PainelHoje(
            versao = versao,
            userId = userId,
            cicloId = UUID.fromString(cicloId),
            cidade = cidade,
            diaria = BigDecimal(diaria),
            total = total?.let { BigDecimal(it) },
            dias = dias.map { DiaPainel(LocalDate.parse(it.data), BigDecimal(it.gasto)) },
            proxima = proxima?.paraViagem(),
        )
    }

    companion object {
        fun de(painel: PainelHoje) = PainelHojeJson(
            versao = painel.versao,
            userId = painel.userId,
            cicloId = painel.cicloId.toString(),
            cidade = painel.cidade,
            diaria = painel.diaria.toPlainString(),
            total = painel.total?.toPlainString(),
            dias = painel.dias.map { DiaPainelJson(it.data.toString(), it.gasto.toPlainString()) },
            proxima = painel.proxima?.let { ViagemDoPainelJson.de(it) },
        )
    }
}

@Serializable
private data class ViagemDoPainelJson(
    val cicloId: String,
    val cidade: String,
    val diaria: String,
    val total: String? = null,
    val dias: List<DiaPainelJson>,
) {
    fun paraViagem() = ViagemDoPainel(
        cicloId = UUID.fromString(cicloId),
        cidade = cidade,
        diaria = BigDecimal(diaria),
        total = total?.let { BigDecimal(it) },
        dias = dias.map { DiaPainel(LocalDate.parse(it.data), BigDecimal(it.gasto)) },
    )

    companion object {
        fun de(viagem: ViagemDoPainel) = ViagemDoPainelJson(
            cicloId = viagem.cicloId.toString(),
            cidade = viagem.cidade,
            diaria = viagem.diaria.toPlainString(),
            total = viagem.total?.toPlainString(),
            dias = viagem.dias.map { DiaPainelJson(it.data.toString(), it.gasto.toPlainString()) },
        )
    }
}

@Serializable
private data class DiaPainelJson(val data: String, val gasto: String)
