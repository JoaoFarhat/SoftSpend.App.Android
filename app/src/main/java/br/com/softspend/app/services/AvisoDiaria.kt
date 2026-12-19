package br.com.softspend.app.services

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.dataCurta
import br.com.softspend.app.models.diaDaSemana
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import java.math.BigDecimal
import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Porta de `Services/AvisoDiaria.swift` do iOS (docs/open-finance-e-atalhos-android.md §3).
// A regra é pura (sem Android); a notificação e a permissão ficam atrás de
// [NotificadorDeAvisos] e [PermissaoDeNotificacao] (`NotificacoesDoAparelho`).

/**
 * Aviso local de diária (tela 13 do iOS): ao chegar a 80% da diária do dia e
 * ao passar dela. No máximo um de cada por dia **e por viagem** (a chave leva
 * o `cicloId`): duas viagens sobrepostas no mesmo dia avisam as duas.
 */
sealed class AvisoDiaria {
    abstract val cicloId: UUID
    abstract val data: LocalDate

    /** Chegou a 80%: [livre] é o que ainda dá para gastar hoje (nunca negativo). */
    data class OitentaPorCento(val livre: BigDecimal, override val cicloId: UUID, override val data: LocalDate) : AvisoDiaria()

    /** Passou da diária: [valor] é quanto passou. */
    data class Passou(val valor: BigDecimal, override val cicloId: UUID, override val data: LocalDate) : AvisoDiaria()

    /**
     * "80-<cicloId>-yyyy-MM-dd" / "passou-<cicloId>-yyyy-MM-dd". A data vai no
     * fim porque a poda ordena pelos 10 últimos caracteres.
     */
    val chave: String
        get() {
            val dia = FORMATO_CHAVE.format(data)
            return when (this) {
                is OitentaPorCento -> "80-$cicloId-$dia"
                is Passou -> "passou-$cicloId-$dia"
            }
        }

    /** Título e texto da notificação, como na tela 13 do iOS. */
    fun conteudo(cidade: String, diaria: BigDecimal): ConteudoAviso = when (this) {
        is OitentaPorCento -> ConteudoAviso(
            titulo = "Você usou 80% da diária de hoje",
            corpo = "Ainda dá para gastar ${formatarBRL(livre)} em $cidade.",
        )
        is Passou -> ConteudoAviso(
            titulo = "Passou ${formatarBRL(valor)} da diária",
            corpo = "${diaDaSemana(data)}, ${dataCurta(data)}. Os próximos dias continuam com ${formatarBRLCurto(diaria)}.",
        )
    }

    /** Título e texto com o bloqueio do app ligado: sem valor em reais nem cidade. */
    fun conteudoSemValores(): ConteudoAviso = when (this) {
        is OitentaPorCento -> ConteudoAviso(
            titulo = "Você usou 80% da diária de hoje",
            corpo = "Abra o SoftSpend para ver quanto ainda dá para gastar.",
        )
        is Passou -> ConteudoAviso(
            titulo = "Você passou da diária de hoje",
            corpo = "Abra o SoftSpend para ver os detalhes.",
        )
    }

    companion object {
        /** Preferência "Avisos de diária" (ausente = ligada). */
        const val CHAVE_ATIVOS = "avisosDiariaAtivos"

        /** Chaves dos avisos já enviados (`StringSet`). */
        const val CHAVE_ENVIADOS = "avisosDiariaEnviados"

        /** A permissão de notificação já foi pedida uma vez (Android 13+). */
        const val CHAVE_PERMISSAO_PEDIDA = "avisosDiariaPermissaoPedida"

        /** Quantas chaves ficam guardadas (as mais recentes pela data no fim da chave). */
        const val LIMITE_CHAVES = 120

        /**
         * `yyyy-MM-dd` no calendário gregoriano (ISO), qualquer que seja o
         * idioma ou o calendário do aparelho. O [LocalDate] de "hoje" já vem
         * no fuso do aparelho (o `RelogioDoDia`).
         */
        private val FORMATO_CHAVE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
            .withChronology(IsoChronology.INSTANCE)
            .withResolverStyle(ResolverStyle.STRICT)

        private val ZERO = BigDecimal.ZERO

        /**
         * Avisos que o gasto de hoje pede e que ainda não foram dados hoje nesta
         * viagem. Passar da diária também conta como ter chegado a 80% (as duas
         * chaves são gravadas). Diária zero (ou negativa) não avisa.
         */
        fun avaliar(
            gastoHoje: BigDecimal,
            diaria: BigDecimal,
            jaAvisados: Set<String>,
            cicloId: UUID,
            hoje: LocalDate,
        ): List<AvisoDiaria> {
            if (diaria <= ZERO) return emptyList()
            val avisos = ArrayList<AvisoDiaria>(2)
            val oitenta = OitentaPorCento(ZERO.max(diaria.subtract(gastoHoje)), cicloId, hoje)
            if (gastoHoje.multiply(BigDecimal.TEN) >= diaria.multiply(BigDecimal(8)) && oitenta.chave !in jaAvisados) {
                avisos += oitenta
            }
            val passou = Passou(gastoHoje.subtract(diaria), cicloId, hoje)
            if (gastoHoje > diaria && passou.chave !in jaAvisados) {
                avisos += passou
            }
            return avisos
        }

        /** As [LIMITE_CHAVES] chaves mais recentes (ordem pela data no fim da chave). */
        fun podar(chaves: Set<String>): Set<String> =
            chaves.sortedByDescending { it.takeLast(10) }.take(LIMITE_CHAVES).toSet()
    }
}

