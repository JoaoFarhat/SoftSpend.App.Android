package br.com.softspend.app.app

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import java.util.ServiceLoader

/**
 * Entrada opcional de builds especiais (testes visuais, ferramentas de
 * desenvolvimento), descoberta por `ServiceLoader` e inexistente no release.
 * A `MainActivity` não conhece nenhuma implementação: só pergunta se alguma
 * aceitou o `Intent` de abertura.
 */
interface ArranqueAlternativo {
    /** `true` quando esta abertura é dele; [conteudo] passa a desenhar a tela. */
    fun preparar(activity: ComponentActivity, intent: Intent): Boolean

    @Composable
    fun conteudo()
}

/** Procura um arranque que aceite este `Intent`; nenhum encontrado (ou erro) segue o app normal. */
object ArranquesAlternativos {
    fun encontrar(activity: ComponentActivity, intent: Intent): ArranqueAlternativo? {
        val carregador = runCatching {
            ServiceLoader.load(ArranqueAlternativo::class.java, ArranqueAlternativo::class.java.classLoader)
        }.getOrNull() ?: return null
        val iterador = carregador.iterator()
        while (runCatching { iterador.hasNext() }.getOrDefault(false)) {
            val arranque = runCatching { iterador.next() }.getOrNull() ?: continue
            if (runCatching { arranque.preparar(activity, intent) }.getOrDefault(false)) return arranque
        }
        return null
    }
}
