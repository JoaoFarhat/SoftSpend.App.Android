package br.com.softspend.app.services

import java.util.concurrent.atomic.AtomicReference

/**
 * A nota que chegou pelo "Compartilhar" e ainda não foi entregue ao
 * "Confirmar gasto" (regra 8 do plano): vive só na memória do processo —
 * nunca em disco nem em `SavedStateHandle` — e cada compartilhamento vale
 * uma vez. [tomar] entrega e esvazia; sair da conta ou apagar os dados
 * locais chama [esvaziar].
 *
 * Um compartilhamento novo substitui o que ainda esperava: quem usa acabou
 * de escolher aquele arquivo, e a fila não acumula comprovantes.
 */
class NotaRecebida {

    private val guardada = AtomicReference<NotaFiscal.Arquivo?>(null)

    /** Guarda a [nota], substituindo uma anterior que ainda não foi tomada. */
    fun guardar(nota: NotaFiscal.Arquivo) {
        guardada.set(nota)
    }

    /** Entrega a nota uma única vez; a segunda chamada — ou uma sem nota — devolve `null`. */
    fun tomar(): NotaFiscal.Arquivo? = guardada.getAndSet(null)

    /** Descarta o que esperava (logout e limpeza local da conta). */
    fun esvaziar() {
        guardada.set(null)
    }

    /** Não mostra a nota (nem o tipo dela além da presença) em log. */
    override fun toString(): String =
        if (guardada.get() == null) "NotaRecebida(vazia)" else "NotaRecebida(com nota)"
}
