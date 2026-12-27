package io.personal.gallery.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
internal data class BentoInk(val base: Color, val fill: Brush, val edge: Brush, val light: Color, val sheen: Color? = null)

/** Upravlenie palette surfaces: a single static matte layer, not a second media blur. */
internal object MatteBento {
    val gap = 8.dp
    val radius = RoundedCornerShape(16.dp)
    val featureRadius = RoundedCornerShape(20.dp)
    val navigationRadius = RoundedCornerShape(25.dp)
    val mediaRadius = RoundedCornerShape(4.dp)

    private fun card(p: ManagementPalette) = BentoInk(p.cardBase,p.cardFill,p.cardEdge,p.accent,if(p.graphite) Color(0x2086BAFA) else null)
    val graphite get() = card(GalleryColors.current)
    val frost get() = graphite
    val dusk get() = graphite
    val paper get() = graphite
    val floating get() = GalleryColors.current.let { BentoInk(it.bottom,it.nav,it.navEdge,it.accent,if(it.graphite) Color(0x2086BAFA) else null) }
    val modal get() = GalleryColors.current.let { BentoInk(it.bottom,it.dialog,it.navEdge,it.accent) }
    val recessed get() = GalleryColors.current.let { BentoInk(it.input,
        Brush.verticalGradient(listOf(Color.Transparent,Color.Transparent)),
        Brush.verticalGradient(listOf(Color(0x30FFFFFF),Color(0x30FFFFFF))),it.accent) }
    val danger get() = GalleryColors.current.let { BentoInk(it.panel,
        Brush.verticalGradient(listOf(Color(0x1EFF6363),Color(0x1EFF6363))),
        Brush.verticalGradient(listOf(Color(0x30FFBDB2),Color(0x30FFBDB2))),GalleryColors.Danger) }
}

internal fun Modifier.matteBento(ink: BentoInk = MatteBento.graphite, shape: Shape = MatteBento.radius): Modifier =
    clip(shape).background(ink.base).background(ink.fill).then(
        if(ink.sheen != null) Modifier.drawWithCache {
            val wash=Brush.radialGradient(listOf(ink.sheen,Color.Transparent),
                center=Offset(0f,-size.height*.07f),radius=maxOf(size.width,size.height)*.66f)
            onDrawBehind { drawRect(wash) }
        } else Modifier
    ).border(1.dp,ink.edge,shape)

/** One viewport-sized wash, not a separate gradient on each list/row. */
internal fun Modifier.managementBackdrop(): Modifier {
    val p = GalleryColors.current
    val base = background(p.backdrop)
    if (!p.graphite) return base
    return base.drawWithCache {
        val light = Brush.radialGradient(listOf(Color(0x40789ABE),Color.Transparent),
            center=Offset(size.width * .02f, -size.height * .15f),radius=maxOf(size.width,size.height) * .59f)
        onDrawBehind { drawRect(light) }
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
