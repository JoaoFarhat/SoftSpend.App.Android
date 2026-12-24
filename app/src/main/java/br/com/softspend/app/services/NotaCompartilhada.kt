package br.com.softspend.app.services

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import java.util.Locale
import java.util.UUID

// A entrada pelo "Compartilhar" do Android (o plano de receber comprovante de
// outro app). Esta primeira parte só tem as decisões puras: o que o intent
// trouxe vale ou não, e para onde a nota recebida leva. A leitura do arquivo
// fica no `NotaFiscal` de sempre; nenhuma tela chama isto ainda.

/** Para onde a nota recebida pelo "Compartilhar" leva (regras 4, 6 e 7 do plano). */
sealed interface DestinoDaNota {

    /** Ninguém logado: o Início de fora, com "Entre na sua conta e compartilhe o comprovante de novo.". */
    data object Entrar : DestinoDaNota

    /** Logado, mas sem viagem para o botão "+" do Início: cria a viagem antes de lançar. */
    data object InicioSemViagem : DestinoDaNota

    /** Abre o "Confirmar gasto" da viagem escolhida para hoje. */
    data class Lancar(val cicloId: UUID) : DestinoDaNota

    /** Há um formulário aberto: pergunta se descarta o que estava sendo preenchido. */
    data object PerguntarDescarte : DestinoDaNota
}

/**
 * O destino da nota recebida. [viagemDoInicio] é o id escolhido para receber
 * o lançamento: a viagem do `destinoNoDia` de hoje; sem ela, a do Início
 * apenas quando está em andamento — a mesma condição em que o botão "+"
 * aparece. Nas viagens futuras e encerradas entra `null`, como quando não há
 * viagem nenhuma.
 *
 * Sem viagem aberta não há onde lançar, então o aviso dela vem antes da
 * pergunta de descarte: se a resposta só pode ser "não lançou", não faz
 * sentido ameaçar o formulário que a pessoa preenchia.
 */
fun destinoDaNota(logado: Boolean, viagemDoInicio: UUID?, formularioAberto: Boolean): DestinoDaNota = when {
    !logado -> DestinoDaNota.Entrar
    viagemDoInicio == null -> DestinoDaNota.InicioSemViagem
    formularioAberto -> DestinoDaNota.PerguntarDescarte
    else -> DestinoDaNota.Lancar(viagemDoInicio)
}

object NotaCompartilhada {

    /** A frase única de recusa: a pessoa não precisa saber por que o arquivo não vale. */
    const val ERRO_ABRIR = "Não foi possível abrir este arquivo."

    /** O resultado da validação do intent. O `toString` nunca mostra o `Uri` (dado financeiro). */
    sealed interface Resultado {
        data class Aceita(val uri: Uri) : Resultado {
            override fun toString(): String = "Aceita(***)"
        }

        data class Recusada(val frase: String) : Resultado
    }

    /**
     * Aceita só o compartilhamento simples de um arquivo: `ACTION_SEND`, um
     * único `EXTRA_STREAM` ([uris] com um elemento), esquema `content` e
     * autoridade de OUTRO app. O `content` é obrigatório porque o app recebe
     * a permissão temporária de leitura junto com ele; `file` não tem essa
     * concessão e pediria acesso ao armazenamento inteiro.
     *
     * [autoridadeDoApp] é o `applicationId` da variante que está rodando
     * (em produção `br.com.softspend.app`; em debug, com o sufixo). A
     * autoridade do FileProvider do próprio app é `<applicationId>.arquivos`,
     * então a recusa é por prefixo no host — e não por igualdade com
     * `.arquivos` — para nenhum provedor interno presente ou futuro entrar
     * por aqui. A autoridade inteira não serve para essa comparação: em
     * `content://x@<applicationId>.arquivos/...` o host continua sendo do
     * app, e a presença de qualquer `userInfo` antes do `@` já recusa a URI.
     * Um arquivo compartilhado pelo próprio SoftSpend (o relatório do Fechar
     * viagem) não é comprovante de outro app e rodaria em círculo.
     *
     * O tipo (imagem ou PDF) não entra aqui: quem compartilha escolhe o
     * `type` do intent e o intent-filter da tela futura já limita o que o
     * Android oferece; a abertura real continua sendo a do [NotaFiscal], que
     * recusa o que não consegue ler.
     */
    fun validar(action: String?, uris: List<Uri>, autoridadeDoApp: String): Resultado {
        if (action != Intent.ACTION_SEND) return recusada()
        val uri = uris.singleOrNull() ?: return recusada()
        val esquema = uri.scheme?.lowercase(Locale.ROOT)
        val hospedeiro = uri.host?.lowercase(Locale.ROOT)
        val doApp = autoridadeDoApp.lowercase(Locale.ROOT)
        if (esquema != ContentResolver.SCHEME_CONTENT) return recusada()
        if (uri.userInfo != null) return recusada()
        if (hospedeiro.isNullOrEmpty() || hospedeiro.startsWith(doApp)) return recusada()
        return Resultado.Aceita(uri)
    }

    private fun recusada() = Resultado.Recusada(ERRO_ABRIR)
}
