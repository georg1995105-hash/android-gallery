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

/** The four actual Upravlenie palettes (Art.tsx and skin.css, 7d9eb161).
 * Same keys, names, order and default. System typography/geometry stay native. */
enum class ManagementTheme(val key: String, val title: String, val detail: String) {
    TAIGA("taiga", "Хвоя", "Капли росы"),
    TIDE("tide", "Прилив", "Северное море"),
    IRIS("iris", "Янтарь", "Золотая орбита"),
    STONE("stone", "Графит", "Холодный металл");

    companion object {
        fun decode(raw: String?): ManagementTheme = when (raw?.lowercase(java.util.Locale.ROOT)) {
            "graphite", "графит", "obsidian", "matte" -> STONE
            "ocean", "blue" -> TIDE
            "jade", "forest", "green" -> TAIGA
            "amber" -> IRIS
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
    val graphite: Boolean = false, val amber: Boolean = false,
) {
    val foreground = Color(0xFFFAFAFA)
    val secondary = when { graphite -> Color(0xFFC8D4E5); amber -> Color(0xFFE5D6C9); else -> quiet }
    val onAccent = when { graphite -> Color(0xFF101E31); amber -> Color(0xFF322114); else -> bg }
    val backdrop: Brush = AngledGradient(if (graphite) 148.0 else 150.0,
        listOf(top, centre, bottom), listOf(0f, if (graphite) .47f else .51f, 1f))
    val cardBase = if (graphite) Color(0xFF1F2731) else glass.copy(alpha = if (amber) .68f else .62f)
    val cardFill: Brush = when {
        graphite -> AngledGradient(138.0, listOf(Color(0xFF27323F), Color(0xFF1F2731), Color(0xFF1C2431)),
            listOf(0f, .62f, 1f))
        amber -> AngledGradient(140.0, listOf(Color(0x16FFC27B), Color.Transparent), listOf(0f, .71f))
        else -> AngledGradient(145.0, listOf(accent.copy(alpha = .10f), Color.Transparent), listOf(0f, .90f))
    }
    val cardEdge: Brush = when {
        graphite -> AngledGradient(128.0, listOf(Color(0x84A4CBFE), Color(0x2B6F90B4), Color(0x1290ADDF), Color(0x567D9ECC)),
            listOf(0f, .32f, .73f, 1f))
        amber -> Brush.verticalGradient(listOf(Color(0x54FFCD86), Color(0x30FFCE92)))
        else -> Brush.verticalGradient(listOf(Color(0x26FFFFFF), Color(0x26FFFFFF)))
    }
    val nav: Brush = if(graphite) cardFill else gradient(180.0, panel, bottom)
    val navEdge: Brush = if(graphite) cardEdge else Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x2EFFFFFF)))
    val selected: Brush = if(graphite) gradient(135.0, Color(0xFF405671), Color(0xFF29394D))
        else Brush.verticalGradient(listOf(accent.copy(alpha=.21f), accent.copy(alpha=.21f)))
    val selectedEdge = if(graphite) Color(0x5CB4CDE8) else accent.copy(alpha=.42f)
    val selectedInk = if(graphite) Color(0xFFCCDEFE) else accent
    val strongAccent = when { graphite -> Color(0xFF94B7FC); amber -> Color(0xFFFFB140); else -> accent }
    val accentBrush: Brush = when {
        graphite -> gradient(115.0, Color(0xFFC5DDFF), Color(0xFFA9C5FF), Color(0xFF94B7FC))
        amber -> gradient(125.0, Color(0xFFFFDB8D), Color(0xFFFFB140))
        else -> Brush.verticalGradient(listOf(accent,accent))
    }
    val dialog = gradient(145.0, centre, bottom)
    // The viewer is deliberately against unobstructed media, not a glass card over a coloured screen.
    val viewer = lerp(input, bottom, .35f).copy(alpha=.96f)
}

internal fun palette(style: ManagementTheme): ManagementPalette = when(style) {
    ManagementTheme.TAIGA -> ManagementPalette(Color(0xFF0E1E25),Color(0xFF0F3029),Color(0xFF263E51),
        Color(0xFF146757),Color(0xFF41ECB5),Color(0xFF113D40),Color(0xFFFFDF92),Color(0xFF58F09A),
        Color(0xFFBFD0DE),Color(0xFF0F2C27),Color(0xFF08462E),Color(0xFF092F27),Color(0xFF0E1E25),Color(0xFF08211C))
    ManagementTheme.TIDE -> ManagementPalette(Color(0xFF0F1A33),Color(0xFF122749),Color(0xFF233E67),
        Color(0xFF1258A7),Color(0xFF39C1FF),Color(0xFF123B77),Color(0xFFCBF5FF),Color(0xFF5EDAFF),
        Color(0xFFC4D6EF),Color(0xFF122544),Color(0xFF0F4388),Color(0xFF0E2A57),Color(0xFF0F1A33),Color(0xFF091B3C))
    ManagementTheme.IRIS -> ManagementPalette(Color(0xFF211921),Color(0xFF3C2923),Color(0xFF533925),
        Color(0xFF954515),Color(0xFFFCAE42),Color(0xFF582C13),Color(0xFFFFDA8B),Color(0xFFFFC15C),
        Color(0xFFE3D3C7),Color(0xFF302224),Color(0xFF603215),Color(0xFF3A231B),Color(0xFF211921),Color(0xFF2C1C16),amber=true)
    ManagementTheme.STONE -> ManagementPalette(Color(0xFF15181F),Color(0xFF202832),Color(0xFF323E4C),
        Color(0xFF30435A),Color(0xFF8DABDC),Color(0xFF212C38),Color(0xFFA6D9FC),Color(0xFFA9C4FA),
        Color(0xFFBFD0E2),Color(0xFF161E27),Color(0xFF273546),Color(0xFF19202A),Color(0xFF15181F),Color(0xFF202832),graphite=true)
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