/** Título e corpo de uma notificação de aviso. */
data class ConteudoAviso(val titulo: String, val corpo: String) {
    companion object {
        const val TITULO_SEM_VALORES = "Aviso de diária"
    }
}

/** Mostra a notificação (no app: `NotificacoesDoAparelho`; nos testes: um falso). */
interface NotificadorDeAvisos {
    /** [chave] identifica a notificação: a mesma chave não duplica na bandeja. */
    fun notificar(chave: String, conteudo: ConteudoAviso)
}

/**
 * A permissão de notificação do aparelho. O pedido em si só sai de uma
 * `Activity` (a `MainActivity`); [pedir] devolve `null` quando não há tela
 * para perguntar.
 */
interface PermissaoDeNotificacao {
    /** `Build.VERSION.SDK_INT`: só a partir da API 33 há o que pedir. */
    val versaoSdk: Int

    /** As notificações do app (e o canal dos avisos) estão ligadas agora. */
    fun permitida(): Boolean

    /** Mostra o pedido do sistema; `true` = permitiu, `false` = negou, `null` = sem tela para pedir. */
    suspend fun pedir(): Boolean?
}

/** Onde moram a preferência "Avisos de diária", as chaves enviadas e a marca do pedido. */
interface GuardaAvisos {
    val ativos: StateFlow<Boolean>
    fun gravarAtivos(ativos: Boolean)
    fun avisados(): Set<String>

    /** Junta [chaves] às já guardadas, ficando só com as [AvisoDiaria.LIMITE_CHAVES] mais recentes. */
    fun registrar(chaves: Set<String>)

    /** Tira só [chaves] das guardadas, sem mexer nas demais. */
    fun esquecer(chaves: Set<String>)
    var permissaoPedida: Boolean
}

/**
 * As SharedPreferences `avisos` (o `UserDefaults` do iOS). Guarda também a
 * chave "Lembrete de fim do dia" ([GuardaLembrete]), com a mesma marca do pedido.
 */
class AvisosSalvos(private val preferencias: SharedPreferences) : GuardaAvisos, GuardaLembrete {

    constructor(contexto: Context) : this(contexto.getSharedPreferences(ARQUIVO, Context.MODE_PRIVATE))

    private val _ativos = MutableStateFlow(preferencias.getBoolean(AvisoDiaria.CHAVE_ATIVOS, true))
    override val ativos: StateFlow<Boolean> = _ativos.asStateFlow()

    override fun gravarAtivos(ativos: Boolean) {
        preferencias.edit { putBoolean(AvisoDiaria.CHAVE_ATIVOS, ativos) }
        _ativos.value = ativos
    }

    private val _lembreteAtivo = MutableStateFlow(preferencias.getBoolean(LembreteFimDoDiaApp.CHAVE_ATIVO, true))
    override val lembreteAtivo: StateFlow<Boolean> = _lembreteAtivo.asStateFlow()

    override fun gravarLembreteAtivo(ativo: Boolean) {
        preferencias.edit { putBoolean(LembreteFimDoDiaApp.CHAVE_ATIVO, ativo) }
        _lembreteAtivo.value = ativo
    }

    // `getStringSet` devolve o conjunto interno: copiar antes de usar.
    override fun avisados(): Set<String> =
        HashSet(preferencias.getStringSet(AvisoDiaria.CHAVE_ENVIADOS, null).orEmpty())

