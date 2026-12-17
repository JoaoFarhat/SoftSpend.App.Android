package br.com.softspend.app.viewmodels

import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/**
 * Trata a falha de uma leitura contínua do banco sem derrubar o app. O log leva
 * só o tipo da exceção — nunca a mensagem, que pode reproduzir dados do banco.
 */
internal fun <T> Flow<T>.capturarErroDeLeitura(publicar: () -> Unit): Flow<T> =
    catch { erro ->
        if (erro is CancellationException) throw erro
        Log.w(TAG, "leitura do banco falhou (${erro::class.simpleName})")
        publicar()
    }

private const val TAG = "LeituraDoBanco"
