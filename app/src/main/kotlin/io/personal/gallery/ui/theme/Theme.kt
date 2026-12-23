package io.personal.gallery.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Графитовая палитра (design/colors.json). Не чёрная и не белая. */
object GalleryColors {
    val Background = Color(0xFF202124)
    val Surface = Color(0xFF26272B)
    val SurfaceElevated = Color(0xFF303134)
    val Navigation = Color(0xFF303134)
    val PrimaryText = Color(0xFFE8EAED)
    val SecondaryText = Color(0xFFBDC1C6)
    val MutedText = Color(0xFF9AA0A6)
    val Accent = Color(0xFF8AB4F8)
    val AccentStrong = Color(0xFF5F9EFF)
    val SelectionOverlay = Color(0x802B66B5)
    val Divider = Color(0xFF3C4043)
    val Danger = Color(0xFFF28B82)
    val Glass = androidx.compose.ui.graphics.Brush.linearGradient(listOf(
        Color(0xED353E4C), Color(0xF52D3038), Color(0xED393343)))
    val GlassEdge = Color(0x24FFFFFF)

    /** Чёрный фон только для полноэкранного просмотра фото и видео (решение владельца); остальной интерфейс — графитовый. */
    val ViewerBackground = Color(0xFF000000)
}

private val scheme = darkColorScheme(
    primary = GalleryColors.Accent,
    onPrimary = GalleryColors.Background,
    primaryContainer = GalleryColors.AccentStrong,
    onPrimaryContainer = GalleryColors.Background,
    secondary = GalleryColors.Accent,
    onSecondary = GalleryColors.Background,
    secondaryContainer = GalleryColors.SurfaceElevated,
    onSecondaryContainer = GalleryColors.PrimaryText,
    tertiary = GalleryColors.Accent,
    background = GalleryColors.Background,
    onBackground = GalleryColors.PrimaryText,
    surface = GalleryColors.Background,
    onSurface = GalleryColors.PrimaryText,
    surfaceVariant = GalleryColors.SurfaceElevated,
    onSurfaceVariant = GalleryColors.SecondaryText,
    surfaceTint = GalleryColors.Accent,
    surfaceContainerLowest = GalleryColors.Background,
    surfaceContainerLow = GalleryColors.Surface,
    surfaceContainer = GalleryColors.SurfaceElevated,
    surfaceContainerHigh = GalleryColors.SurfaceElevated,
    surfaceContainerHighest = GalleryColors.Divider,
    outline = GalleryColors.MutedText,
    outlineVariant = GalleryColors.Divider,
    error = GalleryColors.Danger,
    onError = GalleryColors.Background,
    inverseSurface = GalleryColors.PrimaryText,
    inverseOnSurface = GalleryColors.Background,
    inversePrimary = GalleryColors.AccentStrong,
)

@Composable
fun GalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides scheme.onSurface,
            content = content,
        )
    }
}
