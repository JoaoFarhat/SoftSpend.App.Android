package br.com.softspend.app.tema

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Locale

/**
 * Cores do SoftSpend, iguais aos colorsets de
 * `SoftexVamo/SoftexVamo/Assets.xcassets` do iOS (mesmos nomes; valores dos
 * `Contents.json`, claro e escuro). Usar via `coresSoftSpend`, nunca
 * `Color(0xFF…)` solto nas telas.
 */
data class CoresSoftSpend(
    /** `AccentColor`: o colorset do iOS não define cor — vale o systemBlue
     *  padrão do sistema (#007AFF claro, #0A84FF escuro). */
    val accentColor: Color,
    val cardBackground: Color,
    val cinza: Color,
    val surfaceBackground: Color,
    val textPrimary: Color,
    val textSecondary: Color,
)

object Cores {
    val claro = CoresSoftSpend(
        accentColor = Color(0xFF007AFF),
        cardBackground = Color(0xFFFEFEFE),
        cinza = Color(0xFFFEFFFF),
        surfaceBackground = Color(0xFFFAFAFA),
        textPrimary = Color(0xFF000000),
        textSecondary = Color(0x99000000),
    )
    val escuro = CoresSoftSpend(
        accentColor = Color(0xFF0A84FF),
        cardBackground = Color(0xFF2A2A2C),
        cinza = Color(0xFF1C1C1E),
        surfaceBackground = Color(0xFF000000),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0x99FFFFFF),
    )
}

private val LocalCoresSoftSpend = staticCompositionLocalOf { Cores.claro }

/** Cores do SoftSpend já resolvidas para o modo claro ou escuro do sistema. */
val coresSoftSpend: CoresSoftSpend
    @Composable @ReadOnlyComposable get() = LocalCoresSoftSpend.current

/** `Espaco` do `Tema.swift` do iOS. */
object Espaco {
    val p: Dp = 8.dp
    val m: Dp = 12.dp
    val g: Dp = 16.dp
}

/** `Raio` do `Tema.swift` do iOS. */
object Raio {
    val selo: Dp = 6.dp
    val campo: Dp = 10.dp
    val lista: Dp = 12.dp
    val passagem: Dp = 20.dp
}

/** Tipografia do `Tema.swift` do iOS: fonte do sistema, tamanhos em sp
 *  (acompanham a escala de fonte do Android, como o Dynamic Type do iOS). */
object Tipografia {
    /** `Font.larga` do iOS (SF Pro Expanded): só para códigos da passagem e
     *  valor de destaque. O Android não garante uma Sans "expanded" no
     *  sistema; mantém o nome para a mesma função nas telas. */
    fun larga(tamanho: TextUnit, peso: FontWeight): TextStyle =
        TextStyle(fontSize = tamanho, fontWeight = peso)
}

/** Dinheiro sempre em pt-BR ("R$ 1.183,00"), independente do idioma do aparelho.
 *  Mesma função `formatarBRL` do `Tema.swift` do iOS. */
fun formatarBRL(valor: BigDecimal, centavos: Boolean = true): String {
    val formato = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")) as DecimalFormat
    formato.minimumFractionDigits = if (centavos) 2 else 0
    formato.maximumFractionDigits = formato.minimumFractionDigits
    return formato.format(valor)
        .replace('\u00A0', ' ')
        .replace('\u202F', ' ')
}

/** Tema escolhido em Perfil e ajustes (`PreferenciaTema` do iOS);
 *  `automatico` segue o aparelho. */
enum class PreferenciaTema(val nome: String) {
    automatico("Automático"),
    claro("Claro"),
    escuro("Escuro");

    companion object {
        const val chave = "temaApp"
    }
}

@Composable
fun SoftSpendTema(escuro: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val cores = if (escuro) Cores.escuro else Cores.claro
    val base = if (escuro) darkColorScheme() else lightColorScheme()
    val esquema = base.copy(
        primary = cores.accentColor,
        background = cores.surfaceBackground,
        onBackground = cores.textPrimary,
        surface = cores.cardBackground,
        onSurface = cores.textPrimary,
        surfaceVariant = cores.cinza,
        onSurfaceVariant = cores.textSecondary,
    )
    CompositionLocalProvider(LocalCoresSoftSpend provides cores) {
        MaterialTheme(colorScheme = esquema, content = content)
    }
}