    override fun registrar(chaves: Set<String>) {
        val todas = AvisoDiaria.podar(avisados() + chaves)
        // Um ponto só de gravação, com o conjunto inteiro (cópia nova).
        preferencias.edit { putStringSet(AvisoDiaria.CHAVE_ENVIADOS, HashSet(todas)) }
    }

    override fun esquecer(chaves: Set<String>) {
        val restantes = avisados() - chaves
        preferencias.edit { putStringSet(AvisoDiaria.CHAVE_ENVIADOS, HashSet(restantes)) }
    }

    override var permissaoPedida: Boolean
        get() = preferencias.getBoolean(AvisoDiaria.CHAVE_PERMISSAO_PEDIDA, false)
        set(valor) = preferencias.edit { putBoolean(AvisoDiaria.CHAVE_PERMISSAO_PEDIDA, valor) }

    companion object {
        const val ARQUIVO = "avisos"
    }
}

/**
 * O disparo do aviso (`AvisoDiaria.verificar` do iOS): confere o dia de hoje
 * da viagem depois de salvar ou editar um gasto de hoje e mostra os avisos
 * que faltam. A espera pela permissão roda em [escopo] (o do app): a tela que
 * salvou pode fechar antes da resposta.
 */
class AvisosDeDiaria(
    val guarda: GuardaAvisos,
    private val notificador: NotificadorDeAvisos,
    val permissao: PermissaoDeNotificacao,
    private val escopo: CoroutineScope,
    private val bloqueioAtivo: () -> Boolean = { false },
) {

    /**
     * Só roda com a preferência ligada e com a viagem em
     * [EstadoViagem.Durante]. Grava as chaves **antes** de notificar (como o
     * iOS: a chave fica gravada mesmo com a permissão negada). [podePedirPermissao]
     * `false` (o registro rápido) só notifica se a permissão já foi dada.
     * Devolve o trabalho da entrega, ou `null` se não havia o que avisar.
     */
    fun verificar(viagem: Viagem, hoje: LocalDate, podePedirPermissao: Boolean = true): Job? {
        if (!guarda.ativos.value) return null
        val resumo = ResumoViagem(viagem, hoje)
        if (resumo.estado !is EstadoViagem.Durante) return null
        val avisos = AvisoDiaria.avaliar(resumo.gastoHoje, resumo.diaria, guarda.avisados(), viagem.id, hoje)
        if (avisos.isEmpty()) return null
        val chavesGravadas = avisos.map { it.chave }.toSet()
        guarda.registrar(chavesGravadas)

        // Chegou direto acima da diária: o "ainda dá para gastar R$ 0,00" não
        // ajuda, vai só o de passou (a chave dos 80% fica gravada mesmo assim).
        val passou = avisos.filterIsInstance<AvisoDiaria.Passou>()
        val enviar: List<AvisoDiaria> = if (passou.isNotEmpty()) passou else avisos
        val cidade = nomeCidade(viagem.titulo)
        return escopo.launch { entregar(enviar, chavesGravadas, cidade, resumo.diaria, podePedirPermissao) }
    }

    private suspend fun entregar(
        avisos: List<AvisoDiaria>,
        chavesGravadas: Set<String>,
        cidade: String,
        diaria: BigDecimal,
        podePedirPermissao: Boolean,
    ) {
        if (!permissao.permitida()) {
            // Pede uma vez só, só no Android 13+ e nunca no registro rápido.
            val primeiraPerguntaPendente = permissao.versaoSdk >= API_PEDIDO && !guarda.permissaoPedida
            if (!podePedirPermissao) {
                if (primeiraPerguntaPendente) guarda.esquecer(chavesGravadas)
                return
            }
            if (!primeiraPerguntaPendente) return
            val resposta: Boolean? = try {
                permissao.pedir()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // Sem tela para perguntar: não conta como pedida nem como aviso dado.
            if (resposta == null) {
                guarda.esquecer(chavesGravadas)
                return
            }
            guarda.permissaoPedida = true
            if (!resposta) return
        }
        val esconderValores = bloqueioAtivo()
        for (aviso in avisos) {
            val conteudo = if (esconderValores) {
                aviso.conteudoSemValores()
            } else {
                aviso.conteudo(cidade, diaria)
            }
            notificador.notificar(aviso.chave, conteudo)
        }
    }

    companion object {
        /** Android 13 (`TIRAMISU`): a partir dela a notificação pede permissão. */
        const val API_PEDIDO = 33
    }
}
