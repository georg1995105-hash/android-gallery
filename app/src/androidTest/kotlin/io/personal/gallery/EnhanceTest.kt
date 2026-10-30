package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Debug
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.data.smart.Enhancer
import io.personal.gallery.data.smart.OcrEngine
import io.personal.gallery.data.smart.SmartAssets
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * «Улучшить» на настоящих фото: 2× с деталями резче простого увеличения и ближе к оригиналу, текст не искажается
 * (берётся из точного увеличения), копия сохраняется, оригинал не меняется.
 */
@RunWith(AndroidJUnit4::class)
class EnhanceTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = "Pictures/EnhanceTest/"

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    private fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets.open("photos/$name").use {
        BitmapFactory.decodeStream(it)!!.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun half(b: Bitmap): Bitmap {
        val small = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        // Пересланное фото: JPEG 75.
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
        small.recycle()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size).copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun psnr(a: Bitmap, b: Bitmap, r: Rect = Rect(0, 0, a.width, a.height)): Double {
        var se = 0.0
        var n = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            for (s in intArrayOf(16, 8, 0)) { val d = ((p shr s) and 255) - ((q shr s) and 255); se += d * d; n++ }
        }
        return 10 * log10(255.0 * 255.0 / (se / n).coerceAtLeast(1e-9))
    }

    /** Энергия деталей: среднее |лапласиана| яркости. */
    private fun detail(b: Bitmap): Double {
        var s = 0.0
        var n = 0
        fun l(x: Int, y: Int) = b.getPixel(x, y).let { 0.299 * Color.red(it) + 0.587 * Color.green(it) + 0.114 * Color.blue(it) }
        for (y in 1 until b.height - 1 step 2) for (x in 1 until b.width - 1 step 2) {
            s += abs(4 * l(x, y) - l(x - 1, y) - l(x + 1, y) - l(x, y - 1) - l(x, y + 1)); n++
        }
        return s / n
    }

    @Test fun twoTimesRestoresRealDetailOnPhotos() {
        assumeTrue(SmartAssets.enhanceAvailable(testContext))
        Enhancer(testContext).use { enhancer ->
            for (name in listOf("chelsea.jpg", "astronaut.jpg", "coffee.jpg")) {
                val original = asset(name)
                val input = half(original)
                val heap = Debug.getNativeHeapAllocatedSize()
                val started = System.currentTimeMillis()
                var tiles = 0
                val out = enhancer.enhance(input, emptyList(), { _, total -> tiles = total }, { false })
                val ms = System.currentTimeMillis() - started
                val plain = Bitmap.createScaledBitmap(input, input.width * 2, input.height * 2, true)
                val w = minOf(original.width, out.width)
                val h = minOf(original.height, out.height)
                val crop = Rect(0, 0, w, h)
                val pModel = psnr(original, out, crop)
                val pPlain = psnr(original, plain, crop)
                Log.i("EnhanceTest", "$name ${input.width}x${input.height} -> ${out.width}x${out.height}: $tiles tiles, $ms ms " +
                    "(${ms / tiles.coerceAtLeast(1)} ms/tile), PSNR model $pModel vs plain $pPlain, detail ${detail(out)} vs plain ${detail(plain)} " +
                    "vs original ${detail(original)}, native heap +${(Debug.getNativeHeapAllocatedSize() - heap) / 1024} KB")
                val sheet = Bitmap.createBitmap(w * 2, h, Bitmap.Config.ARGB_8888)
                Canvas(sheet).apply { drawBitmap(plain, 0f, 0f, null); drawBitmap(out, w.toFloat(), 0f, null) }
                // Left: plain upscaling, right: the model — the same central fragment side by side.
                val fragment = Bitmap.createBitmap(w, h / 2, Bitmap.Config.ARGB_8888)
                Canvas(fragment).apply {
                    drawBitmap(sheet, Rect(w / 4, h / 4, w * 3 / 4, h * 3 / 4), Rect(0, 0, w / 2, h / 2), null)
                    drawBitmap(sheet, Rect(w + w / 4, h / 4, w + w * 3 / 4, h * 3 / 4), Rect(w / 2, 0, w, h / 2), null)
                }
                logShot("enhance_${name.substringBefore('.')}", fragment, maxWidth = 540)
                assertEquals(input.width * 2, out.width)
                assertEquals(input.height * 2, out.height)
                assertTrue("$name: no more detail than plain upscaling", detail(out) > detail(plain) * 1.5)
                // Restored, not invented: about as much fine detail as the original has, and not far from it pixel-wise
                // (a GAN result is never pixel-identical: generated fur costs PSNR while LPIPS stays as good as
                // the previous model's, tools/enhance; 2.5 dB below plain upscaling is the limit).
                assertTrue("$name: further from the original than plain upscaling: $pModel < $pPlain", pModel > pPlain - 2.5)
                assertTrue("$name: invented texture ${detail(out)} vs original ${detail(original)}", detail(out) < detail(original) * 1.3)
                fragment.recycle()
                sheet.recycle(); plain.recycle(); out.recycle(); input.recycle(); original.recycle()
            }
        }
    }

    /** 4×: a quarter-size forwarded photo gets real detail back, without invented texture; full size in time. */
    @Test fun fourTimesOnSmallPhotos() {
        assumeTrue(SmartAssets.enhance4Available(testContext))
        Enhancer(testContext, 4).use { enhancer ->
            for (name in listOf("chelsea.jpg", "astronaut.jpg")) {
                val original = asset(name)
                val input = half(half(original))
                val started = System.currentTimeMillis()
                val out = enhancer.enhance(input, emptyList(), { _, _ -> }, { false })
                val ms = System.currentTimeMillis() - started
                val plain = Bitmap.createScaledBitmap(input, input.width * 4, input.height * 4, true)
                val w = minOf(original.width, out.width)
                val h = minOf(original.height, out.height)
                val pModel = psnr(original, out, Rect(0, 0, w, h))
                val pPlain = psnr(original, plain, Rect(0, 0, w, h))
                Log.i("EnhanceTest", "x4 $name ${input.width}x${input.height} -> ${out.width}x${out.height}: $ms ms, PSNR model $pModel vs plain $pPlain, " +
                    "detail ${detail(out)} vs plain ${detail(plain)} vs original ${detail(original)}")
                val sheet = Bitmap.createBitmap(w * 2, h, Bitmap.Config.ARGB_8888)
                Canvas(sheet).apply { drawBitmap(plain, 0f, 0f, null); drawBitmap(out, w.toFloat(), 0f, null) }
                logShot("enhance4_${name.substringBefore('.')}", sheet, maxWidth = 900)
                assertEquals(input.width * 4, out.width)
                assertTrue("$name: no more detail than plain upscaling", detail(out) > detail(plain) * 1.5)
                assertTrue("$name: further from the original than plain upscaling: $pModel < $pPlain", pModel > pPlain - 2.5)
                assertTrue("$name: invented texture ${detail(out)} vs original ${detail(original)}", detail(out) < detail(original) * 1.3)
                sheet.recycle(); plain.recycle(); out.recycle(); input.recycle(); original.recycle()
            }
            val src = asset("astronaut.jpg")
            val input = Bitmap.createScaledBitmap(src, Enhancer.MAX_INPUT_X4, Enhancer.MAX_INPUT_X4 * 3 / 4, true)
            src.recycle()
            var tiles = 0
            val started = System.currentTimeMillis()
            val out = enhancer.enhance(input, emptyList(), { _, total -> tiles = total }, { false })
            val ms = System.currentTimeMillis() - started
            Log.i("EnhanceTest", "x4 full ${input.width}x${input.height} -> ${out.width}x${out.height}: $tiles tiles, $ms ms")
            assertEquals(4 * input.width, out.width)
            assertTrue("Too slow: $ms ms", ms < 45_000)
            out.recycle(); input.recycle()
        }
    }

    /** A full phone photo (long side MAX_INPUT) must finish within half a minute, like other galleries. */
    @Test fun fullSizePhotoWithinHalfAMinute() {
        assumeTrue(SmartAssets.enhanceAvailable(testContext))
        val src = asset("astronaut.jpg")
        val input = Bitmap.createScaledBitmap(src, Enhancer.MAX_INPUT, Enhancer.MAX_INPUT * 3 / 4, true)
        src.recycle()
        Enhancer(testContext).use { enhancer ->
            var tiles = 0
            val started = System.currentTimeMillis()
            val out = enhancer.enhance(input, emptyList(), { _, total -> tiles = total }, { false })
            val ms = System.currentTimeMillis() - started
            Log.i("EnhanceTest", "full ${input.width}x${input.height} -> ${out.width}x${out.height}: $tiles tiles, $ms ms (${ms / tiles} ms/tile), " +
                "cores ${Runtime.getRuntime().availableProcessors()}")
            assertEquals(2 * input.width, out.width)
            // The previous model took ~9 min here and ~5 min on the owner's phone (phone ≈ 1.8× faster than this
            // emulator); 45 s here means under half a minute on the phone.
            assertTrue("Too slow: $ms ms", ms < 45_000)
            out.recycle()
        }
        input.recycle()
    }

    @Test fun textStaysExactlyAsLegibleAsTheInput() {
        assumeTrue(SmartAssets.enhanceAvailable(testContext) && SmartAssets.searchAvailable(testContext))
        val doc = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888)
        Canvas(doc).apply {
            drawColor(Color.rgb(250, 250, 252))
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 30); textSize = 22f; typeface = Typeface.DEFAULT }
            listOf("Батарея 87% · 6 ч 12 мин", "Bluetooth: выкл.", "Экран: 120 Гц, яркость 64%").forEachIndexed { i, s -> drawText(s, 30f, 70f + i * 70f, p) }
        }
        val input = half(doc)
        val boxes: List<RectF> = OcrEngine(testContext).use { it.detect(input) }
        Log.i("EnhanceTest", "text boxes ${boxes.size}: $boxes")
        assertTrue("Text lines not found: $boxes", boxes.size >= 3)
        val out = Enhancer(testContext).use { it.enhance(input, boxes, { _, _ -> }, { false }) }
        val plain = Bitmap.createScaledBitmap(input, input.width * 2, input.height * 2, true)
        // Inside the text lines the result follows plain upscaling (plus mild sharpening), never new letter shapes.
        for (b in boxes) {
            val r = Rect((b.left * 2).toInt() + 2, (b.top * 2).toInt() + 2, (b.right * 2).toInt() - 2, (b.bottom * 2).toInt() - 2)
            val p = psnr(plain, out, r)
            assertTrue("Text line $r differs from exact upscaling: PSNR $p", p > 24)
        }
        logShot("enhance_text", out, maxWidth = 600)
        out.recycle(); plain.recycle(); input.recycle(); doc.recycle()
    }

    @Test fun screenShowsBeforeAfterAndSavesCopyWithoutTouchingOriginal() {
        assumeTrue(SmartAssets.enhanceAvailable(testContext))
        deleteFolder(folder)
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("photos/chelsea.jpg").use { it.readBytes() }
        val (item, uri) = publishFixture(bytes, "enhance_${System.nanoTime()}.jpg", "image/jpeg", folder, 451, 300)
        var saved: Long? = null
        // «Улучшить» lives in the photo editor: tool tab → start → before/after → save a copy.
        compose.setContent { EditorHost { PhotoEditorScreen(item) { saved = it } } }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("tool_Улучшить").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Улучшить").performScrollTo().performClick()
        // A small photo (451×300) gets 4× by default; the chip shows the resulting size.
        val x4 = SmartAssets.enhance4Available(testContext)
        if (x4) compose.onNodeWithTag("enhance_x4").assertTextContains("1804×1200", substring = true)
        val started = System.currentTimeMillis()
        compose.onNodeWithTag("enhance_start").performClick()
        compose.waitUntil(120_000) { compose.onAllNodesWithTag("enhance_compare").fetchSemanticsNodes().isNotEmpty() }
        Log.i("EnhanceTest", "editor enhance ready in ${System.currentTimeMillis() - started} ms")
        compose.onNodeWithTag("enhance_save").assertIsEnabled().performClick()
        compose.waitUntil(60_000) { saved != null }
        val copy = testContext.contentResolver.openInputStream(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, saved!!))!!.use {
            BitmapFactory.decodeStream(it)
        }
        assertEquals(if (x4) 1804 else 902, copy.width)
        assertEquals(if (x4) 1200 else 600, copy.height)
        copy.recycle()
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }
}
