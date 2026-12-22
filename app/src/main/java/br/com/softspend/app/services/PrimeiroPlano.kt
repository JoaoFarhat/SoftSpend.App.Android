package br.com.softspend.app.services

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * O app voltou para o primeiro plano (o `onStart` do `ProcessLifecycleOwner`,
 * o `scenePhase == .active` do iPhone). O Detalhe da viagem relê a viagem
 * aberta a cada volta: sem push nesta versão, é assim que os gastos do outro
 * participante aparecem (docs/viagem-compartilhada-android.md §6).
 *
 * Sem replay: quem começa a ouvir depois não recebe a volta antiga (a tela
 * que abre já relê sozinha).
 */
class PrimeiroPlano {
    private val _voltas = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val voltas: SharedFlow<Unit> = _voltas.asSharedFlow()

    fun voltou() {
        _voltas.tryEmit(Unit)
    }
}
