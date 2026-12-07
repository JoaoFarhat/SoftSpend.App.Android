package br.com.softspend.app.tema

import androidx.compose.ui.graphics.Color
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Conferência com os `Contents.json` dos colorsets do iOS em
 * `SoftexVamo/SoftexVamo/Assets.xcassets` (valores copiados na mão):
 *   AccentColor.colorset       → sem cor definida: vale o systemBlue do iOS
 *                                (#007AFF claro, #0A84FF escuro)
 *   cardBackground.colorset    → #FEFEFE / #2A2A2C
 *   cinza.colorset             → #FEFFFF / #1C1C1E
 *   surfaceBackground.colorset → #FAFAFA / #000000
 *   textPrimary.colorset       → #000000 / #FFFFFF
 *   textSecondary.colorset     → #000000 a 60% / #FFFFFF a 60%
 */
class CoresSoftSpendTest {
    /// As cores são exatamente as 6 dos colorsets do iOS.
    @Test fun seisCores() {
        val campos = CoresSoftSpend::class.java.declaredFields
            .count { !Modifier.isStatic(it.modifiers) } // o plugin do Compose cria o `$stable`
        assertEquals(6, campos)
    }

    @Test fun modoClaro() {
        val c = Cores.claro
        assertEquals(Color(0xFF007AFF), c.accentColor)
        assertEquals(Color(0xFFFEFEFE), c.cardBackground)
        assertEquals(Color(0xFFFEFFFF), c.cinza)
        assertEquals(Color(0xFFFAFAFA), c.surfaceBackground)
        assertEquals(Color(0xFF000000), c.textPrimary)
        assertEquals(Color(0x99000000), c.textSecondary)
    }

    @Test fun modoEscuro() {
        val c = Cores.escuro
        assertEquals(Color(0xFF0A84FF), c.accentColor)
        assertEquals(Color(0xFF2A2A2C), c.cardBackground)
        assertEquals(Color(0xFF1C1C1E), c.cinza)
        assertEquals(Color(0xFF000000), c.surfaceBackground)
        assertEquals(Color(0xFFFFFFFF), c.textPrimary)
        assertEquals(Color(0x99FFFFFF), c.textSecondary)
    }
}
