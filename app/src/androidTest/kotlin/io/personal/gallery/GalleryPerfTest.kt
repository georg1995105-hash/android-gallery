package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Обычная работа на большой медиатеке (1500 фото): запуск до первой сетки, прокрутка (кадры с задержкой по
 * dumpsys gfxinfo), открытие фото, появление нового и исчезновение удалённого файла, память после повторов.
 * Числа пишутся в лог для сравнения версий; пороги — только от явных регрессий (ANR, рост памяти, секунды).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class GalleryPerfTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun shell(cmd: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun pssKb(): Long = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong()

    private fun waitGrid() {
        try {
            compose.waitUntil(60_000) { compose.onAllNodes(hasTestTag("media_grid")).fetchSemanticsNodes().isNotEmpty() && visibleFixture() != null }
        } catch (e: Throwable) {
            val library = (testContext.applicationContext as GalleryApp).container.media.library.value
            val tags = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any tag") { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.TestTag) })
                .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }.take(40)
            Log.i("GalleryPerfTest", "grid not ready: loaded ${library.loaded}, items ${library.items.size}, " +
                "first fixture in library ${ids.first() in library.byId}, tags $tags")
            throw e
        }
    }

    /** Первая видимая в сетке фикстура (порядок сетки — по дате добавления в MediaStore). */
    private fun visibleFixture(): Long? {
        val wanted = ids.toHashSet()
        val key = androidx.compose.ui.semantics.SemanticsProperties.TestTag
        fun id(c: androidx.compose.ui.semantics.SemanticsConfiguration) =
            if (c.contains(key)) c[key].removePrefix("media_").toLongOrNull() else null
        return compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("fixture") { node -> id(node.config) in wanted })
            .fetchSemanticsNodes().firstOrNull()?.let { id(it.config) }
    }

    @Test fun startScrollOpenAddDeleteAndMemory() {
        val pkg = testContext.packageName
        val scenario = compose.activityRule.scenario
        waitGrid()
        // Холодный старт процесса изнутри теста не воспроизвести; меряется пересоздание активности до первой сетки.
        val t0 = System.nanoTime()
        scenario.recreate()
        waitGrid()
        val startMs = (System.nanoTime() - t0) / 1_000_000
        val pssStart = pssKb()

        shell("dumpsys gfxinfo $pkg reset")
        val s0 = System.nanoTime()
        repeat(12) { compose.onNodeWithTag("media_grid").performTouchInput { swipeUp(durationMillis = 180) } }
        repeat(12) { compose.onNodeWithTag("media_grid").performTouchInput { swipeDown(durationMillis = 180) } }
        compose.waitForIdle()
        val scrollMs = (System.nanoTime() - s0) / 1_000_000
        val gfx = shell("dumpsys gfxinfo $pkg")
        val total = Regex("Total frames rendered: (\\d+)").find(gfx)?.groupValues?.get(1)
        val janky = Regex("Janky frames: (\\d+) \\(([\\d.]+)%\\)").find(gfx)?.let { "${it.groupValues[1]} (${it.groupValues[2]}%)" }
        val p90 = Regex("90th percentile: (\\d+)ms").find(gfx)?.groupValues?.get(1)
        val p99 = Regex("99th percentile: (\\d+)ms").find(gfx)?.groupValues?.get(1)

        // Открытие фото и возврат, 10 раз: время до страницы просмотра и рост памяти.
        val opens = ArrayList<Long>()
        repeat(10) {
            val o = System.nanoTime()
            compose.onAllNodesWithTag("media_${visibleFixture()}").onFirst().performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("viewer_pager")).fetchSemanticsNodes().isNotEmpty() }
            opens += (System.nanoTime() - o) / 1_000_000
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("viewer_pager")).fetchSemanticsNodes().isEmpty() }
        }
        Runtime.getRuntime().gc()
        val pssAfter = pssKb()

        // Новый файл появляется без полного пересканирования, удалённый исчезает.
        val a = System.nanoTime()
        val added = insert(10_000, System.currentTimeMillis())
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("media_$added")).fetchSemanticsNodes().isNotEmpty() }
        val addMs = (System.nanoTime() - a) / 1_000_000
        val d = System.nanoTime()
        testContext.contentResolver.delete(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, added), null, null)
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("media_$added")).fetchSemanticsNodes().isEmpty() }
        val deleteMs = (System.nanoTime() - d) / 1_000_000

        Log.i("GalleryPerfTest", "photos ${ids.size}: start $startMs ms; scroll 24 swipes $scrollMs ms, frames $total, janky $janky, " +
            "p90 ${p90}ms, p99 ${p99}ms; open viewer ${opens.sorted()[opens.size / 2]} ms median (${opens.minOrNull()}..${opens.maxOrNull()}); " +
            "add visible $addMs ms, delete gone $deleteMs ms; PSS start ${pssStart / 1024} MB, after 10 opens ${pssAfter / 1024} MB")
        val anr = shell("dumpsys activity processes").contains("notResponding=true")
        assertTrue("ANR reported", !anr)
        assertTrue("Start too slow: $startMs ms", startMs < 15_000)
        assertTrue("Opening a photo too slow", opens.sorted()[opens.size / 2] < 3_000)
        assertTrue("Memory grows with opening photos: ${pssStart / 1024} -> ${pssAfter / 1024} MB", pssAfter - pssStart < 60 * 1024)
        assertTrue("New file appeared too late: $addMs ms", addMs < 10_000)
    }

    companion object {
        private const val COUNT = 1500
        private const val FOLDER = "Pictures/GalleryPerfTest/"
        private val ids = mutableListOf<Long>()
        private val resolver get() = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

        private fun insert(i: Int, takenMs: Long): Long {
            val bitmap = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.HSVToColor(floatArrayOf((i * 37 % 360).toFloat(), 0.5f, 0.85f)))
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "perf_$i.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
            resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            bitmap.recycle()
            return ContentUris.parseId(uri)
        }

        @JvmStatic @BeforeClass fun createFixtures() {
            cleanup()
            val base = System.currentTimeMillis() - 120_000L
            for (i in 0 until COUNT) ids += insert(i, base - i * 60_000L)
        }

        @JvmStatic @AfterClass fun cleanup() {
            resolver.delete(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(FOLDER))
            ids.clear()
        }
    }
}
