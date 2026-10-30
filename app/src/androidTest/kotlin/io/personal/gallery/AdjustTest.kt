package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.Adjustments
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.Recolor
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/** «Коррекция»: ползунок — одна правка, тон без пересвета, резкость без шума; «Цвет» — только объект, светотень сохраняется. */
@RunWith(AndroidJUnit4::class)
class AdjustTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(FOLDER)
    }

    /** Серый фон, красная «рубашка» со складкой (тёмная полоса и блик) слева и такой же красный круг справа. */
    private fun scene(): Bitmap {
        val bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(140, 140, 140))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(40f, 0f, 240f, 0f,
            intArrayOf(Color.rgb(200, 40, 40), Color.rgb(90, 15, 15), Color.rgb(230, 90, 90), Color.rgb(170, 30, 30)),
            floatArrayOf(0f, .35f, .6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(40f, 80f, 240f, 440f, p)
        p.shader = null
        p.color = Color.rgb(200, 40, 40)
        c.drawCircle(390f, 260f, 70f, p)
        return bmp
    }

    private fun luma(p: Int) = 0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)

    @Test fun recolorChangesOnlyTheObjectAndKeepsItsShading() {
        val image = scene()
        val shirt = MaskStroke(listOf(NPoint(40f / SIZE, 80f / SIZE), NPoint(240f / SIZE, 80f / SIZE), NPoint(240f / SIZE, 440f / SIZE),
            NPoint(40f / SIZE, 440f / SIZE)), width = 0.002f, erase = false, fill = true, exact = true)
        val px = IntArray(SIZE * SIZE).also { image.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE) }
        val (meanL, meanC) = Recolor.stats(px) { i -> val x = i % SIZE; val y = i / SIZE; x in 40 until 240 && y in 80 until 440 }
        val blue = Color.rgb(30, 100, 220)
        val out = PhotoRenderer.composite(image, listOf(Annotation.Recolor(listOf(shirt), blue, meanL, meanC)), SIZE, SIZE, scale = 1f)
        try {
            var blueish = 0
            var n = 0
            val a = ArrayList<Double>()
            val b = ArrayList<Double>()
            for (y in 100 until 420 step 4) for (x in 50 until 230 step 2) {
                val o = out.getPixel(x, y)
                if (Color.blue(o) > Color.red(o) + 30) blueish++
                n++
                a += luma(image.getPixel(x, y)); b += luma(o)
            }
            val corr = correlation(a, b)
            Log.i("AdjustTest", "recolor blue ${blueish * 100 / n}% shading corr $corr")
            assertTrue("Object not recolored: ${blueish * 100 / n}%", blueish > n * 0.97)
            assertTrue("Folds/highlights lost: correlation $corr", corr > 0.95)
            // The fold stays darker than the highlight.
            assertTrue(luma(out.getPixel(110, 260)) + 25 < luma(out.getPixel(160, 260)))
            // Same red outside the mask and the background stay untouched.
            for ((x, y) in listOf(390 to 260, 350 to 230, 300 to 40, 470 to 470, 30 to 260, 250 to 260)) {
                assertEquals("Pixel $x,$y outside the mask changed", image.getPixel(x, y), out.getPixel(x, y))
            }
            logShot("recolor", out)
        } finally { out.recycle(); image.recycle() }
    }

    @Test fun toneAndSharpnessStayNatural() {
        val image = scene()
        val brighter = PhotoRenderer.composite(image, listOf(Annotation.Adjust(Adjustments(exposure = 1f))), SIZE, SIZE, scale = 1f)
        val warmer = PhotoRenderer.composite(image, listOf(Annotation.Adjust(Adjustments(temperature = 1f))), SIZE, SIZE, scale = 1f)
        val sharper = PhotoRenderer.composite(image, listOf(Annotation.Adjust(Adjustments(sharpness = 1f))), SIZE, SIZE, scale = 1f)
        try {
            val bg = luma(image.getPixel(300, 40))
            val bgBright = luma(brighter.getPixel(300, 40))
            assertTrue("Exposure did not brighten: $bg -> $bgBright", bgBright > bg + 40)
            var clipped = 0
            for (y in 0 until SIZE step 4) for (x in 0 until SIZE step 4) if (luma(brighter.getPixel(x, y)) >= 254.5) clipped++
            assertTrue("Exposure clipped ${clipped} samples", clipped < (SIZE / 4) * (SIZE / 4) / 50)
            val w = warmer.getPixel(300, 40)
            assertTrue("Temperature did not warm: ${Integer.toHexString(w)}", Color.red(w) > Color.blue(w) + 8)
            // Sharpening raises the edge contrast but leaves flat areas exactly as they were.
            val edgeBefore = abs(luma(image.getPixel(239, 300)) - luma(image.getPixel(241, 300)))
            val edgeAfter = abs(luma(sharper.getPixel(239, 300)) - luma(sharper.getPixel(241, 300)))
            assertTrue("Sharpness did not act on the edge: $edgeBefore -> $edgeAfter", edgeAfter > edgeBefore)
            assertEquals(image.getPixel(300, 40), sharper.getPixel(300, 40))
            logShot("adjust_exposure", brighter)
        } finally { brighter.recycle(); warmer.recycle(); sharper.recycle(); image.recycle() }
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]

    @Test fun sliderMakesOneUndoStepAndColorModeRecolorsMask() {
        deleteFolder(FOLDER)
        val image = scene()
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val (item, _) = publishFixture(bytes, "adjust_${System.nanoTime()}.png", "image/png", FOLDER, SIZE, SIZE)
        compose.setContent { EditorHost { PhotoEditorScreen(item) { } } }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("tool_Коррекция").performScrollTo().performClick()
        compose.onNodeWithTag("adjust_slider").performTouchInput {
            down(Offset(width / 2f, height / 2f))
            moveTo(Offset(width * .7f, height / 2f), delayMillis = 60)
            moveTo(Offset(width * .9f, height / 2f), delayMillis = 60)
            up()
        }
        val adjusted = state()
        val adjust = adjusted.annotations.filterIsInstance<Annotation.Adjust>()
        assertEquals("One correction expected: ${adjusted.annotations}", 1, adjust.size)
        assertTrue("Brightness did not rise: ${adjust.single().values}", adjust.single().values.exposure > .5f)
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any { it.config[PhotoRenderedStateKey].annotations == adjusted.annotations }
        }
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals("Dragging made several Undo steps", PhotoEditState(), state())
        compose.onNodeWithTag("editor_redo").performClick()

        compose.onNodeWithText("Цвет").performScrollTo().performClick()
        if (compose.onAllNodesWithTag("recolor_manual").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithTag("recolor_manual").performClick()
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            // The square photo fits the shorter side; the shirt is left of the centre on any screen shape.
            val side = minOf(width, height).toFloat()
            down(center + Offset(-side * .2f, 0f))
            moveTo(center + Offset(-side * .2f, side * .05f), delayMillis = 40)
            up()
        }
        compose.waitUntil(10_000) { state().maskStrokes.isNotEmpty() }
        compose.onNodeWithTag("recolor_apply").performClick()
        compose.waitUntil(30_000) { state().annotations.any { it is Annotation.Recolor } }
        val done = state()
        assertTrue("Mask must be cleared after recoloring", done.maskStrokes.isEmpty())
        assertTrue("Correction must stay", done.annotations.any { it is Annotation.Adjust })
    }

    private fun meanLuma(b: Bitmap): Double {
        var s = 0.0
        var n = 0
        for (y in 0 until b.height step 3) for (x in 0 until b.width step 3) { s += luma(b.getPixel(x, y)); n++ }
        return s / n
    }

    /**
     * Среднее изменение по каналам R, G, B только на самом фото (пиксели поля вокруг — цвет фона редактора — не
     * считаются): «Авто» на нормальном снимке меняет в основном сочность и объём, а не среднюю яркость.
     */
    private fun meanDiff(a: Bitmap, b: Bitmap): Double {
        val bg = a.getPixel(1, 1)
        var s = 0.0
        var n = 0
        for (y in 0 until minOf(a.height, b.height) step 3) for (x in 0 until minOf(a.width, b.width) step 3) {
            val p = a.getPixel(x, y)
            if (p == bg) continue
            val q = b.getPixel(x, y)
            for (sh in intArrayOf(16, 8, 0)) s += abs(((p shr sh) and 255) - ((q shr sh) and 255))
            n += 3
        }
        return s / n.coerceAtLeast(1)
    }

    /** The visible editor frame itself changes: «Авто» on a real photo, then «Яркость» by slider. */
    @Test fun autoAndBrightnessChangeTheVisiblePhoto() {
        deleteFolder(FOLDER)
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("photos/coffee.jpg").use { it.readBytes() }
        val (item, _) = publishFixture(bytes, "adjust_photo_${System.nanoTime()}.jpg", "image/jpeg", FOLDER, 600, 400)
        compose.setContent { EditorHost { PhotoEditorScreen(item) { } } }
        fun waitShown(expected: PhotoEditState) = compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any { it.config[PhotoRenderedStateKey].annotations == expected.annotations }
        }
        fun frame() = compose.onNodeWithTag("editor_preview").captureToImage().asAndroidBitmap()
        waitShown(PhotoEditState())
        compose.onNodeWithTag("tool_Коррекция").performScrollTo().performClick()
        val before = frame()

        compose.onNodeWithText("Авто").performScrollTo().performClick()
        compose.waitUntil(10_000) { state().annotations.any { it is Annotation.Adjust } }
        waitShown(state())
        val auto = frame()
        val autoDiff = meanDiff(before, auto)
        Log.i("AdjustTest", "auto: ${state().annotations.filterIsInstance<Annotation.Adjust>().single().values}, visible change $autoDiff")
        assertTrue("«Авто» did not visibly change the photo: $autoDiff", autoDiff > 3)
        compose.onNodeWithTag("adjust_value").assertExists()

        compose.onNodeWithTag("adjust_reset").performClick()
        waitShown(state())
        compose.onNodeWithText("Яркость").performScrollTo().performClick()
        compose.onNodeWithTag("adjust_slider").performTouchInput {
            down(Offset(width / 2f, height / 2f))
            moveTo(Offset(width * .7f, height / 2f), delayMillis = 60)
            moveTo(Offset(width * .85f, height / 2f), delayMillis = 60)
            up()
        }
        waitShown(state())
        val bright = frame()
        Log.i("AdjustTest", "brightness ${state().annotations.filterIsInstance<Annotation.Adjust>().single().values.exposure}: " +
            "mean ${meanLuma(before)} -> ${meanLuma(bright)}")
        assertTrue("«Яркость» did not brighten the visible photo", meanLuma(bright) > meanLuma(before) + 10)
        val sheet = Bitmap.createBitmap(before.width * 3, before.height, Bitmap.Config.ARGB_8888)
        Canvas(sheet).apply { drawBitmap(before, 0f, 0f, null); drawBitmap(auto, before.width.toFloat(), 0f, null); drawBitmap(bright, before.width * 2f, 0f, null) }
        logShot("adjust_visible", sheet, maxWidth = 600)
    }

    private fun correlation(a: List<Double>, b: List<Double>): Double {
        val ma = a.average(); val mb = b.average()
        var sab = 0.0; var saa = 0.0; var sbb = 0.0
        for (i in a.indices) { val da = a[i] - ma; val db = b[i] - mb; sab += da * db; saa += da * da; sbb += db * db }
        return sab / sqrt(saa * sbb)
    }

    private companion object {
        const val SIZE = 512
        const val FOLDER = "Pictures/AdjustTest/"
    }
}
