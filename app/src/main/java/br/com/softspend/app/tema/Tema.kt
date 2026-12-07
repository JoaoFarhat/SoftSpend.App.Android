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

/**
 * Colorsets de `Assets.xcassets/Tema` do iOS (o `enum Tema` do
 * `Tema/Tema.swift`): mesmos nomes, em camelCase. Valores dos
 * `Contents.json`, claro e escuro. Usar via `coresTema`, nunca
 * `Color(0xFF…)` solto nas telas.
 */
data class CoresTema(
    val fundo: Color,
    val superficie: Color,
    val superficie2: Color,
    val borda: Color,
    val texto: Color,
    val textoFraco: Color,
    val barraDia: Color,
    val marca: Color,
    val marcaBotao: Color,
    val marcaTexto: Color,
    val marcaFundo: Color,
    val estouro: Color,
    val alertaTexto: Color,
    val alertaFundo: Color,
    val alertaBorda: Color,
    val ok: Color,
    val okFundo: Color,
    val sobreCor: Color,
    /** Colorsets `cat-*` de `Assets.xcassets/Tema` (a `Categoria.cor` do iOS);
     *  os colorsets não definem variante escura — o mesmo valor nos dois. */
    val catAlimentacao: Color,
    val catTransporte: Color,
    val catLazer: Color,
    val catCompras: Color,
    val catOutros: Color,
)

object CoresDoTema {
    val claro = CoresTema(
        fundo = Color(0xFFF2F2F7),
        superficie = Color(0xFFFFFFFF),
        superficie2 = Color(0xFFE9E8EE),
        borda = Color(0xFFE3E1E8),
        texto = Color(0xFF1C1B1F),
        textoFraco = Color(0xFF6B6870),
        barraDia = Color(0xFFD9D6DF),
        marca = Color(0xFF6D28D9),
        marcaBotao = Color(0xFF6D28D9),
        marcaTexto = Color(0xFF6D28D9),
        marcaFundo = Color(0xFFEFE8FD),
        estouro = Color(0xFFB93A0C),
        alertaTexto = Color(0xFFA14800),
        alertaFundo = Color(0xFFFFF3E2),
        alertaBorda = Color(0xFFF6DCB8),
        ok = Color(0xFF15803D),
        okFundo = Color(0xFFE7F6EC),
        sobreCor = Color(0xFFFFFFFF),
        catAlimentacao = Color(0xFFC2410C),
        catTransporte = Color(0xFF1D4ED8),
        catLazer = Color(0xFF0F766E),
        catCompras = Color(0xFF6D28D9),
        catOutros = Color(0xFF64748B),
    )
    val escuro = CoresTema(
        fundo = Color(0xFF000000),
        superficie = Color(0xFF1C1C1E),
        superficie2 = Color(0xFF2C2C2E),
        borda = Color(0xFF2C2C2E),
        texto = Color(0xFFF5F4F7),
        textoFraco = Color(0xFF9A98A1),
        barraDia = Color(0xFF3A3A3E),
        marca = Color(0xFF8B5CF6),
        marcaBotao = Color(0xFF6D28D9),
        marcaTexto = Color(0xFFC4B2FF),
        marcaFundo = Color(0xFF261B40),
        estouro = Color(0xFFEF6A45),
        alertaTexto = Color(0xFFF3A957),
        alertaFundo = Color(0xFF2B1F12),
        alertaBorda = Color(0xFF3D2A14),
        ok = Color(0xFF4ADE80),
        okFundo = Color(0xFF12261A),
        sobreCor = Color(0xFFFFFFFF),
        catAlimentacao = Color(0xFFC2410C),
        catTransporte = Color(0xFF1D4ED8),
        catLazer = Color(0xFF0F766E),
        catCompras = Color(0xFF6D28D9),
        catOutros = Color(0xFF64748B),
    )
}

private val LocalCoresTema = staticCompositionLocalOf { CoresDoTema.claro }

/** As cores do `Tema` do iOS já resolvidas para o modo claro ou escuro. */
val coresTema: CoresTema
    @Composable @ReadOnlyComposable get() = LocalCoresTema.current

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

/** "R$ 450" quando o valor é inteiro, "R$ 147,70" quando tem centavos
 *  (`formatarBRLCurto` do `ValorMonetario.swift` do iOS). */
fun formatarBRLCurto(valor: BigDecimal): String {
    val inteiro = valor.setScale(0, java.math.RoundingMode.HALF_UP)
    return formatarBRL(valor, centavos = inteiro.compareTo(valor) != 0)
}

/** O valor sem o "R$ " ("104,60"), como nas listas de gastos. */
fun formatarValorSemSimbolo(valor: BigDecimal): String = formatarBRL(valor).replace("R$ ", "")

/** "13:42": hora do gasto (`criadoEm`) em 24h, independente do idioma do aparelho. */
fun horaCurta(data: java.time.Instant, fuso: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val z = data.atZone(fuso)
    return String.format(Locale.ROOT, "%02d:%02d", z.hour, z.minute)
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
    CompositionLocalProvider(
        LocalCoresSoftSpend provides cores,
        LocalCoresTema provides if (escuro) CoresDoTema.escuro else CoresDoTema.claro,
    ) {
        MaterialTheme(colorScheme = esquema, content = content)
    }
}
