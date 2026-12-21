package br.com.softspend.app.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import br.com.softspend.app.app.MainActivity
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.SituacaoHoje
import br.com.softspend.app.services.AvisadorDoWidget
import br.com.softspend.app.services.BloqueioSalvo
import br.com.softspend.app.services.fusoDoCelular
import br.com.softspend.app.tema.Cores
import br.com.softspend.app.tema.CoresDoTema
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * O widget "quanto posso gastar hoje" (§3.4 de docs/paridade-android.md):
 * lê só o resumo `noBackupFilesDir/painel-hoje.json` (D2, nunca o Room) e
 * calcula a situação **na hora de desenhar** — a virada do dia não precisa
 * regravar o arquivo, como na linha do tempo do iOS.
 *
 * Toque abre o app (Início). Nada de botão de ação nesta fase.
 */
class SoftSpendHojeWidget : GlanceAppWidget() {

    // Tamanho exato: o 2×1 esconde a linha do gasto de hoje, que só cabe a partir de 2×2.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val contexto = context.applicationContext
        val arquivo = PainelHoje.arquivo(contexto)
        val guardaBloqueio = BloqueioSalvo(contexto)
        // A versão do sinal é anotada antes da leitura: um aviso que chegue
        // depois dela ainda faz reler; a própria versão lida não relê.
        val versaoLida = SinalDoWidget.versao.value
        val inicial = withContext(Dispatchers.IO) { Leitura.de(arquivo, guardaBloqueio.ler()) }
        provideContent {
            // Uma sessão do Glance pode continuar viva entre dois `update`: o
            // sinal faz a composição reler o arquivo e o relógio a cada aviso
            // (resumo regravado, virada do dia, `updatePeriodMillis`).
            val fluxo = remember(arquivo) {
                SinalDoWidget.versao
                    .filter { it != versaoLida }
                    .map { Leitura.de(arquivo, guardaBloqueio.ler()) }
                    .flowOn(Dispatchers.IO)
            }
            val leitura by fluxo.collectAsState(initial = inicial)
            ConteudoDoWidget(context, leitura)
        }
    }

    /** O resumo lido, o instante e o fuso do celular na leitura: a situação de "hoje" sai dos três. */
    private class Leitura(val painel: PainelHoje?, val agora: Instant, val fuso: ZoneId, val bloqueioAtivo: Boolean) {
        val textos: TextosDoWidget
            get() {
                val viagem = painel?.viagemDoDia(agora, fuso)
                return textosDoWidgetComBloqueio(
                    painel?.situacao(agora, fuso) ?: SituacaoHoje.SemViagem,
                    viagem?.cidade,
                    bloqueioAtivo,
                )
            }

        companion object {
            fun de(arquivo: File, bloqueioAtivo: Boolean) =
                Leitura(PainelHoje.ler(arquivo), Instant.now(), fusoDoCelular(), bloqueioAtivo)
        }
    }

    // O Glance não fornece `LocalConfiguration`; a leitura pelo contexto do Glance
    // é refeita quando o widget recompõe na troca da fonte do aparelho.
    @SuppressLint("LocalContextConfigurationRead")
    @Composable
    private fun ConteudoDoWidget(context: Context, leitura: Leitura) {
        val textos = leitura.textos
        val altura = LocalSize.current.height
        val largura = LocalSize.current.width
        val larguraDoValor = larguraDaLinha(largura)
        val escalaDaFonte = LocalContext.current.resources.configuration.fontScale
        val principal = if (textos.ehAvisoDePrivacidade) {
            quebrarAvisoDePrivacidade(textos.principal)
        } else {
            textos.principal
        }
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(Paleta.fundo)
                .cornerRadius(16.dp)
                .padding(horizontal = MARGEM_HORIZONTAL, vertical = 8.dp)
                .clickable(actionStartActivity(abrirApp(context)))
                .semantics { contentDescription = textos.descricao },
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = textos.cidade,
                maxLines = 1,
                style = TextStyle(color = Paleta.textoFraco, fontSize = 12.sp, fontWeight = FontWeight.Medium),
            )
            Text(
                text = principal,
                maxLines = if (textos.ehAvisoDePrivacidade) 2 else 1,
                style = TextStyle(
                    color = if (textos.passouDaDiaria) Paleta.estouro else Paleta.texto,
                    fontSize = if (textos.ehAvisoDePrivacidade) {
                        22.sp
                    } else {
                        tamanhoDoValor(principal, larguraDoValor, escalaDaFonte)
                    },
                    fontWeight = FontWeight.Bold,
                ),
            )
            if (textos.rodape.isNotEmpty()) {
                Text(
                    text = textos.rodape,
                    maxLines = 1,
                    style = TextStyle(color = Paleta.textoFraco, fontSize = 12.sp),
                )
            }
            val gasto = textos.gastoHoje
            if (gasto != null && altura >= ALTURA_PARA_GASTO) {
                Text(
                    text = gasto,
                    maxLines = 1,
                    style = TextStyle(color = Paleta.textoFraco, fontSize = 11.sp),
                )
            }
            val previsao = textos.previsao
            if (previsao != null && deveDesenharPrevisao(previsao, altura, largura, escalaDaFonte)) {
                Text(
                    text = previsao,
                    maxLines = 1,
                    style = TextStyle(color = Paleta.textoFraco, fontSize = TAMANHO_PREVISAO),
                )
            }
        }
    }

    /**
     * Abre o app como o ícone do launcher: se já houver uma tarefa aberta,
     * ela volta para a frente em vez de empilhar outra `MainActivity`.
     */
    private fun abrirApp(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /**
     * As cores do app (`coresSoftSpend` e o `Tema` do iOS, mesmos nomes),
     * claro/escuro do sistema. O valor que passou da diária usa o `estouro`,
     * a mesma cor das barras do Início.
     */
    private object Paleta {
        val fundo = ColorProvider(day = Cores.claro.cardBackground, night = Cores.escuro.cardBackground)
        val texto = ColorProvider(day = Cores.claro.textPrimary, night = Cores.escuro.textPrimary)
        val textoFraco = ColorProvider(day = Cores.claro.textSecondary, night = Cores.escuro.textSecondary)
        val estouro = ColorProvider(day = CoresDoTema.claro.estouro, night = CoresDoTema.escuro.estouro)
    }

    private companion object {
        val ALTURA_PARA_GASTO = 100.dp
    }
}

