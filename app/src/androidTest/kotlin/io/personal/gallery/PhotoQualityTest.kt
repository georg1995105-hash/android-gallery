package io.personal.gallery

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.*
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.ui.editor.photo.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

/** Pixel comparisons use decoded originals, not compressed-file equality. No owner media is read. */
@RunWith(AndroidJUnit4::class)
class PhotoQualityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val media = mutableListOf<Uri>()
    private val files = mutableListOf<File>()
    private fun read(uri: Uri) = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) {
        d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.isMutableRequired = true
    }
    private fun bytes(uri: Uri) = resolver.openInputStream(uri)!!.use { it.readBytes() }
    private fun publish(file: File, mime: String): Pair<MediaItem, Uri> {
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "quality_${System.nanoTime()}.${if (mime == "image/png") "png" else "jpg"}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PhotoQualityTest/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })!!.also { media += it }
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return MediaItem(ContentUris.parseId(uri), MediaStore.VOLUME_EXTERNAL_PRIMARY, false, mime, file.name,
            1_750_000_000_123L, DateSource.TAKEN, 0, 0, 0, 0, 0, file.length(), 1, "PhotoQualityTest", "Pictures/PhotoQualityTest/") to uri
    }
    private fun fixture(bitmap: Bitmap, mime: String = "image/png"): Pair<MediaItem, Uri> {
        val file = File(context.cacheDir, "quality_${System.nanoTime()}").also { files += it }
        file.outputStream().use { assertTrue(bitmap.compress(if (mime == "image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 100, it)) }
        bitmap.recycle()
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_MAKE, "QualityFixture"); saveAttributes() }
        return publish(file, mime)
    }
    private fun photo(): Bitmap = instrumentation.context.assets.open("quality/urban-texture.png").use { BitmapFactory.decodeStream(it)!! }
    private fun export(item: MediaItem, source: EditorSource, state: PhotoEditState, patches: Map<String, Bitmap>, format: PhotoExportFormat): Uri {
        val id = runBlocking { PhotoExporter.export(context, item, source, state, 1f, patches, format) }
        assertNotEquals(item.id, id)
        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).also { media += it }
    }
    private fun pattern(w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = Color.rgb((x * 37 + y * 3) and 255, (x + y * 17) and 255, if ((x + y) % 2 == 0) 220 else 30)
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }
    private fun diff(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    @After fun cleanup() { media.forEach { resolver.delete(it, null, null) }; files.forEach { it.delete() } }

    @Test fun fullResolutionPngKeepsEveryPixelOutsideModelHoleAndIdentityAvoidsResampling() {
        val (item, uri) = fixture(pattern(4096, 3072))
        val originalBytes = bytes(uri)
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val full = read(uri)
        assertEquals(2048, source.preview.width)
        val oldIdentity = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
        Canvas(oldIdentity).drawBitmap(full, Matrix(), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        assertTrue("Baseline identity draw changed SDR pixels", full.sameAs(oldIdentity))
        oldIdentity.recycle()
        val region = NRect(.375f, .25f, .625f, 1792f / 3072)
        val strokes = listOf(MaskStroke(listOf(NPoint(.48f, .47f), NPoint(.52f, .49f)), .03f, false))
        val a = Annotation.Inpaint(region, strokes, "test")
        val patch = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        // Reproduce the old first tile independently; record exact bounds/alpha before the fix.
        val emptyHard = Bitmap.createBitmap(533, 533, Bitmap.Config.ALPHA_8)
        val alphaOffset = IntArray(2)
        val oldAlpha = emptyHard.extractAlpha(Paint().apply {
            maskFilter = BlurMaskFilter(6.144f, BlurMaskFilter.Blur.INNER)
        }, alphaOffset)
        val oldLayer = Bitmap.createBitmap(533, 533, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        Canvas(oldLayer).drawBitmap(oldAlpha, alphaOffset[0].toFloat(), alphaOffset[1].toFloat(), Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        Log.i("PhotoQualityTest", "Legacy empty tile: mask=${oldAlpha.width}x${oldAlpha.height}, offset=${alphaOffset.contentToString()}, " +
            "hardAlpha=${Color.alpha(emptyHard.getPixel(0,0))}, filteredAlpha=${Color.alpha(oldAlpha.getPixel(0,0))}, " +
            "layerCorner=${Integer.toHexString(oldLayer.getPixel(0,0))}; densities=${emptyHard.density}/${oldAlpha.density}/${oldLayer.density}/${full.density}")
        val rgbaZero = Bitmap.createBitmap(533, 533, Bitmap.Config.ARGB_8888)
        val rgbaLayer = Bitmap.createBitmap(533, 533, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        Canvas(rgbaLayer).drawBitmap(rgbaZero, null, Rect(0, 0, 533, 533), Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        assertEquals("A8 coverage behavior unexpectedly changed", Color.MAGENTA, oldLayer.getPixel(0, 0))
        assertEquals("RGBA zero alpha must clear DST_IN", 0, rgbaLayer.getPixel(0, 0))
        Log.i("PhotoQualityTest", "DST_IN: empty A8 keeps opaque magenta; empty RGBA clears to alpha=0")
        rgbaZero.recycle(); rgbaLayer.recycle()
        emptyHard.recycle(); oldAlpha.recycle(); oldLayer.recycle()
        val state = PhotoEditState(annotations = listOf(a))
        val patches = mapOf("test" to patch)
        val comp = PhotoRenderer.composite(full, state.annotations, full.width, full.height, scale = 1f, patches = patches)
        assertSame(comp, PhotoRenderer.transform(comp, EditGeometry.of(full.width, full.height, state.crop), 0f, 0f, 1f, true))
        // A 1024 px square hole-mask raster. Any zero-alpha pixel, even inside model context, is protected.
        val hard = PhotoRenderer.modelMask(strokes, region, full.width, full.height, 1024)
        val savedUri = export(item, source, state, patches, PhotoExportFormat.PNG)
        val saved = read(savedUri)
        assertEquals(4096, saved.width); assertEquals(3072, saved.height)
        assertTrue("PNG changed rendered pixels", comp.sameAs(saved))
        // Inside the hole the patch is applied with photo-matched grain (InpaintGrain, σ ≤ MAX_SIGMA).
        val inside = saved.getPixel(2048, 1475)
        val grainDiff = maxOf(kotlin.math.abs(Color.red(inside) - 255), kotlin.math.abs(Color.green(inside)),
            kotlin.math.abs(Color.blue(inside) - 255))
        assertTrue("Inside the hole the patch must actually be applied: ${Integer.toHexString(inside)}",
            grainDiff <= (InpaintGrain.MAX_SIGMA * InpaintGrain.SHARE * 3.5f).toInt() + 1)
        var outside = 0
        val beforeRow = IntArray(full.width); val afterRow = IntArray(full.width)
        for (y in 0 until full.height) {
            full.getPixels(beforeRow, 0, full.width, 0, y, full.width, 1)
            saved.getPixels(afterRow, 0, full.width, 0, y, full.width, 1)
            for (x in 0 until full.width) {
                val mx = x - 1536; val my = y - 768
                if (mx !in 0 until 1024 || my !in 0 until 1024 || Color.alpha(hard.getPixel(mx, my)) == 0) {
                    if (beforeRow[x] != afterRow[x]) fail("Outside model hole: $x,$y; before=${Integer.toHexString(beforeRow[x])}, after=${Integer.toHexString(afterRow[x])}, hard=${if (mx in 0 until 1024 && my in 0 until 1024) Color.alpha(hard.getPixel(mx,my)) else -1}")
                    outside++
                }
            }
        }
        assertTrue(outside > full.width * full.height * .98)
        assertArrayEquals(originalBytes, bytes(uri))
        assertEquals("QualityFixture", resolver.openInputStream(savedUri)!!.use { ExifInterface(it).getAttribute(ExifInterface.TAG_MAKE) })
        Log.i("PhotoQualityTest", "4096x3072 PNG: outside hole $outside pixels exact; original bytes exact; identity buffer reused")
        listOf(source.preview, full, comp, saved, hard, patch).forEach { it.recycle() }
    }

    @Test fun tiledFeatherRespectsErasedHoleAndCrossesBothTileAxes() {
        val full = pattern(1024, 1024)
        val strokes = listOf(
            MaskStroke(listOf(NPoint(.35f, .45f), NPoint(.65f, .55f)), .12f, false),
            MaskStroke(listOf(NPoint(.5f, .5f)), .05f, true),
        )
        val patch = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val annotation = Annotation.Inpaint(NRect.FULL, strokes, "erase")
        val output = PhotoRenderer.composite(full, listOf(annotation), 1024, 1024, scale = 1f, patches = mapOf("erase" to patch))
        val hard = PhotoRenderer.modelMask(strokes, NRect.FULL, 1024, 1024, 1024)
        assertEquals("Erased centre was modified", full.getPixel(512, 512), output.getPixel(512, 512))
        var changed = 0
        for (y in 0 until 1024) for (x in 0 until 1024) {
            val before = full.getPixel(x, y); val after = output.getPixel(x, y)
            if (Color.alpha(hard.getPixel(x, y)) == 0 && before != after) fail("Mask/erase support violated at $x,$y")
            if (before != after) changed++
        }
        assertTrue("Patch was not applied", changed > 20_000)
        Log.i("PhotoQualityTest", "Two-axis tiled feather/erase: $changed edited pixels; all zero-alpha pixels exact")
        listOf(full, output, hard, patch).forEach { it.recycle() }
    }

    @Test fun photographicLamaTwoMaskSizesSaveLosslessOutsideAndImproveJpegEncoding() {
        val (item, uri) = fixture(photo(), "image/jpeg")
        val originalBytes = bytes(uri)
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val full = read(uri)
        val annotations = mutableListOf<Annotation>()
        val patches = mutableMapOf<String, Bitmap>()
        LamaInpainter(context).use { model ->
            for ((point, width) in listOf(NPoint(.32f, .35f) to .018f, NPoint(.69f, .65f) to .075f)) {
                val result = ObjectRemover.remove(context, uri, source, annotations, patches,
                    listOf(MaskStroke(listOf(point), width, false)), model)
                annotations += result.annotation; patches[result.annotation.patchKey] = result.patch
                Log.i("PhotoQualityTest", "Photographic mask $width, region=${result.annotation.region}, modelMs=${result.modelMs}")
            }
        }
        val state = PhotoEditState(annotations = annotations)
        val expected = PhotoRenderer.composite(full, annotations, full.width, full.height, scale = 1f, patches = patches)
        val png = read(export(item, source, state, patches, PhotoExportFormat.PNG))
        assertTrue("Photographic PNG differs before/after encoding", expected.sameAs(png))
        val jpg = read(export(item, source, state, patches, PhotoExportFormat.JPEG))
        val oldFile = File(context.cacheDir, "quality_old95.jpg").also { files += it }
        oldFile.outputStream().use { expected.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val old = read(Uri.fromFile(oldFile))
        var nowError = 0L; var oldError = 0L; var count = 0
        val inpaints = annotations.filterIsInstance<Annotation.Inpaint>()
        fun support(a: Annotation.Inpaint, x: Int, y: Int): Boolean {
            val px = x + .5f
            val py = y + .5f
            val side = maxOf(a.region.width * full.width, a.region.height * full.height)
            // The object margin (halo, letter outline) is replaced with the selection; it is part of the model hole.
            return (a.strokes + a.margin).filter { !it.erase }.any { stroke ->
                // Adaptive margins are filled contours, not dots. Independently check their interiors
                // and segment distances; retain the two-pixel guard for rasterization at the boundary.
                if (stroke.fill && ObjectMask.contains(stroke.points, NPoint(px / full.width, py / full.height))) return@any true
                val radius = stroke.width * maxOf(full.width, full.height) / 2 +
                    (if (stroke.exact) 0f else InpaintMath.dilationPx(side)) + 2
                stroke.points.indices.any { index ->
                    val p = stroke.points[index]
                    val q = stroke.points.getOrElse(index + 1) { if (stroke.fill) stroke.points.first() else p }
                    val ax = p.x * full.width; val ay = p.y * full.height
                    val dx = (q.x - p.x) * full.width; val dy = (q.y - p.y) * full.height
                    val length = dx * dx + dy * dy
                    val t = if (length > 0f) (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0f, 1f) else 0f
                    kotlin.math.hypot(px - ax - t * dx, py - ay - t * dy) <= radius
                }
            }
        }
        for (y in 0 until full.height) for (x in 0 until full.width) {
            if (inpaints.any { support(it, x, y) }) continue
            assertEquals("Pixel outside the complete mask changed at $x,$y", full.getPixel(x, y), png.getPixel(x, y))
            nowError += diff(full.getPixel(x, y), jpg.getPixel(x, y))
            oldError += diff(full.getPixel(x, y), old.getPixel(x, y)); count++
        }
        assertTrue("Outside-mask comparison covered too little of the photo: $count", count > full.width * full.height * .9)
        assertTrue("JPEG100 error $nowError should improve on JPEG95 $oldError", nowError < oldError)
        Log.i("PhotoQualityTest", "Photographic outside-mask RGB MAE: JPEG100=${nowError.toDouble() / count / 3}, JPEG95=${oldError.toDouble() / count / 3}; PNG exact")
        assertEquals(full.width, jpg.width); assertEquals(full.height, jpg.height)
        assertArrayEquals(originalBytes, bytes(uri))
        for ((name, bitmap) in listOf("original" to full, "lama-png" to png, "jpeg100" to jpg, "jpeg95" to old)) {
            saveQualityEvidence("$name.png", bitmap)
        }
        listOf(source.preview, full, expected, png, jpg, old).forEach { it.recycle() }; patches.values.forEach { it.recycle() }
    }

    @Test fun zoomedPreviewReadsOriginalDetailAndBoundsMemory() {
        val (item, uri) = fixture(pattern(4096, 3072))
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val viewport = PhotoViewport(8f, 0f, 0f)
        val detail = PhotoDetailPreview.read(context, uri, source, PhotoEditState(), viewport, 1024f, 768f, emptyMap())!!
        assertTrue(detail.bitmap.width <= 2048 && detail.bitmap.height <= 2048)
        val full = read(uri)
        for (y in 0 until detail.bitmap.height step 7) for (x in 0 until detail.bitmap.width step 7) {
            assertEquals(full.getPixel(detail.region.left + x, detail.region.top + y), detail.bitmap.getPixel(x, y))
        }
        val actual = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
        detail.draw(Canvas(actual), source, PhotoEditState(), viewport, 1024f, 768f)
        val expected = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
        Canvas(expected).drawBitmap(full, Matrix().apply { setScale(2f, 2f); postTranslate(-3584f, -2688f) }, Paint(Paint.FILTER_BITMAP_FLAG))
        assertTrue("Detail display mapping differs from full-original mapping", expected.sameAs(actual))
        actual.recycle(); expected.recycle()
        assertNull(PhotoDetailPreview.read(context, uri, source, PhotoEditState(), PhotoViewport(), 1024f, 768f, emptyMap()))
        Log.i("PhotoQualityTest", "8x detail: ${detail.region} -> ${detail.bitmap.width}x${detail.bitmap.height}, original pixels exact")
        listOf(full, source.preview, detail.bitmap).forEach { it.recycle() }
    }

    @Test fun wideColorPngRetainsProfileAndPixels() {
        val cs = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888, false, cs)
        Canvas(bitmap).drawRect(0f, 0f, 640f, 480f, Paint().apply {
            setColor(Color.pack(.95f, .12f, .1f, 1f, cs))
        })
        val (item, uri) = fixture(bitmap)
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val original = read(uri)
        val saved = read(export(item, source, PhotoEditState(), emptyMap(), PhotoExportFormat.PNG))
        assertEquals(original.colorSpace, saved.colorSpace)
        assertTrue(original.sameAs(saved))
        val jpeg = read(export(item, source, PhotoEditState(), emptyMap(), PhotoExportFormat.JPEG))
        assertEquals(original.colorSpace, jpeg.colorSpace)
        Log.i("PhotoQualityTest", "PNG/JPEG color space: ${saved.colorSpace} / ${jpeg.colorSpace}")
        listOf(source.preview, original, saved, jpeg).forEach { it.recycle() }
    }

    @Test fun ultraHdrIsDetectedAndExportDoesNotReuseStaleGainmap() {
        if (Build.VERSION.SDK_INT < 34) return
        val bitmap = pattern(640, 480)
        val gain = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        bitmap.setGainmap(Gainmap(gain).apply { setRatioMax(2f, 2f, 2f); setDisplayRatioForFullHdr(2f) })
        val (item, uri) = fixture(bitmap, "image/jpeg")
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        assertTrue("Ultra HDR warning missing", source.hasGainmap)
        val savedUri = export(item, source, PhotoEditState(), emptyMap(), PhotoExportFormat.JPEG)
        val saved = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, savedUri)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        assertFalse(saved.hasGainmap())
        assertEquals(640, saved.width); assertEquals(480, saved.height)
        source.preview.recycle(); saved.recycle(); gain.recycle()
    }

    /** Make a valid 200 MP file with one row of memory, not a 200 MP bitmap. */
    @Test fun twoHundredMegapixelPlanWarnsInsteadOfSilentlyReducingAndZoomReadsRegion() {
        val w = 20000; val h = 10000
        val file = File(context.cacheDir, "quality_200mp.png").also { files += it }
        DataOutputStream(file.outputStream()).use { out ->
            out.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                val tag = type.toByteArray(Charsets.US_ASCII)
                out.writeInt(data.size); out.write(tag); out.write(data)
                val crc = CRC32().apply { update(tag); update(data) }; out.writeInt(crc.value.toInt())
            }
            val header = ByteArrayOutputStream().also { buf -> DataOutputStream(buf).use {
                it.writeInt(w); it.writeInt(h); it.write(byteArrayOf(8, 2, 0, 0, 0))
            } }.toByteArray()
            chunk("IHDR", header)
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { zip ->
                val row = ByteArray(1 + w * 3) { if (it == 0) 0 else (it % 251).toByte() }
                repeat(h) { zip.write(row) }
            }
            chunk("IDAT", compressed.toByteArray()); chunk("IEND", byteArrayOf())
        }
        val (item, uri) = publish(file, "image/png")
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        assertEquals(w, source.srcWidth); assertEquals(h, source.srcHeight)
        val plan = PhotoExporter.plan(context, source, PhotoEditState())
        assertTrue("200 MP should offer an explicit memory choice", plan.reduced)
        assertEquals(w, plan.fullWidth); assertEquals(h, plan.fullHeight)
        val detail = PhotoDetailPreview.read(context, uri, source, PhotoEditState(), PhotoViewport(8f, 0f, 0f),
            1024f, 768f, emptyMap())!!
        assertTrue(detail.bitmap.allocationByteCount <= 2048 * 2048 * 4)
        Log.i("PhotoQualityTest", "200 MP: full ${plan.fullWidth}x${plan.fullHeight}, needs ${plan.neededMb} MB, budget ${plan.budgetMb} MB, explicit choice ${plan.width}x${plan.height}; detail ${detail.bitmap.width}x${detail.bitmap.height}")
        source.preview.recycle(); detail.bitmap.recycle()
    }
}
