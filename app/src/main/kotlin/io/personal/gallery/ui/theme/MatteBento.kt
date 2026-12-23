package io.personal.gallery.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
internal data class BentoInk(val base: Color, val fill: Brush, val edge: Brush)

/** Precomposed matte glass: a soft directional highlight and a cool lower rim.
 * Always opaque under text. No live backdrop capture/blur, offscreen animation,
 * shader allocations per frame, or image processing in the scrolling grid. */
internal object MatteBento {
    val gap = 10.dp
    val radius = RoundedCornerShape(18.dp)
    val featureRadius = RoundedCornerShape(22.dp)
    val rim = Brush.linearGradient(listOf(Color(0xFF586574), Color(0xFF39424D), Color(0xFF3B424B)))
    private fun ink(a: Long, b: Long, c: Long) =
        BentoInk(Color(a), Brush.linearGradient(listOf(Color(a), Color(b), Color(c))), rim)
    val graphite = ink(0xFF353D48, 0xFF2C3139, 0xFF292C34)
    val frost = ink(0xFF405367, 0xFF344151, 0xFF303640)
    val dusk = ink(0xFF444553, 0xFF363741, 0xFF2F3039)
    val paper = ink(0xFF3B4752, 0xFF303942, 0xFF2C3138)
}

internal fun Modifier.matteBento(ink: BentoInk = MatteBento.graphite, shape: Shape = MatteBento.radius): Modifier =
    clip(shape).background(ink.fill).border(1.dp, ink.edge, shape)

/** Switches to one column rather than squeezing two controls with large system type.
 * Two ordinary rows/columns, no nested lazy hierarchy and no intrinsic subcomposition. */
@Composable
internal fun BentoPair(minTileWidth: Dp, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth >= minTileWidth * (2f * scale) + MatteBento.gap) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MatteBento.gap)) {
                first(Modifier.weight(1f)); second(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MatteBento.gap)) {
                first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth())
            }
        }
    }
}
