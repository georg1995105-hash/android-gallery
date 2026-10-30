package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Debug
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.search.SearchText
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.data.smart.OcrEngine
import io.personal.gallery.data.smart.SmartAssets
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.tools.SearchScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Умный поиск на настоящих фото: кошка, кофе, астронавт; текст на документе и скриншоте (OCR, русский). */
@RunWith(AndroidJUnit4::class)
class SearchTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = "Pictures/SearchTest/"
    private val container get() = (testContext.applicationContext as GalleryApp).container

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    private fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets.open("photos/$name").use { it.readBytes() }

    private fun document(lines: List<String>, w: Int = 1100, h: Int = 700): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(248, 246, 240))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 35); textSize = 40f; typeface = Typeface.SERIF }
        lines.forEachIndexed { i, s -> c.drawText(s, 60f, 110f + i * 80f, p) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray().also { bmp.recycle() }
    }

    private fun publish(bytes: ByteArray, name: String, w: Int, h: Int): MediaItem =
        publishFixture(bytes, "${name}_${System.nanoTime()}.jpg", "image/jpeg", folder, w, h).first

    @Test fun ocrReadsRussianTextOnPhotoAndDocument() {
        assumeTrue(SmartAssets.searchAvailable(testContext))
        val lines = listOf("Паспорт гражданина", "Нимесулид 100 мг", "Счёт на оплату № 1452")
        val bytes = document(lines)
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val started = System.currentTimeMillis()
        val text = OcrEngine(testContext).use { ocr -> ocr.read(bmp, ocr.detect(bmp)) }
        Log.i("SearchTest", "ocr ${System.currentTimeMillis() - started} ms: $text")
        val tokens = SearchText.tokens(text.joinToString(" "))
        for (word in listOf("паспорт", "гражданина", "нимесулид", "100", "счет", "оплату", "1452")) {
            assertTrue("«$word» not read: $text", tokens.any { SearchText.matches(word, it) })
        }
        bmp.recycle()
    }

    @Test fun indexFindsCatCoffeeAndTextAndUpdatesIncrementally() {
        assumeTrue(SmartAssets.searchAvailable(testContext))
        deleteFolder(folder)
        val cat = publish(asset("chelsea.jpg"), "cat", 451, 300)
        val coffee = publish(asset("coffee.jpg"), "coffee", 600, 400)
        val astronaut = publish(asset("astronaut.jpg"), "person", 512, 512)
        val doc = publish(document(listOf("Договор аренды квартиры", "Махачкала, ул. Ленина 12")), "doc", 1100, 700)
        container.media.setAccess(MediaAccess.FULL)
        container.media.requestRefresh()
        val ids = listOf(cat.id, coffee.id, astronaut.id, doc.id)
        compose.waitUntil(30_000) { container.media.library.value.loaded && ids.all { it in container.media.library.value.byId } }
        val indexer = container.searchIndex
        val heapBefore = Debug.getNativeHeapAllocatedSize()
        val started = System.currentTimeMillis()
        compose.setContent { EditorHost { SearchScreen(RevealState(), onBack = {}, onOpen = { _, _ -> }) } }
        compose.waitUntil(600_000) { !indexer.state.value.running && ids.all { indexer.isIndexed(it) } }
        val total = container.media.library.value.items.count { !it.isVideo }
        Log.i("SearchTest", "indexed $total photos in ${System.currentTimeMillis() - started} ms, native heap +${(Debug.getNativeHeapAllocatedSize() - heapBefore) / 1024} KB")
        fun found(q: String) = runBlocking { indexer.search(q).map { it.id } }
        val cats = found("кошка")
        Log.i("SearchTest", "concepts: " + listOf(cat, coffee, astronaut, doc).joinToString { item ->
            val e = indexer.debugEntry(item.id)
            "${item.displayName}: " + (e?.concepts?.indices?.joinToString { k -> indexer.vocabulary.labels[e.concepts[k]] + " " + "%.2f".format(e.probs[k]) } ?: "-")
        })
        Log.i("SearchTest", "кошка -> $cats; кофе -> ${found("кофе")}; договор -> ${found("договор")}; человек -> ${found("человек")}")
        assertTrue("cat not found: $cats", cat.id in cats)
        assertTrue("document found as a cat", doc.id !in cats && coffee.id !in cats)
        assertTrue(coffee.id in found("кофе"))
        assertTrue(doc.id in found("договор аренды"))
        assertTrue(doc.id in found("Махачкала"))
        assertTrue("person not found by the relaxed rule", astronaut.id in found("человек"))

        // UI: the query shows results from the index.
        compose.onNodeWithTag("search_query").performTextInput("кошка")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_${cat.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search_count").assertTextContains("Найдено", substring = true)
        logShot("search_ui", compose.onRoot().captureToImage().asAndroidBitmap(), maxWidth = 540)

        // Incremental: a new photo is indexed alone, the rest comes from the cache.
        val again = System.currentTimeMillis()
        val second = publish(asset("chelsea.jpg").let { b -> b + ByteArray(16) }, "cat2", 451, 300)
        container.media.requestRefresh()
        compose.waitUntil(30_000) { second.id in container.media.library.value.byId }
        indexer.start(container.media.library.value.items)
        compose.waitUntil(120_000) { !indexer.state.value.running && indexer.isIndexed(second.id) }
        assertTrue(second.id in found("кот"))
        Log.i("SearchTest", "incremental: ${indexer.state.value.total} new, ${System.currentTimeMillis() - again} ms")
        assertTrue("Only the new photo must be indexed: ${indexer.state.value.total}", indexer.state.value.total <= 2)
    }
}
