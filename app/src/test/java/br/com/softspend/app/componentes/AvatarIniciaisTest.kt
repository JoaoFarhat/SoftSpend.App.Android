package br.com.softspend.app.componentes

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Iniciais do avatar (o `prefix(2)` do iOS): dois caracteres visíveis,
 * nunca metade de um emoji nem um acento separado da letra.
 */
class AvatarIniciaisTest {

    @Test fun duasPrimeirasLetrasEmMaiusculas() {
        assertEquals("JO", iniciaisDoNome("João Victor"))
    }

    @Test fun espacosDasPontasSaoIgnorados() {
        assertEquals("AN", iniciaisDoNome("  ana"))
    }

    @Test fun nomeDeUmaLetraNaoRepete() {
        assertEquals("A", iniciaisDoNome("A"))
    }

    @Test fun nomeVazioOuSoEspacosViraInterrogacao() {
        assertEquals("?", iniciaisDoNome(""))
        assertEquals("?", iniciaisDoNome("   "))
    }

    @Test fun emojiContaComoUmCaractereVisivelInteiro() {
        assertEquals("😀 ", iniciaisDoNome("😀 Ana"))
    }

    @Test fun acentoCombinadoFicaComALetra() {
        assertEquals("E\u0301R", iniciaisDoNome("E\u0301rica"))
    }
}
