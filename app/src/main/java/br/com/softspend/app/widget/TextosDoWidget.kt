package br.com.softspend.app.widget

import br.com.softspend.app.models.SituacaoHoje
import br.com.softspend.app.models.nomeCidade
import br.com.softspend.app.tema.formatarBRL
import br.com.softspend.app.tema.formatarBRLCurto
import java.math.BigDecimal
import java.math.RoundingMode

// Os textos do widget "quanto posso gastar hoje" (§3.4 de
// docs/paridade-android.md). O iOS ainda não tem o desenho do widget: estes
// textos são os propostos na especificação, para o usuário aprovar no PR.
// Função pura (sem Glance) para ser testada no JVM (`TextoDoWidgetTest`).

/** O que o widget escreve, linha a linha. */
data class TextosDoWidget(
    /** Linha pequena de cima: a cidade, ou "SoftSpend" sem viagem. */
    val cidade: String,
    /** Linha grande: o valor livre, "Em 3 dias", "Viagem encerrada"... */
    val principal: String,
    /** Linha de baixo. */
    val rodape: String,
    /** "Gasto hoje R$ 96,00" — só durante a viagem. */
    val gastoHoje: String?,
    /** "Fim da viagem: sobra R$ 210" — só durante a viagem e com saldo previsto. */
    val previsao: String?,
    /** Passou da diária hoje: a linha grande vai na cor de "estourou". */
    val passouDaDiaria: Boolean,
    /** A frase completa lida pelo leitor de tela (o widget inteiro). */
    val descricao: String,
    val ehAvisoDePrivacidade: Boolean = false,
)

/**
 * Os textos do widget com a privacidade do bloqueio aplicada. Ligado, nenhum
 * dado da viagem aparece — nem cidade, dia nem valores: só o aviso para abrir
 * o app. Desligado, são os textos comuns de [textosDoWidget].
 */
fun textosDoWidgetComBloqueio(
    situacao: SituacaoHoje,
    cidade: String?,
    bloqueioAtivo: Boolean,
    formatar: (BigDecimal) -> String = { formatarBRL(it) },
): TextosDoWidget {
    if (!bloqueioAtivo) return textosDoWidget(situacao, cidade, formatar)
    return TextosDoWidget(
        cidade = NOME_APP,
        principal = ABRA_PARA_VER,
        rodape = "",
        gastoHoje = null,
        previsao = null,
        passouDaDiaria = false,
        descricao = "$NOME_APP. $ABRA_PARA_VER.",
        ehAvisoDePrivacidade = true,
    )
}

/**
 * Os textos de [situacao] para a viagem de [cidade] (o título da viagem, como
 * gravado no resumo; `null` sem resumo). [formatar] é a função de moeda do app
 * ([formatarBRL]).
 */
fun textosDoWidget(
    situacao: SituacaoHoje,
    cidade: String?,
    formatar: (BigDecimal) -> String = { formatarBRL(it) },
): TextosDoWidget {
    val nome = cidade?.let(::nomeCidade)?.takeIf { it.isNotEmpty() }
    return when (situacao) {
        is SituacaoHoje.Durante -> {
            val passou = situacao.livre.signum() < 0
            val valor = formatar(situacao.livre.abs())
            val gasto = formatar(situacao.gasto)
            val diaDe = "dia ${situacao.dia} de ${situacao.de}"
            val onde = nome?.let { ", em $it" } ?: ""
            val frase = if (passou) {
                "Passei $valor da diária hoje$onde."
            } else {
                "Posso gastar $valor hoje$onde."
            }
            val previsao = situacao.saldoPrevisto?.let(::previsaoCurta)
            TextosDoWidget(
                cidade = nome ?: NOME_APP,
                principal = valor,
                rodape = (if (passou) "Passou da diária hoje" else "Posso gastar hoje") + " · $diaDe",
                gastoHoje = "Gasto hoje $gasto",
                previsao = previsao,
                passouDaDiaria = passou,
                descricao = "$frase Dia ${situacao.dia} de ${situacao.de}. Gasto hoje $gasto." +
                    (previsao?.let { " $it." } ?: ""),
            )
        }

        is SituacaoHoje.Antes -> {
            val quando = if (situacao.diasFaltando == 1) "Amanhã" else "Em ${diasPorExtenso(situacao.diasFaltando)}"
            val rodape = "Sua viagem começa em breve"
            TextosDoWidget(
                cidade = nome ?: NOME_APP,
                principal = quando,
                rodape = rodape,
                gastoHoje = null,
                previsao = null,
                passouDaDiaria = false,
                descricao = frase(nome, "Sua viagem começa ${quando.replaceFirstChar(Char::lowercaseChar)}."),
            )
        }

        SituacaoHoje.Encerrada -> TextosDoWidget(
            cidade = nome ?: NOME_APP,
            principal = "Viagem encerrada",
            rodape = "Toque para ver o resumo",
            gastoHoje = null,
            previsao = null,
            passouDaDiaria = false,
            descricao = frase(nome, "Viagem encerrada. Toque para ver o resumo."),
        )

        SituacaoHoje.SemViagem -> TextosDoWidget(
            cidade = NOME_APP,
            principal = "Sem viagem",
            rodape = "Toque para criar uma viagem",
            gastoHoje = null,
            previsao = null,
            passouDaDiaria = false,
            descricao = "$NOME_APP. Sem viagem. Toque para criar uma viagem.",
        )
    }
}

internal fun previsaoCurta(saldo: BigDecimal): String {
    val inteiro = saldo.setScale(0, RoundingMode.HALF_UP)
    return when {
        inteiro.signum() > 0 -> "Fim da viagem: sobra ${formatarBRLCurto(inteiro)}"
        inteiro.signum() < 0 -> "Fim da viagem: passa ${formatarBRLCurto(inteiro.negate())}"
        else -> "Fim da viagem: total certinho"
    }
}

/** "1 dia", "3 dias". */
internal fun diasPorExtenso(n: Int): String = if (n == 1) "1 dia" else "$n dias"

private fun frase(cidade: String?, resto: String): String = if (cidade == null) resto else "$cidade. $resto"

internal fun quebrarAvisoDePrivacidade(texto: String): String {
    val partes = texto.split(' ')
    if (partes.size < 4) return texto
    return partes.dropLast(2).joinToString(" ") + "\n" + partes.takeLast(2).joinToString(" ")
}

private const val NOME_APP = "SoftSpend"
internal const val ABRA_PARA_VER = "Abra o app para ver"
