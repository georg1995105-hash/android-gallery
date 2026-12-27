package io.personal.gallery.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.lerp
import kotlin.math.*

/** Three Upravlenie palettes with softer lighting, and the Gallery's own Titanium Graphite.
 * Original stable keys and Taiga default remain; old amber migrates to Titanium. */
enum class ManagementTheme(val key: String, val title: String, val detail: String) {
    TAIGA("taiga", "Хвоя", "Капли росы"),
    TIDE("tide", "Прилив", "Северное море"),
    TITAN("titan", "Графит Титан", "Матовый титан"),
    STONE("stone", "Графит", "Холодный металл");

    companion object {
        fun decode(raw: String?): ManagementTheme = when (raw?.lowercase(java.util.Locale.ROOT)) {
            "graphite", "графит", "obsidian", "matte" -> STONE
            "ocean", "blue" -> TIDE
            "jade", "forest", "green" -> TAIGA
            "iris", "amber", "янтарь" -> TITAN
            else -> entries.firstOrNull { it.key == raw } ?: TAIGA
        }
    }
}

/** CSS-compatible gradient angles and stop offsets, scaled to the target bounds. */
private class AngledGradient(private val angle: Double, private val colors: List<Color>,
    private val stops: List<Float>? = null) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val x = sin(angle * PI / 180).toFloat()
        val y = -cos(angle * PI / 180).toFloat()
        val half = (abs(x) * size.width + abs(y) * size.height) / 2f
        val center = Offset(size.width / 2, size.height / 2)
        val delta = Offset(x * half, y * half)
        return LinearGradientShader(center - delta, center + delta, colors, stops)
    }
}
private fun gradient(angle: Double, first: Color, second: Color): Brush =
    AngledGradient(angle, listOf(first, second))
private fun gradient(angle: Double, first: Color, second: Color, third: Color): Brush =
    AngledGradient(angle, listOf(first, second, third))

@Immutable
internal data class ManagementPalette(
    val bg: Color, val panel: Color, val hi: Color, val mid: Color, val shine: Color,
    val ink: Color, val sun: Color, val accent: Color, val quiet: Color, val input: Color,
    val top: Color, val centre: Color, val bottom: Color, val glass: Color,
    val graphite: Boolean = false, val titanium: Boolean = false,
) {
    val foreground = if(titanium) Color(0xFFE7EBEF) else Color(0xFFFAFAFA)
    val secondary = when { graphite -> Color(0xFFC8D4E5); else -> quiet }
    val onAccent = when { graphite -> Color(0xFF101E31); titanium -> Color(0xFF171D24); else -> bg }
    val backdrop: Brush = AngledGradient(if (graphite) 148.0 else 150.0,
        listOf(top, centre, bottom), listOf(0f, if (graphite) .47f else .51f, 1f))
    val cardBase = when { graphite -> Color(0xFF1F2731); titanium -> Color(0xFF23292F); else -> glass.copy(alpha=.62f) }
    val cardFill: Brush = when {
        graphite -> AngledGradient(138.0, listOf(Color(0xFF27323F), Color(0xFF1F2731), Color(0xFF1C2431)),
            listOf(0f, .62f, 1f))
        titanium -> AngledGradient(145.0, listOf(Color(0xFF303840), Color(0xFF23292F),Color(0xFF1C2228)), listOf(0f, .54f, 1f))
        else -> AngledGradient(145.0, listOf(accent.copy(alpha = .10f), Color.Transparent), listOf(0f, .90f))
    }
    val cardEdge: Brush = when {
        graphite -> AngledGradient(128.0, listOf(Color(0x50A4CBFE), Color(0x246F90B4), Color(0x1290ADDF), Color(0x367D9ECC)),
            listOf(0f, .32f, .73f, 1f))
        titanium -> Brush.verticalGradient(listOf(Color(0x546F7E8C), Color(0x1B9AA7B1), Color(0x326F7E8C)))
        else -> Brush.verticalGradient(listOf(Color(0x26FFFFFF), Color(0x26FFFFFF)))
    }
    val nav: Brush = if(graphite || titanium) cardFill else gradient(180.0, panel, bottom)
    val navEdge: Brush = if(graphite || titanium) cardEdge else Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x2EFFFFFF)))
    val selected: Brush = when {
        graphite -> gradient(135.0, Color(0xFF405671), Color(0xFF29394D))
        titanium -> gradient(135.0, Color(0xFF49535E), Color(0xFF303941))
        else -> Brush.verticalGradient(listOf(accent.copy(alpha=.21f), accent.copy(alpha=.21f)))
    }
    val selectedEdge = if(graphite) Color(0x4AB4CDE8) else if(titanium) Color(0x75A9BAC8) else accent.copy(alpha=.42f)
    val selectedInk = if(graphite) Color(0xFFCCDEFE) else accent
    val strongAccent = when { graphite -> Color(0xFF94B7FC); titanium -> Color(0xFFADBCC9); else -> accent }
    val accentBrush: Brush = when {
        graphite -> gradient(115.0, Color(0xFFC5DDFF), Color(0xFFA9C5FF), Color(0xFF94B7FC))
        titanium -> gradient(125.0, Color(0xFFC5D0D9), Color(0xFFA8B7C4), Color(0xFF93A4B3))
        else -> Brush.verticalGradient(listOf(accent,accent))
    }
    val dialog = gradient(145.0, centre, bottom)
    // The viewer is deliberately against unobstructed media, not a glass card over a coloured screen.
    val viewer = lerp(input, bottom, .35f).copy(alpha=.96f)
}

