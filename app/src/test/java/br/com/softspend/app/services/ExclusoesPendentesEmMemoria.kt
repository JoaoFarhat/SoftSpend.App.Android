package br.com.softspend.app.services

import java.io.IOException

/**
 * O marcador só em memória, para os testes. Fica fora do código do app de
 * propósito: no aparelho ele precisa sobreviver ao processo, então o
 * `AuthService` não tem padrão e o `doAparelho` passa o [ExclusoesPendentesNoArquivo].
 */
class ExclusoesPendentesEmMemoria : ExclusoesPendentes {
    private val itens = LinkedHashMap<String, Boolean>()

    /** Liga para simular o disco recusando gravar o marcador. */
    @Volatile var recusarGravacao = false

    @Synchronized
    override fun ler(): List<ExclusaoPendente> = itens.map { (id, confirmada) -> ExclusaoPendente(id, confirmada) }

    @Synchronized
    override fun marcar(userId: String, confirmada: Boolean) {
        if (recusarGravacao) throw IOException("disco")
        itens[userId] = confirmada
    }

    @Synchronized
    override fun remover(userId: String) {
        if (recusarGravacao) throw IOException("disco")
        itens.remove(userId)
    }
}
