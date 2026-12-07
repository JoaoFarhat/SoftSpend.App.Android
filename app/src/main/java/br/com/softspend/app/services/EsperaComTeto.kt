package br.com.softspend.app.services

import kotlin.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

/**
 * `Services/EsperaComTeto.swift` do iOS: espera o fim de uma operação em
 * segundo plano (hoje o `sync(forcar = true)` antes de exportar), no máximo
 * [teto].
 *
 * Com a rede ruim a operação não pode segurar a tela — passado o teto o fluxo
 * segue. A operação **nunca é cancelada**: ela roda no escopo de quem a
 * começou (o do `SyncManager`), e quem espera só dá `join` nela. Cancelar a
 * espera (a tela fechou) também não cancela a operação, porque `join` não
 * propaga cancelamento para o `Job` esperado.
 */
object EsperaComTeto {
    /** Começa a operação com [iniciar] e espera ela terminar ou o [teto] passar, o que vier primeiro. */
    suspend fun esperar(teto: Duration, iniciar: () -> Job) {
        val operacao = iniciar()
        withTimeoutOrNull(teto) { operacao.join() }
    }
}
