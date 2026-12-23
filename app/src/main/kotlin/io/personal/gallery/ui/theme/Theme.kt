package io.personal.gallery.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Графитовая палитра (design/colors.json). Не чёрная и не белая. */
object GalleryColors {
    val Background = Color(0xFF17191A)
    val Surface = Color(0xFF222425)
    val SurfaceElevated = Color(0xFF2D3031)
    val Navigation = Color(0xFF2D3031)
    val PrimaryText = Color(0xFFF0F1EF)
    val SecondaryText = Color(0xFFC1C6C3)
    val MutedText = Color(0xFFA1A8A4)
    val Accent = Color(0xFFD0E4D9)
    val AccentStrong = Color(0xFFA7CABA)
    val SelectionOverlay = Color(0x906B9484)
    val Divider = Color(0xFF383D3C)
    val Danger = Color(0xFFFFAAA4)
    val Glass = androidx.compose.ui.graphics.Brush.linearGradient(listOf(
        Color(0xED353938), Color(0xF52A2D2D), Color(0xED333635)))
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