private val MARGEM_HORIZONTAL = 12.dp
private val ALTURA_PARA_PREVISAO = 120.dp
private val LARGURA_PARA_PREVISAO = 160.dp

private fun larguraDaLinha(larguraDoWidget: Dp): Dp = larguraDoWidget - MARGEM_HORIZONTAL * 2

internal fun deveMostrarPrevisao(altura: Dp, largura: Dp): Boolean =
    altura >= ALTURA_PARA_PREVISAO && largura >= LARGURA_PARA_PREVISAO

internal fun deveDesenharPrevisao(
    previsao: String,
    altura: Dp,
    largura: Dp,
    escalaDaFonte: Float,
): Boolean =
    deveMostrarPrevisao(altura, largura) &&
        previsaoCabe(previsao, larguraDaLinha(largura), escalaDaFonte)

/**
 * Sinal no processo de que o widget precisa reler o resumo e o relógio. O
 * `updateAll` sozinho não basta quando a sessão do Glance ainda está aberta:
 * ela recompõe sem chamar o `provideGlance` de novo.
 */
internal object SinalDoWidget {
    private val contador = MutableStateFlow(0L)
    val versao: StateFlow<Long> = contador

    fun mudou() = contador.update { it + 1 }
}

/** Redesenha todos os widgets "hoje" na tela inicial. */
internal suspend fun redesenharWidgets(contexto: Context) {
    SinalDoWidget.mudou()
    SoftSpendHojeWidget().updateAll(contexto)
}

/** O [AvisadorDoWidget] do aparelho: o `updateAll` do Glance (fase 9c). */
class AvisadorDoGlance(contexto: Context) : AvisadorDoWidget {
    private val contexto = contexto.applicationContext

    override suspend fun avisar() = withContext(Dispatchers.IO) { redesenharWidgets(contexto) }
}
