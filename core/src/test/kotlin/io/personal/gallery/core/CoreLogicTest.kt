package io.personal.gallery.core

import io.personal.gallery.core.selection.AutoScroll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class CoreLogicTest {
    private val zone: ZoneId = ZoneOffset.UTC

    private fun ms(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) =
        LocalDateTime.of(y, m, d, h, min).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun item(id: Long, time: Long, bucket: Long = 1, video: Boolean = false) = MediaItem(
        id = id, volume = "external_primary", isVideo = video, mimeType = null, displayName = "f$id",
        sortTimeMs = time, dateSource = DateSource.TAKEN, dateModifiedSec = time / 1000, durationMs = 0,
        width = 100, height = 100, orientation = 0, sizeBytes = 1, bucketId = bucket, bucketName = "B$bucket",
        relativePath = "DCIM/B$bucket/",
    )

    @Test
    fun groupsByMonthWithoutEmptyMonths() {
        val items = listOf(
            item(1, ms(2026, 10, 25)), item(2, ms(2026, 10, 1)),
            item(3, ms(2026, 8, 3)), item(4, ms(2025, 12, 31)),
        ).sortedWith(MediaDates.newestFirst)
        val model = GridModel.build(items, zone, currentYear = 2026)
        val headers = model.entries.filterIsInstance<HeaderEntry>().map { it.label }
        assertEquals(listOf("Октябрь", "Август", "Декабрь 2025"), headers)
        assertEquals(listOf(1L, 2L, 3L, 4L), (0 until model.order.size).map { model.order.idAt(it) })
        assertEquals(1, model.entryIndexOf(1))
        assertEquals(4, model.entryIndexOf(3))
    }

    @Test
    fun withoutHeadersOnlyMedia() {
        val model = GridModel.build(listOf(item(1, ms(2026, 1, 1))), zone, 2026, withHeaders = false)
        assertEquals(1, model.entries.size)
    }

    @Test
    fun dateFallbackRule() {
        val now = ms(2026, 10, 25)
        assertEquals(DateSource.TAKEN, MediaDates.resolve(ms(2026, 5, 1), 0, 0, now).second)
        assertEquals(DateSource.MODIFIED, MediaDates.resolve(null, ms(2026, 6, 1) / 1000, 0, now).second)
        assertEquals(DateSource.MODIFIED, MediaDates.resolve(0, ms(2026, 6, 1) / 1000, 0, now).second)
        // Дата съёмки из будущего недостоверна
        assertEquals(DateSource.MODIFIED, MediaDates.resolve(ms(2030, 1, 1), ms(2026, 6, 1) / 1000, 0, now).second)
        assertEquals(DateSource.ADDED, MediaDates.resolve(null, 0, ms(2026, 7, 1) / 1000, now).second)
    }

    @Test
    fun stableOrderForEqualTimes() {
        val sorted = listOf(item(1, 1000), item(3, 1000), item(2, 1000)).sortedWith(MediaDates.newestFirst)
        assertEquals(listOf(3L, 2L, 1L), sorted.map { it.id })
    }

    @Test
    fun russianFormats() {
        val t = ms(2026, 10, 25, 16, 5)
        assertEquals("25 окт. 2026", RuFormats.shortDate(t, zone))
        assertEquals("25 октября 2026", RuFormats.longDate(t, zone))
        assertEquals("16:05", RuFormats.time(t, zone))
        assertEquals("0:24", RuFormats.duration(24_000))
        assertEquals("1:45", RuFormats.duration(104_600))
        assertEquals("1:02:03", RuFormats.duration(3_723_000))
        assertEquals("12,6 МБ", RuFormats.size((12.6 * 1024 * 1024).toLong()))
        assertEquals("512 Б", RuFormats.size(512))
        assertEquals("1 файл", RuFormats.plural(1, "файл", "файла", "файлов"))
        assertEquals("3 файла", RuFormats.plural(3, "файл", "файла", "файлов"))
        assertEquals("11 файлов", RuFormats.plural(11, "файл", "файла", "файлов"))
        assertEquals("21 файл", RuFormats.plural(21, "файл", "файла", "файлов"))
    }

    @Test
    fun gridProfilesAndZoomSteps() {
        assertEquals(GridProfile.PHONE_PORTRAIT, GridProfile.of(411, landscape = false))
        assertEquals(GridProfile.TABLET_PORTRAIT, GridProfile.of(800, landscape = false))
        assertEquals(GridProfile.TABLET_LANDSCAPE, GridProfile.of(800, landscape = true))
        assertEquals(3, GridProfile.PHONE_PORTRAIT.default)
        assertEquals(4, GridProfile.TABLET_PORTRAIT.default)
        assertEquals(6, GridProfile.TABLET_LANDSCAPE.default)
        assertEquals(2, GridProfile.PHONE_PORTRAIT.step(2, zoomIn = true))
        assertEquals(5, GridProfile.PHONE_PORTRAIT.step(5, zoomIn = false))
        assertEquals(7, GridProfile.TABLET_LANDSCAPE.step(6, zoomIn = false))
        assertEquals(3, GridProfile.TABLET_PORTRAIT.clamp(1))
    }

    @Test
    fun thumbnailBuckets() {
        assertEquals(128, ThumbnailSize.bucket(10))
        assertEquals(448, ThumbnailSize.bucket(420))
        assertEquals(640, ThumbnailSize.bucket(2000))
    }

    @Test
    fun autoScrollDirectionAndRamp() {
        val h = 1000f
        assertEquals(0f, AutoScroll.velocity(500f, h, 100f, 2000f))
        assertTrue(AutoScroll.velocity(10f, h, 100f, 2000f) < 0f)
        assertTrue(AutoScroll.velocity(990f, h, 100f, 2000f) > 0f)
        val near = AutoScroll.velocity(990f, h, 100f, 2000f)
        val far = AutoScroll.velocity(920f, h, 100f, 2000f)
        assertTrue(near > far)
        assertEquals(2000f, AutoScroll.velocity(1200f, h, 100f, 2000f))
        assertEquals(-2000f, AutoScroll.velocity(-50f, h, 100f, 2000f))
    }

    @Test
    fun foldersByBucketSortedByFreshness() {
        val items = listOf(
            item(1, ms(2026, 10, 2), bucket = 7), item(2, ms(2026, 10, 1), bucket = 8),
            item(3, ms(2026, 9, 1), bucket = 7),
        ).sortedWith(MediaDates.newestFirst)
        val folders = Folders.build(items)
        assertEquals(listOf(7L, 8L), folders.map { it.bucketId })
        assertEquals(2, folders[0].count)
        assertEquals(1L, folders[0].cover.id)
    }

    @Test
    fun folderNames() {
        assertEquals("Камера", Folders.displayName("Camera", "DCIM/Camera/"))
        assertEquals("Скриншоты", Folders.displayName("Screenshots", "Pictures/Screenshots/"))
        assertEquals("Загрузки", Folders.displayName("Download", "Download/"))
        assertEquals("Telegram", Folders.displayName("Telegram Images", "Android/media/org.telegram.messenger/Telegram/Telegram Images/"))
        assertEquals("Мои", Folders.displayName("Мои", "Pictures/Мои/"))
    }

    @Test
    fun trashDaysLeft() {
        val now = ms(2026, 10, 25)
        assertEquals(null, TrashInfo.daysLeft(null, now))
        assertEquals(30, TrashInfo.daysLeft(now / 1000 + 30L * 86_400, now))
        assertEquals(1, TrashInfo.daysLeft(now / 1000 + 3_600, now))
        assertEquals(0, TrashInfo.daysLeft(now / 1000 - 10, now))
    }
}
