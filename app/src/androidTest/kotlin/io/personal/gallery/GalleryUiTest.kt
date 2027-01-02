package io.personal.gallery

import androidx.activity.compose.setContent
import androidx.media3.common.Player
import io.personal.gallery.ui.viewer.VideoPage
import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smoke-тесты на эмуляторе с синтетическими картинками (личные файлы не используются).
 * Фикстуры создаются приложением в Pictures/GalleryUiTest и удаляются после тестов.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class GalleryUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun waitForGrid() {
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("media_grid")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("media_${fixtureIds.first()}")).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasTestTag("media_${fixtureIds.last()}")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun selectionCount(): Int {
        val node = compose.onNodeWithTag("selection_count").fetchSemanticsNode()
        val text = node.config[SemanticsProperties.Text].joinToString("") { it.text }
        return text.removePrefix("Выбрано: ").trim().toInt()
    }

    @Test
    fun managementThemesActuallyRenderWithCompactBars() {
        compose.onNodeWithTag("tab_photos").performClick()
        waitForGrid()
        val starting = io.personal.gallery.ui.theme.GalleryColors.theme
        val expected = listOf("taiga" to 0x0F3029, "tide" to 0x122749, "titan" to 0x303840, "stone" to 0x27323F)
        val seen = mutableSetOf<Int>()
        val density = compose.activity.resources.displayMetrics.density
        fun distance(color: Int, ref: Int) = kotlin.math.abs(Color.red(color)-Color.red(ref)) +
            kotlin.math.abs(Color.green(color)-Color.green(ref)) + kotlin.math.abs(Color.blue(color)-Color.blue(ref))
        try {
            // Real former .75 preference, loaded through the production SettingsStore.
            compose.activityRule.scenario.onActivity { activity ->
                val prefs=activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                assertTrue(prefs.edit().putString("theme","iris").commit())
                io.personal.gallery.data.SettingsStore(activity)
                assertEquals("titan",prefs.getString("theme",null))
                assertEquals("titan",io.personal.gallery.ui.theme.GalleryColors.theme.key)
            }
            compose.onNodeWithTag("open_settings").performClick()
            val grid = compose.onNodeWithTag("theme_grid").fetchSemanticsNode().boundsInRoot
            val a = compose.onNodeWithTag("theme_taiga").fetchSemanticsNode().boundsInRoot
            val tideBounds = compose.onNodeWithTag("theme_tide").fetchSemanticsNode().boundsInRoot
            val titanBounds = compose.onNodeWithTag("theme_titan").fetchSemanticsNode().boundsInRoot
            val stoneBounds = compose.onNodeWithTag("theme_stone").fetchSemanticsNode().boundsInRoot
            assertEquals(true,compose.onNodeWithTag("theme_titan").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
            if(compose.activity.resources.configuration.fontScale <= 1.1f &&
                compose.activity.resources.configuration.screenWidthDp >= 340) {
                assertTrue("Compact 2x2 chooser must fit two balanced rows: $grid", grid.height <= 132*density &&
                    kotlin.math.abs(a.top-tideBounds.top)<=1f && kotlin.math.abs(titanBounds.top-stoneBounds.top)<=1f && a.bottom<titanBounds.top)
            }
            assertTrue(a.height>=48*density-1)
            back()
            for ((key, panel) in expected) {
                compose.onNodeWithTag("open_settings").performClick()
                compose.onNodeWithTag("theme_$key").performClick()
                compose.waitForIdle()
                assertEquals(true, compose.onNodeWithTag("theme_$key").fetchSemanticsNode().config
                    .getOrNull(SemanticsProperties.Selected))
                assertEquals(key, compose.activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                    .getString("theme",null))
                captureSyntheticLayout("theme-$key-settings.png")
                back()
                val nav = compose.onNodeWithTag("bottom_bar")
                val bounds = nav.fetchSemanticsNode().boundsInRoot
                val tabs = listOf("photos", "folders", "favorites", "trash").map { name ->
                    val n = compose.onNodeWithTag("tab_$name").fetchSemanticsNode()
                    assertEquals(null, n.config.getOrNull(SemanticsProperties.Text))
                    assertTrue(!n.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty())
                    assertTrue("Minimum accessible tap height/width", n.boundsInRoot.height >= 48*density-1 &&
                        n.boundsInRoot.width >= 48*density-1)
                    n.boundsInRoot
                }
                assertTrue("Icon-only navigation compact: $bounds", bounds.height <= 56*density)
                assertTrue(tabs.all { kotlin.math.abs(it.center.y - bounds.center.y) <= 1f })
                val b = nav.captureToImage().asAndroidBitmap()
                val c = b.getPixel((b.width*.375f).toInt(), (b.height*.18f).toInt())
                assertTrue("Wrong rendered palette $key: #${Integer.toHexString(c)}", distance(c,panel)<65)
                seen += c
                saveQualityEvidence("theme-$key-nav.png",b)
                captureSyntheticLayout("theme-$key-home.png")
            }
            assertEquals("All four actual rendered themes differ",4,seen.size)
            // Saved theme survives an Activity restart without modifying media.
            compose.activityRule.scenario.recreate()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("tab_photos").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("stone", io.personal.gallery.ui.theme.GalleryColors.theme.key)
            waitForGrid()
            val id = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
                fixtureIds.first() else fixtureIds.last()
            compose.onNodeWithTag("media_$id").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_tools").fetchSemanticsNodes().isNotEmpty() }
            val tools = compose.onNodeWithTag("viewer_tools")
            val b = tools.captureToImage().asAndroidBitmap()
            val color = b.getPixel((b.width*.25f).toInt(), (b.height*.22f).toInt())
            assertTrue("Viewer plate must remain dark over photo: #${Integer.toHexString(color)}",
                maxOf(Color.red(color),Color.green(color),Color.blue(color)) < 90)
            assertTrue("Viewer action size must not grow", tools.fetchSemanticsNode().boundsInRoot.height <= 49*density)
            saveQualityEvidence("theme-viewer-matte.png",b)
            captureSyntheticLayout("theme-viewer-full.png")
            compose.onNodeWithTag("viewer_menu_info").performClick()
            compose.onNodeWithTag("info_sheet").assertExists()
            // The sheet has its own Compose root; capture it directly instead of
            // assuming that the Activity and modal share a single root.
            saveQualityEvidence("theme-viewer-info.png", compose.onNodeWithTag("info_sheet").captureToImage().asAndroidBitmap())
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntil(3_000) { compose.onAllNodesWithTag("info_sheet").fetchSemanticsNodes().isEmpty() }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntil(3_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
            android.util.Log.i("GalleryThemeQA","retired amber migrated to Titanium; compact 2x2; four distinct actual painted nav colors; prefs persisted; matte viewer and details checked")
        } finally {
            compose.activityRule.scenario.onActivity { (it.application as GalleryApp).container.settings.setTheme(starting) }
        }
    }

    @Test
    fun videoTimelineDoesNotOverlapRaisedMatteBar() = withSyntheticViewerVideo { uri ->
        val tile = "media_" + ContentUris.parseId(uri)
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tile).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tile).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("video_seek").fetchSemanticsNodes().isNotEmpty() }
        val controls = compose.onNodeWithTag("viewer_tools").fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithTag("video_play_pause").fetchSemanticsNode().boundsInRoot
        val seek = compose.onNodeWithTag("video_seek").fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Timeline/Play hit targets overlap the raised actions", maxOf(play.bottom,seek.bottom)<=controls.top+1)
        assertTrue("Compact controls", controls.height <= 49*density)
        compose.onNodeWithTag("viewer_back").assertDoesNotExist()
        back()
        android.util.Log.i("GalleryThemeQA","Raised dense bar leaves timeline and play/pause hit targets disjoint")
    }

    @Test
    fun mainScreenHasFourTabsAndNoSearch() {
        waitForGrid()
        compose.onNodeWithText("Галерея").assertExists()
        val grid = compose.onNodeWithTag("media_grid").fetchSemanticsNode().boundsInRoot
        val tab = compose.onNodeWithTag("tab_photos").fetchSemanticsNode().boundsInRoot
        assertTrue("Photo grid retains a left gutter: $grid", grid.left <= tab.left + 1f)
        assertTrue(grid.width > compose.activity.resources.displayMetrics.widthPixels * .95f)
        listOf("photos", "folders", "favorites", "trash").forEach { compose.onNodeWithTag("tab_$it").assertExists() }
        assertEquals(0, compose.onAllNodesWithTag("search").fetchSemanticsNodes().size)
    }

    @Test
    fun pinchGridChangesDensityBothWaysWithoutOpeningOrSelecting() {
        waitForGrid()
        val tag = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
            "media_${fixtureIds.first()}" else "media_${fixtureIds.last()}"
        fun width() = compose.onNodeWithTag(tag).fetchSemanticsNode().size.width
        fun pinch(expand: Boolean) {
            compose.onNodeWithTag("media_grid").performTouchInput {
                val from = width * if (expand) .12f else .32f
                val to = width * if (expand) .32f else .12f
                down(0, center - Offset(from, 0f)); down(1, center + Offset(from, 0f))
                for (i in 0..12) {
                    val radius = from + (to - from) * i / 12
                    moveTo(0, center - Offset(radius, 0f), delayMillis = 20)
                    moveTo(1, center + Offset(radius, 0f), delayMillis = 20)
                }
                up(0); up(1)
            }
            compose.waitForIdle()
        }
        val initial = width()
        pinch(false)
        compose.waitUntil(10_000) { width() < initial }
        pinch(true)
        compose.waitUntil(10_000) { width() == initial }
        assertEquals(0, compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("selection_count").fetchSemanticsNodes().size)
        saveQualityEvidence("photo-grid.png", compose.onNodeWithTag("media_grid").captureToImage().asAndroidBitmap())
    }

    @Test
    fun longPressDragWithAutoScrollSelectsMany() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val before = prefs.getBoolean("home_hold_preview",true)
        fun setHome(value: Boolean) {
            compose.activityRule.scenario.onActivity { activity ->
                val container = (activity.application as GalleryApp).container
                container.settings.setHoldPreviewHome(value)
            }
        }
        setHome(false)
        try {
        waitForGrid()
        val grid = compose.onNodeWithTag("media_grid")
        val bounds = grid.fetchSemanticsNode().size
        val log = StringBuilder("grid=${bounds.width}x${bounds.height}")
        compose.mainClock.autoAdvance = false
        // Удержание на ячейке в верхней части сетки.
        grid.performTouchInput { down(Offset(width * 0.17f, height * 0.12f)) }
        compose.mainClock.advanceTimeBy(1_000)
        log.append("; после удержания=").append(selectionCountOrNull())
        // Плавное движение пальца вниз к краю, как у человека.
        grid.performTouchInput {
            val from = Offset(width * 0.17f, height * 0.12f)
            val to = Offset(width * 0.5f, height - 4f)
            for (i in 1..20) {
                moveTo(from + (to - from) * (i / 20f))
            }
        }
        compose.mainClock.advanceTimeBy(200)
        log.append("; у края=").append(selectionCountOrNull())
        log.append("; протягивание идёт=").append(dragActive())
        // Палец у нижнего края — сетка прокручивается сама, выделение продолжается.
        repeat(30) {
            grid.performTouchInput { moveBy(Offset(0f, if (it % 2 == 0) 1f else -1f)) }
            compose.mainClock.advanceTimeBy(100)
        }
        log.append("; после автопрокрутки=").append(selectionCountOrNull())
        val firstStillShown = compose.onAllNodes(hasTestTag("media_${fixtureIds.first()}")).fetchSemanticsNodes().isNotEmpty()
        log.append("; первая ячейка видна=").append(firstStillShown)
        log.append("; протягивание идёт после=").append(dragActive())
        grid.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        val count = selectionCount()
        assertTrue("Ожидалось выделение с автопрокруткой, выбрано: $count ($log)", count >= 40)

        // Выбор сохраняется после отпускания; Back выходит из режима выбора и ничего не удаляет.
        back()
        assertEquals(0, compose.onAllNodesWithTag("selection_count").fetchSemanticsNodes().size)
        assertEquals(FIXTURES, countFixtures())
        } finally { setHome(before) }
    }

    private fun dragActive(): Boolean = compose.onAllNodesWithTag("drag_active").fetchSemanticsNodes().isNotEmpty()

    private fun selectionCountOrNull(): Int? =
        if (compose.onAllNodesWithTag("selection_count").fetchSemanticsNodes().isEmpty()) null else selectionCount()

    /** Never export a screenshot from a physical or populated device. Only QA bitmaps are eligible. */
    private fun captureSyntheticLayout(name: String) {
        if (Build.HARDWARE !in setOf("ranchu", "goldfish") || Build.VERSION.SDK_INT < 29) return
        val resolver=InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val table=MediaStore.Files.getContentUri("external")
        val media=MediaStore.Files.FileColumns.MEDIA_TYPE
        val known = resolver.query(table, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), "$media IN (1,3)", null, null)
            ?.use { cursor ->
                var safe=true
                while(cursor.moveToNext()) {
                    val path=cursor.getString(0)?.trimEnd('/')
                    if(path != "Pictures/GalleryUiTest" && path != "Download/GalleryQualityEvidence") {safe=false;break}
                }
                safe
            } ?: false
        if(known) saveQualityEvidence(name,compose.onRoot().captureToImage().asAndroidBitmap())
    }

    private fun assertOrdinaryViewerControls() {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_trash").fetchSemanticsNodes().isNotEmpty() }
        val trash = compose.onNodeWithTag("viewer_trash").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("viewer_back").assertDoesNotExist()
        val info = compose.onNodeWithTag("viewer_menu_info").fetchSemanticsNode().boundsInRoot
        val viewer = compose.onNodeWithTag("viewer").fetchSemanticsNode().boundsInRoot
        assertTrue("Корзина внизу", trash.center.y > viewer.center.y)
        assertTrue("Сведения в нижней панели", info.center.y > viewer.center.y)
        assertTrue("Корзина по центру", kotlin.math.abs(trash.center.x - viewer.center.x) <= 2f)
        assertTrue("Сведения справа от корзины", info.center.x > trash.center.x)
        compose.onNodeWithTag("hold_review").assertDoesNotExist()
    }

    @Test
    fun mainHoldShowsSmallCardActivatesExactTrashTargetThenCancelsWithoutDeleting() {
        // App intentionally restores the last tab. Exercise a real return from Folders, also
        // when this test runs after the face-album class; do not clear saved app preferences.
        compose.onNodeWithTag("tab_folders").performClick()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("tab_photos").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tab_photos").performClick()
        waitForGrid()
        val grid = compose.onNodeWithTag("media_grid")
        val bounds = grid.fetchSemanticsNode().boundsInRoot
        val candidates = (fixtureIds.take(12) + fixtureIds.takeLast(12)).distinct()
        val cell = candidates.mapNotNull { id ->
            compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        }.minByOrNull { kotlin.math.abs(it.center.x - bounds.center.x) + kotlin.math.abs(it.center.y - bounds.center.y) }
        checkNotNull(cell)
        val start = Offset(cell.left + cell.width*.12f, cell.center.y) - bounds.topLeft
        grid.performTouchInput { down(start) }
        compose.mainClock.advanceTimeBy(1200)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("hold_frame_ready").fetchSemanticsNodes().isNotEmpty() }
        val card = compose.onNodeWithTag("hold_review_card").fetchSemanticsNode().boundsInRoot
        assertTrue("Карточка не разворачивается на весь экран", card.width < .8f*bounds.width && card.height < .60f*bounds.height)
        val upper = compose.onNodeWithTag("hold_keep").fetchSemanticsNode().boundsInRoot.center - bounds.topLeft
        val lower = compose.onNodeWithTag("hold_trash").fetchSemanticsNode().boundsInRoot.center - bounds.topLeft
        assertTrue(upper.y < card.top - bounds.top && lower.y > card.bottom - bounds.top)
        grid.performTouchInput { for (i in 1..8) moveTo(start+(lower-start)*(i/8f)) }
        compose.mainClock.advanceTimeBy(400)
        val atBottom = compose.onNodeWithTag("hold_review_card").fetchSemanticsNode().boundsInRoot
        assertTrue("Карточка следует за пальцем вниз", atBottom.center.y - card.center.y > bounds.height * .08f)
        val graphic = compose.onNodeWithTag("hold_trash").captureToImage().asAndroidBitmap()
        val red = graphic.getPixel((graphic.width*.68f).toInt(), graphic.height/2)
        assertTrue("Активная корзина должна быть красной", Color.red(red) > Color.green(red)*1.6f)
        captureSyntheticLayout("gallery-held-trash-qa.png")
        grid.performTouchInput { for(i in 1..8) moveTo(lower+(upper-lower)*(i/8f)) }
        compose.mainClock.advanceTimeBy(100)
        val atTop = compose.onNodeWithTag("hold_review_card").fetchSemanticsNode().boundsInRoot
        assertTrue("Тот же палец ведёт ту же карточку к «Оставить»", atBottom.center.y - atTop.center.y > bounds.height * .16f)
        grid.performTouchInput { up() }
        compose.onNodeWithTag("hold_review").assertDoesNotExist()
        assertEquals(FIXTURES, countFixtures())
    }

    @Test
    fun folderQuickPreviewClosesWithoutChangingFixture() {
        waitForGrid()
        compose.onNodeWithTag("tab_folders").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("folder_GalleryUiTest").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("folder_GalleryUiTest").performClick()
        waitForGrid()
        val id = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
            fixtureIds.first() else fixtureIds.last()
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val before = resolver.openInputStream(uri)!!.use { it.readBytes() }
        compose.onNodeWithTag("media_$id").performClick()
        assertOrdinaryViewerControls()
        back()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("media_$id").assertExists()
        org.junit.Assert.assertArrayEquals(before, resolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    private fun withSyntheticViewerVideo(block: (Uri) -> Unit) {
        val clip = java.io.File.createTempFile("viewer-loop-", ".mp4", compose.activity.cacheDir)
        var ownedUri: Uri? = null
        try {
            TestVideo.write(clip)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gallery-qa-loop.mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/GalleryViewerQA/")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
            ownedUri = uri
            requireNotNull(resolver.openOutputStream(uri)).use { output -> clip.inputStream().use { it.copyTo(output) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            block(uri)
        } finally {
            ownedUri?.let { resolver.delete(it, null, null) }
            clip.delete()
        }
    }

    @Test
    fun videoLoopsWithHiddenChromeAndCompactActions() = withSyntheticViewerVideo { uri ->
        val tile = "media_" + ContentUris.parseId(uri)
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tile).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tile).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("video_seek").fetchSemanticsNodes().isNotEmpty() }
        assertOrdinaryViewerControls()
        compose.onNodeWithTag("video_seek").performSemanticsAction(SemanticsActions.SetProgress) { it(0.73f) }
        compose.waitUntil(2_000) {
            val f = compose.onAllNodesWithTag("video_seek").fetchSemanticsNodes().firstOrNull()
                ?.config?.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current ?: -1f
            f in 0.6f..1f
        }
        compose.mainClock.advanceTimeBy(2_100)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("viewer_tools").assertDoesNotExist()
        val until = android.os.SystemClock.elapsedRealtime() + 6_700
        while (android.os.SystemClock.elapsedRealtime() < until) {
            compose.onNodeWithTag("viewer_tools").assertDoesNotExist()
            compose.onNodeWithTag("video_play_pause").assertDoesNotExist()
            android.os.SystemClock.sleep(120)
        }
        // Exactly one tap, never generate input inside a polling predicate: the production
        // gesture detector intentionally interprets rapid pairs as seek or playback controls.
        compose.onNodeWithTag("viewer_pager").performTouchInput { click(Offset(width * .32f, height * .48f)) }
        compose.mainClock.advanceTimeBy(450)
        compose.waitUntil(2_000) { compose.onAllNodesWithTag("viewer_menu_info").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("viewer_menu_info").performClick()
        compose.onNodeWithTag("info_sheet").assertExists()
        compose.onNodeWithTag("viewer_menu_tracks").assertExists()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(3_000) { compose.onAllNodesWithTag("info_sheet").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("viewer").assertExists()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(3_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun sameViewerPlayerEmitsTwoNativeRepeatTransitions() = withSyntheticViewerVideo { uri ->
        val item = io.personal.gallery.core.MediaItem(
            id = ContentUris.parseId(uri), volume = MediaStore.getVolumeName(uri),
            isVideo = true, mimeType = "video/mp4", displayName = "gallery-qa-loop.mp4",
            sortTimeMs = 0, dateSource = io.personal.gallery.core.DateSource.ADDED, dateModifiedSec = 0,
            durationMs = TestVideo.DURATION_US / 1000, width = TestVideo.WIDTH, height = TestVideo.HEIGHT,
            orientation = 0, sizeBytes = 0, bucketId = 0, bucketName = null, relativePath = null,
        )
        val repeats = java.util.concurrent.CountDownLatch(2)
        val instances = java.util.concurrent.atomic.AtomicInteger()
        val earlyRelease = java.util.concurrent.atomic.AtomicBoolean()
        val unsolicitedControls = java.util.concurrent.atomic.AtomicInteger()
        val wraps = java.util.concurrent.CopyOnWriteArrayList<String>()
        val observer = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) repeats.countDown()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && newPosition.positionMs + 200 < oldPosition.positionMs)
                    wraps += "${oldPosition.positionMs}->${newPosition.positionMs}"
            }
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                VideoPage(item = item, isCurrent = true, controlsVisible = false,
                    onToggleControls = { unsolicitedControls.incrementAndGet() }, onInteraction = {},
                    onHoldControls = {}, onPlayer = { player ->
                        if (player != null) {
                            instances.incrementAndGet()
                            android.util.Log.i("ViewerLoopQA", "real VideoPage mounted; native repeatMode=" + player.repeatMode)
                            player.addListener(observer)
                        } else if (repeats.count > 0) earlyRelease.set(true)
                    })
            }
        }
        // Passive observer of the actual VideoPage-created ExoPlayer/native media clock.
        // No seek/play calls or fake transitions; no dependency on overlay visibility.
        // setContent schedules a Compose frame. Blocking the rule thread on CountDownLatch
        // before that frame means the real player is never created. Keep rendering while observing.
        compose.mainClock.advanceTimeBy(250)
        compose.waitForIdle()
        compose.waitUntil(7_000) { instances.get() == 1 }
        compose.waitUntil(25_000) { repeats.count == 0L }
        assertEquals(1, instances.get())
        assertTrue("No release at a loop", !earlyRelease.get())
        assertTrue("Native position wrapped", wraps.isNotEmpty())
        assertEquals(0, unsolicitedControls.get())
        android.util.Log.i("ViewerLoopQA", "samePlayer=1 nativeRepeats=2 positions=" + wraps + " unsolicitedControls=0")
    }

    @Test
    fun tapOpensViewerAndBackReturns() {
        waitForGrid()
        compose.onNodeWithTag("media_grid").performTouchInput { click(Offset(width * 0.17f, height * 0.12f)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty() }
        back()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun favoriteRoundTripKeepsOriginalBytesAndRemovesOnlyTheStar() {
        waitForGrid()
        val id = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
            fixtureIds.first() else fixtureIds.last()
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val original = resolver.openInputStream(uri)!!.use { it.readBytes() }
        val favorites = (compose.activity.application as GalleryApp).container.favorites
        compose.onNodeWithTag("media_$id").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_favorite").fetchSemanticsNodes().isNotEmpty() }
        assertOrdinaryViewerControls()
        compose.onNodeWithTag("viewer_favorite").performClick()
        compose.waitUntil(10_000) { id in favorites.ids.value }
        back()
        compose.onNodeWithTag("tab_favorites").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media_$id").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_favorite").fetchSemanticsNodes().isNotEmpty() }
        assertOrdinaryViewerControls()
        compose.onNodeWithTag("viewer_favorite").performClick()
        compose.waitUntil(10_000) { id !in favorites.ids.value }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("tab_photos").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
        org.junit.Assert.assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
        assertEquals(FIXTURES, countFixtures())
    }

    @Test
    fun settingsChangeGridAndDiagnosticsReturnWithoutLosingMedia() {
        waitForGrid()
        val configuration = compose.activity.resources.configuration
        val profile = io.personal.gallery.core.GridProfile.of(configuration.smallestScreenWidthDp,
            configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        val settings = (compose.activity.application as GalleryApp).container.settings
        val old = settings.columns.value[profile] ?: profile.default
        val next = if (old == profile.max) profile.min else profile.max
        val tag = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
            "media_${fixtureIds.first()}" else "media_${fixtureIds.last()}"
        val initialWidth = compose.onNodeWithTag(tag).fetchSemanticsNode().size.width
        fun openSettings() {
            compose.onNodeWithTag("open_settings").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings").fetchSemanticsNodes().isNotEmpty() }
        }
        fun pickColumns(value: Int) {
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("menu_grid").performClick()
            compose.onNodeWithTag("grid_columns_dialog").assertExists()
            compose.onNodeWithTag("columns_${profile.name}_$value").performClick()
        }
        pickColumns(next)
        compose.waitUntil(10_000) { compose.onNodeWithTag(tag).fetchSemanticsNode().size.width != initialWidth }
        assertEquals(next, settings.columns.value[profile])
        pickColumns(old)
        openSettings()
        captureSyntheticLayout("gallery-settings-qa.png")
        compose.onNodeWithTag("open_diagnostics").assertDoesNotExist()
        compose.onNodeWithTag("columns_${profile.name}_$old").assertDoesNotExist()
        compose.onNodeWithTag("backup_export").performScrollTo().assertExists()
        compose.onNodeWithTag("backup_restore").assertExists()
        compose.onNodeWithTag("backup_open").assertDoesNotExist()
        compose.onNodeWithTag("settings").assertExists()
        back()
        waitForGrid()
        assertEquals(old, settings.columns.value[profile])
        assertEquals(FIXTURES, countFixtures())
    }

    @Test
    fun systemTrashCanBeCancelledAndRestoredWithoutChangingOriginal() {
        waitForGrid()
        val id = if (compose.onAllNodesWithTag("media_${fixtureIds.first()}").fetchSemanticsNodes().isNotEmpty())
            fixtureIds.first() else fixtureIds.last()
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val original = resolver.openInputStream(uri)!!.use { it.readBytes() }
        fun count(match: io.personal.gallery.data.media.MediaStoreSource.Match) =
            io.personal.gallery.data.media.MediaStoreSource.countMatching(resolver, listOf(id), match)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val service = checkNotNull(automation.serviceInfo)
        val oldFlags = service.flags
        val mediaPackages = setOf("com.android.providers.media.module", "com.google.android.providers.media.module")
        fun focusedRoot() = automation.windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
        }?.root
        fun systemButton(positive: Boolean) {
            val buttonId = if (positive) "android:id/button1" else "android:id/button2"
            var lastState = ""
            compose.waitUntil(15_000) {
                val root = focusedRoot()
                val focused = root?.packageName?.toString()
                val button = if (focused != null && focused in mediaPackages) {
                    root?.findAccessibilityNodeInfosByViewId(buttonId)?.singleOrNull()
                } else null
                val state = "focus=$focused button=$buttonId visible=${button?.isVisibleToUser} enabled=${button?.isEnabled}"
                if (state != lastState) {
                    android.util.Log.i("GalleryTrashTest", state)
                    lastState = state
                }
                button != null && button.isVisibleToUser && button.isEnabled && button.isClickable &&
                    button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            // A successful accessibility action can precede the ActivityResult callback.
            compose.waitUntil(10_000) {
                focusedRoot()?.packageName?.toString() == instrumentation.targetContext.packageName &&
                    compose.activityRule.scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED
            }
            compose.waitForIdle()
        }
        fun showTrashButton() {
            if (compose.onAllNodesWithTag("viewer_trash").fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag("viewer_pager").performTouchInput { click(center) }
                compose.waitUntil(2_000) { compose.onAllNodesWithTag("viewer_trash").fetchSemanticsNodes().isNotEmpty() }
            }
        }
        try {
            // MediaProvider opens its dialog in a separate window. Track input focus before launching it.
            service.flags = oldFlags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = service
            compose.onNodeWithTag("media_$id").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_trash").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("viewer_trash").performClick()
            systemButton(positive = false)
            assertEquals(1, count(io.personal.gallery.data.media.MediaStoreSource.Match.NORMAL))
            assertEquals(0, count(io.personal.gallery.data.media.MediaStoreSource.Match.TRASHED))
            org.junit.Assert.assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
            showTrashButton()
            compose.onNodeWithTag("viewer_trash").performClick()
            systemButton(positive = true)
            compose.waitUntil(10_000) { count(io.personal.gallery.data.media.MediaStoreSource.Match.TRASHED) == 1 }
            if (compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty()) back()
            compose.onNodeWithTag("tab_trash").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("media_$id").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer_restore").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("viewer_restore").performClick()
            systemButton(positive = true)
            compose.waitUntil(10_000) { count(io.personal.gallery.data.media.MediaStoreSource.Match.NORMAL) == 1 }
            if (compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty()) back()
            compose.onNodeWithTag("tab_photos").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
            org.junit.Assert.assertArrayEquals(original, resolver.openInputStream(uri)!!.use { it.readBytes() })
            assertEquals(FIXTURES, countFixtures())
        } finally {
            try {
                // A failed UI assertion must not leave the synthetic fixture in the trash for later tests.
                if (count(io.personal.gallery.data.media.MediaStoreSource.Match.TRASHED) > 0) {
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }, null, null)
                }
            } finally {
                service.flags = oldFlags
                automation.serviceInfo = service
            }
        }
    }

    @Test
    fun verticalSwipeClosesPhotoViewerAndShortSwipeDoesNot() {
        waitForGrid()
        compose.onNodeWithTag("media_grid").performTouchInput { click(Offset(width * 0.17f, height * 0.12f)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // Короткое медленное движение — фото возвращается на место, просмотр остаётся.
        compose.onNodeWithTag("viewer_pager").performTouchInput {
            swipe(center, center + Offset(0f, height * 0.08f), durationMillis = 600)
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty())
        // Длинный свайп вниз — просмотр закрывается.
        compose.onNodeWithTag("viewer_pager").performTouchInput {
            swipe(center, center + Offset(0f, height * 0.45f), durationMillis = 300)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun lostMediaAccessDismissesCatalogTools() {
        compose.onNodeWithTag("tab_folders").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("tool_large").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_large").performClick()
        compose.onNodeWithTag("large_photos").assertExists()
        val media = (compose.activity.application as GalleryApp).container.media
        val resumeAccess = io.personal.gallery.data.Permissions.current(compose.activity)
        try {
            compose.runOnIdle { media.setAccess(io.personal.gallery.data.MediaAccess.NONE) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Нужен доступ к фото и видео").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("large_photos").assertDoesNotExist()
            compose.onNodeWithTag("media_grid").assertDoesNotExist()
        } finally {
            compose.runOnIdle { media.setAccess(resumeAccess) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("tool_large").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("large_photos").assertDoesNotExist()
        compose.onNodeWithTag("tab_photos").performClick()
        waitForGrid()
    }

    @Test
    fun viewerFromLargePhotosRetainsTheActualFilteredCollection() {
        compose.onNodeWithTag("tab_folders").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("tool_large").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_large").performClick()
        compose.onNodeWithTag("large_photos").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("media_grid").fetchSemanticsNodes().isNotEmpty() }
        val visible = fixtureIds.firstOrNull { compose.onAllNodesWithTag("media_$it").fetchSemanticsNodes().isNotEmpty() }
            ?: throw AssertionError("No visible synthetic large-photo tile")
        compose.onNodeWithTag("media_$visible").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("viewer_pager").performTouchInput {
            swipe(center, center + Offset(0f, -height * 0.42f), durationMillis = 300)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("large_photos").assertExists()
        compose.onNodeWithTag("media_grid").assertExists()
        // The previous filter still exists; one real Back returns to folders.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("folders_grid").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun foldersShowsTestFolder() {
        waitForGrid()
        compose.onNodeWithTag("tab_folders").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("folder_GalleryUiTest").fetchSemanticsNodes().isNotEmpty() }
        var total = 0L
        resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.SIZE), "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(FOLDER), null)!!.use { c ->
            while (c.moveToNext()) total += c.getLong(0)
        }
        compose.onNodeWithTag("folder_GalleryUiTest").assertTextContains(
            "${io.personal.gallery.core.RuFormats.plural(FIXTURES, "файл", "файла", "файлов")} · ${io.personal.gallery.core.RuFormats.size(total)}")
        saveQualityEvidence("folders.png", compose.onNodeWithTag("folders_grid").captureToImage().asAndroidBitmap())
        compose.onNodeWithTag("folder_GalleryUiTest").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_grid").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tab_photos").performClick()
    }

    /**
     * The phone's own Back key on «Поиск», «Разобрать», «Крупные файлы» returns to the Folders tab and never closes
     * the app (the search keyboard may take the first press).
     */
    @Test
    fun systemBackFromToolScreensReturnsToGallery() {
        waitForGrid()
        compose.onNodeWithTag("tab_folders").performClick()
        for (tool in listOf("tool_search", "tool_large", "tool_cleanup")) {
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(tool).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tool).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("folders_grid").fetchSemanticsNodes().isEmpty() }
            if (tool == "tool_search") compose.onNodeWithTag("search_query").assertExists()
            var presses = 0
            while (compose.onAllNodesWithTag("folders_grid").fetchSemanticsNodes().isEmpty() && presses < 2) {
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                presses++
                compose.waitForIdle()
                Thread.sleep(300)
            }
            var finishing = true
            compose.activityRule.scenario.onActivity { finishing = it.isFinishing }
            assertTrue("$tool: Back closed the app", !finishing)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("folders_grid").fetchSemanticsNodes().isNotEmpty() }
        }
        compose.onNodeWithTag("tab_photos").performClick()
    }

    companion object {
        private const val FIXTURES = 300
        private const val FOLDER = "Pictures/GalleryUiTest/"
        private val fixtureIds = mutableListOf<Long>()

        private val resolver get() = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

        @JvmStatic
        @BeforeClass
        fun createFixtures() {
            cleanup()
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val base = System.currentTimeMillis() - 60_000L
            for (i in 0 until FIXTURES) {
                bitmap.eraseColor(Color.HSVToColor(floatArrayOf((i * 37 % 360).toFloat(), 0.6f, 0.9f)))
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "ui_test_$i.png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                    put(MediaStore.MediaColumns.DATE_TAKEN, base - i * 1000L)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri: Uri = resolver.insert(collection, values) ?: continue
                resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                fixtureIds += ContentUris.parseId(uri)
            }
            bitmap.recycle()
        }

        fun countFixtures(): Int =
            resolver.query(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(FOLDER),
                null,
            )?.use { it.count } ?: 0

        @JvmStatic
        @AfterClass
        fun cleanup() {
            resolver.delete(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(FOLDER),
            )
            fixtureIds.clear()
        }
    }
}
