package io.personal.gallery

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.GridProfile
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.FavoritesStore
import io.personal.gallery.data.SettingsStore
import io.personal.gallery.data.LocalDataBackup
import io.personal.gallery.data.LocalBackupSnapshot
import io.personal.gallery.data.FavoriteBackupRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.json.JSONObject

/** Только данные debug-приложения и синтетические ссылки; фотографии не создаются и не меняются. */
@RunWith(AndroidJUnit4::class)
class LocalDataBackupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun item(id: Long, name: String = "backup-fixture.jpg", path: String = "Pictures/BackupTest/") =
        MediaItem(id, "external_primary", false, "image/jpeg", name, 1_750_000_000_000L, DateSource.TAKEN,
            0, 0, 100, 100, 0, 123456, 0, "BackupTest", path)
    private val oldId = 9_000_000_001L
    private val newId = 9_000_000_002L
    private val extraId = 9_000_000_003L

    @Test
    fun exportImportPreservesSettingsMergesFavoritesAndResolvesNewMediaIds() = runBlocking {
        val favorites = FavoritesStore(context)
        val settings = SettingsStore(context)
        favorites.load()
        val previousColumns = settings.columns.value.toMap()
        val previousTab = settings.lastTab
        val permissionFlag = settings.permissionAskedOnce
        try {
            favorites.add(listOf(item(oldId)))
            settings.setColumns(GridProfile.PHONE_PORTRAIT, GridProfile.PHONE_PORTRAIT.max)
            settings.lastTab = "FAVORITES"
            val out = ByteArrayOutputStream()
            LocalDataBackup.write(out, favorites, settings)
            val snapshot = LocalDataBackup.read(ByteArrayInputStream(out.toByteArray()))
            val rows = JSONObject(out.toString("UTF-8")).getJSONArray("favorites")
            for (i in 0 until rows.length()) assertFalse(rows.getJSONObject(i).has("id"))
            favorites.remove(listOf(oldId))
            favorites.add(listOf(item(extraId, "already-existing.jpg")))
            settings.setColumns(GridProfile.PHONE_PORTRAIT, GridProfile.PHONE_PORTRAIT.min)
            settings.lastTab = "PHOTOS"
            val library = listOf(item(newId), item(oldId, "different-file.jpg"), item(extraId, "already-existing.jpg"))
            val result = LocalDataBackup.restore(snapshot, library, favorites, settings)
            assertTrue(result.restored >= 1)
            assertTrue(newId in favorites.ids.value)
            assertTrue(extraId in favorites.ids.value)
            assertFalse("Старый ID принадлежит другому файлу", oldId in favorites.ids.value)
            assertEquals(GridProfile.PHONE_PORTRAIT.max, settings.columns.value[GridProfile.PHONE_PORTRAIT])
            assertEquals("FAVORITES", settings.lastTab)
            assertEquals(permissionFlag, settings.permissionAskedOnce)
        } finally {
            favorites.remove(listOf(oldId, newId, extraId))
            previousColumns.forEach { (p, n) -> settings.setColumns(p, n) }
            settings.lastTab = previousTab
        }
    }

    @Test
    fun ambiguousAndMissingFilesAreReportedInsteadOfMarkingWrongImages() = runBlocking {
        val favorites = FavoritesStore(context)
        val settings = SettingsStore(context)
        favorites.load()
        val columns = settings.columns.value.toMap()
        val tab = settings.lastTab
        try {
            val refs = listOf(FavoriteBackupRef("external_primary", "Pictures/Old/", "backup-fixture.jpg", 123456),
                FavoriteBackupRef("external_primary", "Pictures/Old/", "absent.jpg", 123456))
            val snapshot = LocalBackupSnapshot(columns, tab, refs)
            val result = LocalDataBackup.restore(snapshot,
                listOf(item(oldId, path = "Pictures/A/"), item(newId, path = "Pictures/B/")), favorites, settings)
            assertEquals(0, result.restored)
            assertEquals(2, result.unresolved)
            assertFalse(oldId in favorites.ids.value || newId in favorites.ids.value)
        } finally {
            favorites.remove(listOf(oldId, newId))
        }
    }

    @Test
    fun corruptBackupDoesNotMutateExistingData() = runBlocking {
        val favorites = FavoritesStore(context)
        val settings = SettingsStore(context)
        favorites.load()
        val before = favorites.ids.value.toSet()
        val columns = settings.columns.value.toMap()
        val tab = settings.lastTab
        for (data in listOf("not json", "{\"format\":\"other-app\",\"version\":1}",
            "{\"format\":\"io.personal.gallery.local-backup\",\"version\":999}")) {
            try {
                LocalDataBackup.read(ByteArrayInputStream(data.toByteArray()))
                fail("Некорректный файл принят")
            } catch (_: Exception) { }
        }
        assertEquals(before, favorites.ids.value)
        assertEquals(columns, settings.columns.value)
        assertEquals(tab, settings.lastTab)
    }

    @Test
    fun invalidLateFieldsAreRejectedBeforeRestoringAnything() = runBlocking {
        val favorites = FavoritesStore(context)
        val settings = SettingsStore(context)
        favorites.load()
        val out = ByteArrayOutputStream()
        LocalDataBackup.write(out, favorites, settings)
        val json = JSONObject(out.toString("UTF-8"))
        json.getJSONObject("columns").put(GridProfile.PHONE_PORTRAIT.name, 3.5)
        try {
            LocalDataBackup.read(ByteArrayInputStream(json.toString().toByteArray()))
            fail("Дробное число колонок принято")
        } catch (_: Exception) { }
        json.getJSONObject("columns").put(GridProfile.PHONE_PORTRAIT.name, GridProfile.PHONE_PORTRAIT.default)
        json.getJSONArray("favorites").put(JSONObject().apply {
            put("name", "bad.jpg"); put("path", "Pictures/"); put("volume", "external_primary"); put("size", -1)
        })
        val before = settings.columns.value.toMap()
        try {
            LocalDataBackup.read(ByteArrayInputStream(json.toString().toByteArray()))
            fail("Отрицательный размер файла принят")
        } catch (_: Exception) { }
        assertEquals(before, settings.columns.value)
    }
}
