package br.com.softspend.app.services

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

    private val _chegadas = MutableStateFlow(0L)

    /**
     * Conta os [guardar]: a navegação observa para tentar [tomar] de novo com
     * o app já aberto (a `ReceberNotaActivity` só traz a tarefa para a frente).
     * O número não diz nada da nota; quem decide é sempre o [tomar].
     */
    val chegadas: StateFlow<Long> = _chegadas.asStateFlow()

    /** Há nota esperando (sem tirá-la daqui). */
    val aguardando: Boolean get() = guardada.get() != null

    /** Guarda a [nota], substituindo uma anterior que ainda não foi tomada. */
    fun guardar(nota: NotaFiscal.Arquivo) {
        guardada.set(nota)
        // Depois de guardar: quem acorda com a contagem nova já encontra a nota.
        _chegadas.update { it + 1 }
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
