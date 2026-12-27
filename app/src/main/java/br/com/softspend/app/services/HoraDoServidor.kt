package br.com.softspend.app.services

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * A hora de criação do gasto e da viagem lidos do servidor (o
 * `HoraDoServidor` do iOS). Antes, a cópia que o aparelho recebia pela
 * leitura ficava com a hora da leitura; agora fica com a mais antiga entre a
 * que o aparelho já tem e o `criado_em` do servidor. Função pura, sem log.
 */
object HoraDoServidor {
    /**
     * O menor dos dois instantes; sem a hora do [servidor] (ausente, nula ou
     * ilegível), o [local]. O servidor guarda segundos inteiros (o `POST` manda
     * sem fração): no mesmo segundo do [local] vale o [local], para não cortar
     * os milissegundos que ordenam os gastos lançados em sequência.
     */
    fun menor(local: Instant, servidor: Instant?): Instant =
        if (servidor != null && servidor.isBefore(local.truncatedTo(ChronoUnit.SECONDS))) servidor else local
}
