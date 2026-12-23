package io.personal.gallery.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
internal data class BentoInk(val base: Color, val fill: Brush, val edge: Brush, val light: Color)

/** Neutral graphite surfaces. Light is soft and local, not a coloured diagonal fill.
 * Cached two-pass radial lighting and a thin inset rim cost no extra image work. */
internal object MatteBento {
    val gap = 8.dp
    val radius = RoundedCornerShape(16.dp)
    val featureRadius = RoundedCornerShape(20.dp)
    val navigationRadius = RoundedCornerShape(25.dp)
    val mediaRadius = RoundedCornerShape(4.dp)
    val rim = Brush.verticalGradient(listOf(Color.White.copy(alpha=.20f),
        Color.White.copy(alpha=.075f), Color.White.copy(alpha=.13f)))
    private fun ink(base: Color, light: Color) =
        BentoInk(base, Brush.radialGradient(listOf(light.copy(alpha=.10f), Color.Transparent)), rim, light)
    val graphite = ink(Color(0xFF242628), Color(0xFFF4F6F5))
    val frost = ink(Color(0xFF2A2D2D), Color(0xFFE0EEE8))
    val dusk = ink(Color(0xFF262729), Color(0xFFECE4DD))
    val paper = ink(Color(0xFF292A2B), Color(0xFFE5E2DD))
    val floating = ink(Color(0xF2303233), Color(0xFFE9F4EF))
    val recessed = ink(Color(0xFF191B1C), Color(0xFFCFD9D4))
    val danger = ink(Color(0xFF38282B), Color(0xFFFFB8B0))
}

internal fun Modifier.matteBento(ink: BentoInk = MatteBento.graphite, shape: Shape = MatteBento.radius): Modifier =
    clip(shape).background(ink.base).drawWithCache {
        val spread = maxOf(size.width, size.height).coerceAtLeast(1f)
        val glow = Brush.radialGradient(listOf(ink.light.copy(alpha=.105f), Color.Transparent),
            center=Offset(size.width * .15f, size.height * .08f),radius=spread * .84f)
        val bounce = Brush.radialGradient(listOf(Color.White.copy(alpha=.045f), Color.Transparent),
            center=Offset(size.width * .96f,size.height * .88f),radius=spread*.56f)
        val depth = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha=.16f)))
        onDrawBehind {
            drawRect(glow); drawRect(bounce); drawRect(depth)
        }
    }.border(.75.dp, ink.edge, shape)

/** A separate decorative light layer is blurred by Android/Compose on API 31+.
 * It never captures the photo/video or blurs text, gestures, or a scrolling grid.
 * Before API 31 the same radial light remains as a matte fallback. */
@Composable
internal fun FrostedPanel(
    modifier: Modifier = Modifier,
    ink: BentoInk = MatteBento.floating,
    shape: Shape = MatteBento.navigationRadius,
    elevated: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.then(if (elevated) Modifier.shadow(10.dp, shape, clip=false) else Modifier)
        .matteBento(ink, shape)) {
        val scattered = Modifier.matchParentSize().drawWithCache {
            val a = Brush.radialGradient(listOf(ink.light.copy(alpha=.11f), Color.Transparent),
                center=Offset(size.width*.22f, size.height*.12f),
                radius=maxOf(1f, size.width*.42f))
            val b = Brush.radialGradient(listOf(ink.light.copy(alpha=.06f),Color.Transparent),
                center=Offset(size.width*.85f,size.height*.95f),
                radius=maxOf(1f, size.width*.30f))
            val w=size.width
            val h=size.height
            val spacing=maxOf(5.dp.toPx(), kotlin.math.sqrt(w*h/1600f), 1f)
            val texturePoints=buildList {
                var y=spacing*.5f
                var row=0
                while(y < h) {
                    var x=spacing*.5f+(row%2)*spacing*.5f
                    while(x < w) { add(Offset(x,y)); x+=spacing }
                    y+=spacing
                    row++
                }
            }
            onDrawBehind {
                drawRect(a); drawRect(b)
                drawPoints(texturePoints, PointMode.Points, color=Color.White.copy(alpha=.025f),
                    strokeWidth=.75.dp.toPx())
            }
        }
        Box(if (android.os.Build.VERSION.SDK_INT >= 31) scattered.blur(12.dp) else scattered)
        content()
    }
}

/** Equal height pairs preserve the shared baseline on wide screens. On a
 * compact phone or with larger text, each control receives its full width. */
@Composable
internal fun BentoPair(minTileWidth: Dp, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth >= minTileWidth * (2f * scale) + MatteBento.gap) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(MatteBento.gap)) {
                first(Modifier.weight(1f).fillMaxHeight()); second(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MatteBento.gap)) {
                first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth())
            }
        }
    }
}