internal fun palette(style: ManagementTheme): ManagementPalette = when(style) {
    ManagementTheme.TAIGA -> ManagementPalette(Color(0xFF0E1E25),Color(0xFF0F3029),Color(0xFF263E51),
        Color(0xFF146757),Color(0xFF41ECB5),Color(0xFF113D40),Color(0xFFFFDF92),Color(0xFF58F09A),
        Color(0xFFBFD0DE),Color(0xFF0F2C27),Color(0xFF12392D),Color(0xFF102C27),Color(0xFF0E1E25),Color(0xFF08211C))
    ManagementTheme.TIDE -> ManagementPalette(Color(0xFF0F1A33),Color(0xFF122749),Color(0xFF233E67),
        Color(0xFF1258A7),Color(0xFF39C1FF),Color(0xFF123B77),Color(0xFFCBF5FF),Color(0xFF5EDAFF),
        Color(0xFFC4D6EF),Color(0xFF122544),Color(0xFF19365F),Color(0xFF142947),Color(0xFF0F1A33),Color(0xFF091B3C))
    ManagementTheme.TITAN -> ManagementPalette(Color(0xFF151A20),Color(0xFF232B33),Color(0xFF343E47),
        Color(0xFF414D58),Color(0xFFBBC9D4),Color(0xFF252F38),Color(0xFFCBD5DE),Color(0xFFBECCD7),
        Color(0xFFB2BEC8),Color(0xFF1A2026),Color(0xFF292F35),Color(0xFF1E252C),Color(0xFF151A20),Color(0xFF22292F),titanium=true)
    ManagementTheme.STONE -> ManagementPalette(Color(0xFF15181F),Color(0xFF202832),Color(0xFF323E4C),
        Color(0xFF30435A),Color(0xFF8DABDC),Color(0xFF212C38),Color(0xFFA6D9FC),Color(0xFFA9C4FA),
        Color(0xFFBFD0E2),Color(0xFF161E27),Color(0xFF26313F),Color(0xFF1B222C),Color(0xFF15181F),Color(0xFF202832),graphite=true)
}

private val palettes = ManagementTheme.entries.associateWith(::palette)

/** One process-wide Snapshot-backed palette, just like local settings.
 * Draw scopes observing these getters also invalidate when the palette changes;
 * no captured top-level Color constants or theme recreation. */
object GalleryColors {
    var theme by mutableStateOf(ManagementTheme.TAIGA)
        private set
    fun select(style: ManagementTheme) { theme = style }
    internal val current get() = palettes.getValue(theme)
    val Background get() = current.bg
    val Backdrop get() = current.backdrop
    val Surface get() = current.panel
    val SurfaceElevated get() = current.hi
    val Navigation get() = current.panel
    val PrimaryText get() = current.foreground
    val SecondaryText get() = current.secondary
    val MutedText get() = current.quiet
    val Accent get() = current.accent
    val AccentStrong get() = current.strongAccent
    val OnAccent get() = current.onAccent
    val AccentBrush get() = current.accentBrush
    val SelectionOverlay get() = current.accent.copy(alpha=.44f)
    val Divider get() = lerp(current.panel,Color.White,.14f)
    val Danger = Color(0xFFFFBDB2)
    val Glass get() = current.nav
    val GlassEdge = Color(0x2EFFFFFF)
    val ViewerControls get() = current.viewer
    val ViewerBackground = Color.Black
}

private fun scheme(p: ManagementPalette) = darkColorScheme(
    primary = p.accent, onPrimary = p.onAccent,
    primaryContainer = p.strongAccent, onPrimaryContainer = p.onAccent,
    secondary = p.accent, onSecondary = p.onAccent,
    secondaryContainer = p.hi, onSecondaryContainer = p.foreground,
    tertiary = p.sun, background = p.bg, onBackground = p.foreground,
    surface = p.panel, onSurface = p.foreground,
    surfaceVariant = p.hi, onSurfaceVariant = p.secondary,
    surfaceTint = p.accent, surfaceContainerLowest = p.bg,
    surfaceContainerLow = p.input, surfaceContainer = p.panel,
    surfaceContainerHigh = p.hi, surfaceContainerHighest = lerp(p.panel,Color.White,.14f),
    outline = p.quiet, outlineVariant = lerp(p.panel,Color.White,.14f),
    error = GalleryColors.Danger, onError = p.bg,
    inverseSurface = p.foreground, inverseOnSurface = p.bg, inversePrimary = p.strongAccent,
)

@Composable
fun GalleryTheme(content: @Composable () -> Unit) {
    val active = GalleryColors.current
    val scheme = remember(active) { scheme(active) }
    MaterialTheme(colorScheme = scheme, shapes = Shapes(
        extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(10.dp),
        medium = MatteBento.radius, large = MatteBento.featureRadius,
        extraLarge = MatteBento.navigationRadius,
    )) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides scheme.onSurface,
            content = content,
        )
    }
}
