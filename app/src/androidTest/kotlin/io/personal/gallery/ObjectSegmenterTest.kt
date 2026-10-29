package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.data.inpaint.ObjectSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.hypot

/**
 * Автовыделение объекта (SAM 2.1) на «постере»: значок-круг в плашке и надпись на светлом фоне —
 * как фото владельца, где ластик оставлял следы недокрашенного значка.
 */
@RunWith(AndroidJUnit4::class)
class ObjectSegmenterTest {
    private val w = 1086
    private val h = 1448
    private val cx = 100f
    private val cy = 425f
    private val r = 47f

    private fun poster(): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(222, 232, 235))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(236, 243, 245)
        c.drawRoundRect(30f, 345f, 530f, 685f, 28f, 28f, paint)
        paint.color = Color.rgb(44, 112, 118)
        c.drawCircle(cx, cy, r, paint)
        paint.color = Color.WHITE
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        c.drawArc(cx - 22, cy - 18, cx + 22, cy + 22, 20f, 140f, false, paint)
        paint.style = Paint.Style.FILL
        c.drawCircle(cx - 10, cy - 8, 4f, paint)
        c.drawCircle(cx + 10, cy - 8, 4f, paint)
        paint.color = Color.rgb(28, 40, 44)
        paint.textSize = 32f
        paint.isFakeBoldText = true
        c.drawText("Anapiev", 60f, 530f, paint)
        c.drawText("Tahir", 60f, 568f, paint)
        return b
    }

    /** Закрашенные контуры → маска w×h (как их рисует ластик, без обводки). */
    private fun raster(strokes: List<MaskStroke>): BooleanArray {
        val m = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val c = Canvas(m)
        val paint = Paint().apply { color = Color.WHITE }
        for (s in strokes) {
            val p = Path()
            s.points.forEachIndexed { i, pt -> if (i == 0) p.moveTo(pt.x * w, pt.y * h) else p.lineTo(pt.x * w, pt.y * h) }
            p.close()
            c.drawPath(p, paint)
        }
        val bytes = ByteBuffer.allocate(m.rowBytes * h).also { m.copyPixelsToBuffer(it) }
        val out = BooleanArray(w * h) { (bytes.get((it / w) * m.rowBytes + it % w).toInt() and 255) > 127 }
        m.recycle()
        return out
    }

    private fun icon() = BooleanArray(w * h) { hypot(it % w + 0.5f - cx, it / w + 0.5f - cy) <= r }

    @Test
    fun tapAndRoughStrokeSelectWholeIconWithoutBackground() {
        val context = testContext
        assertTrue("Модели SAM 2.1 нет в сборке", ObjectSegmenter.isAvailable(context))
        val image = poster()
        val segmenter = ObjectSegmenter(context)
        try {
            val gt = icon()
            val gtArea = gt.count { it }

            val tap = MaskStroke(listOf(NPoint(cx / w, cy / h)), 0.03f, false)
            var start = System.nanoTime()
            val byTap = segmenter.detect("poster", { image }, tap)
            val tapMs = (System.nanoTime() - start) / 1_000_000
            val encoderMs = segmenter.lastEncoderMs
            assertTrue("Касание не нашло значок", byTap.isNotEmpty() && byTap.all { it.fill })
            val m = raster(byTap)
            val inter = gt.indices.count { gt[it] && m[it] }
            val union = gt.indices.count { gt[it] || m[it] }
            val iou = inter.toFloat() / union
            Log.i(TAG, "tap: ${byTap.size} outlines, ${byTap.sumOf { it.points.size }} points, IoU=$iou, $tapMs ms (encoder $encoderMs ms)")
            assertTrue("Значок выделен неточно: IoU=$iou", iou > 0.8f)

            // Повторное касание по выделенному: следующий вариант заметно крупнее (плашка) или ничего.
            val bigger = segmenter.detect("poster", { image }, tap, larger = byTap)
            val biggerArea = raster(bigger).count { it }
            Log.i(TAG, "tap again: ${bigger.size} outlines, area ${biggerArea.toFloat() / (w * h)} vs ${m.count { it }.toFloat() / (w * h)}")
            assertTrue("Повторное касание не крупнее: $biggerArea", bigger.isEmpty() || biggerArea > m.count { it } * 1.15f)

            // Небрежный мазок через треть значка: выделяется весь значок, а не только закрашенное.
            val partial = MaskStroke(listOf(NPoint((cx - 25) / w, (cy - 5) / h), NPoint((cx + 18) / w, (cy + 3) / h)), 0.012f, false)
            start = System.nanoTime()
            val byStroke = segmenter.detect("poster", { error("Кодировщик не должен пересчитываться для того же кадра") }, partial)
            val strokeMs = (System.nanoTime() - start) / 1_000_000
            assertEquals(0L, segmenter.lastEncoderMs)
            val sm = raster(byStroke)
            val cover = gt.indices.count { gt[it] && sm[it] }.toFloat() / gtArea
            val leak = sm.indices.count { sm[it] && hypot(it % w + 0.5f - cx, it / w + 0.5f - cy) > r + 12 }.toFloat() / gtArea
            Log.i(TAG, "stroke: cover=$cover leak=$leak, $strokeMs ms")
            assertTrue("Мазок через часть значка не выделил его целиком: $cover", cover > 0.95f)
            assertTrue("Выделение захватило фон: $leak", leak < 0.3f)

            // Касание по пустому фону: либо ничего, либо небольшая область — не весь кадр.
            val empty = segmenter.detect("poster", { image }, MaskStroke(listOf(NPoint(0.5f, 0.12f)), 0.03f, false))
            val emptyArea = raster(empty).count { it }.toFloat() / (w * h)
            Log.i(TAG, "background tap: ${empty.size} outlines, area=$emptyArea")
            assertTrue("Касание по фону выделило полкадра: $emptyArea", emptyArea < 0.5f)
        } finally {
            segmenter.close()
            image.recycle()
        }
    }

    @Test
    fun preparedFrameMakesTapUseOnlyDecoder() {
        val image = poster()
        val segmenter = ObjectSegmenter(testContext)
        try {
            var start = System.nanoTime()
            segmenter.prepare("poster", { image })
            val prepareMs = (System.nanoTime() - start) / 1_000_000
            val encoderMs = segmenter.lastEncoderMs
            assertTrue("Кодировщик не посчитан заранее", encoderMs > 0)
            val tap = MaskStroke(listOf(NPoint(cx / w, cy / h)), 0.03f, false)
            // Касание того же кадра: «отмена устаревшего» не трогает готовый кадр, кодировщик не пересчитывается.
            segmenter.cancelStale("poster")
            start = System.nanoTime()
            val found = segmenter.detect("poster", { error("Кодировщик не должен пересчитываться для того же кадра") }, tap)
            val tapMs = (System.nanoTime() - start) / 1_000_000
            Log.i(TAG, "prepared: prepare $prepareMs ms (encoder $encoderMs ms), tap $tapMs ms")
            assertTrue("Касание не нашло значок", found.isNotEmpty())
            assertEquals(0L, segmenter.lastEncoderMs)

            // Касание во время заранее начатого расчёта того же кадра ждёт его, а не начинает заново.
            val other = poster()
            val background = Thread { runCatching { segmenter.prepare("other", { other }) } }.apply { start() }
            Thread.sleep(300)
            segmenter.cancelStale("other")
            val again = segmenter.detect("other", { error("Расчёт заранее того же кадра должен использоваться") }, tap)
            background.join()
            assertTrue("Касание во время расчёта заранее не нашло значок", again.isNotEmpty())
            other.recycle()
        } finally {
            segmenter.close()
            image.recycle()
        }
    }

    @Test
    fun editorOwnedCompositesAreReleasedButCachedFrameNeedsNoNewBitmap() {
        val image = poster()
        ObjectSegmenter(testContext, recycleImages = true).use { segmenter ->
            segmenter.prepare("owned", { image })
            assertTrue("Editor composite leaked after encoding", image.isRecycled)
            val tap = MaskStroke(listOf(NPoint(cx / w, cy / h)), 0.03f, false)
            val found = segmenter.detect("owned", { error("Cached encoding must not allocate another composite") }, tap)
            assertTrue(found.isNotEmpty())
        }
    }

    private companion object {
        const val TAG = "ObjectSegmenterTest"
    }
}
