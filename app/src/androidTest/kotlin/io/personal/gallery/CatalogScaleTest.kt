package io.personal.gallery

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.AbstractCursor
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.data.FavoritesStore
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.data.media.MediaRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** A streaming cursor drives the real catalog without writing 50,000 files to shared storage. */
@RunWith(AndroidJUnit4::class)
class CatalogScaleTest {
    private companion object { const val COUNT = 50_000 }

    private class Rows(private val fields: Array<String>, private val length: Int) : AbstractCursor() {
        private val rowId get() = position.toLong() + 1
        private val video get() = rowId % 4 == 0L
        override fun getCount() = length
        override fun getColumnNames() = fields
        override fun isNull(column: Int) = false
        override fun getString(column: Int): String = when (fields[column]) {
            MediaStore.MediaColumns.VOLUME_NAME -> MediaStore.VOLUME_EXTERNAL_PRIMARY
            MediaStore.MediaColumns.DISPLAY_NAME -> if (video) "file-$rowId.mp4" else "file-$rowId.jpg"
            MediaStore.MediaColumns.MIME_TYPE -> if (video) "video/mp4" else "image/jpeg"
            MediaStore.MediaColumns.RELATIVE_PATH -> "Pictures/Fixture${rowId % 100}/"
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME -> "Fixture${rowId % 100}"
            else -> getLong(column).toString()
        }
        override fun getLong(column: Int): Long = when (fields[column]) {
            MediaStore.Files.FileColumns._ID -> rowId
            MediaStore.Files.FileColumns.MEDIA_TYPE -> if (video) MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toLong()
                else MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toLong()
            MediaStore.MediaColumns.DATE_TAKEN -> 1_700_000_000_000L + (rowId * 3571 % COUNT) * 60_000
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATE_ADDED -> 1_700_000_000L
            MediaStore.MediaColumns.SIZE -> 1024L + (rowId * 331 % COUNT)
            MediaStore.MediaColumns.BUCKET_ID -> rowId % 100
            else -> 1L
        }
        override fun getInt(column: Int) = getLong(column).toInt()
        override fun getShort(column: Int) = getLong(column).toShort()
        override fun getFloat(column: Int) = getLong(column).toFloat()
        override fun getDouble(column: Int) = getLong(column).toDouble()
    }

    private class Provider : ContentProvider() {
        @Volatile var visible = COUNT
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read-only")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("read-only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
            error("read-only")
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            args: Array<out String>?, order: String?): Cursor? = error("expected structured query")

        override fun query(uri: Uri, projection: Array<out String>?, args: Bundle?, signal: CancellationSignal?): Cursor? {
            assertEquals(MediaStore.MATCH_EXCLUDE, args?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
            val columns = requireNotNull(projection).toList().toTypedArray()
            val trashed = args?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED) == MediaStore.MATCH_ONLY
            return Rows(columns, if (trashed) 0 else visible)
        }
    }

    @Test fun largeCatalogIndexesAndLimitedReselectionStayConsistent() {
        val target = testContext
        val provider = Provider()
        provider.attachInfo(target, ProviderInfo().apply { authority = "media"; applicationInfo = target.applicationInfo })
        val isolated = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = isolated
        }
        val repo = MediaRepository(context, FavoritesStore(target))
        fun readSelection() = runBlocking {
            repo.setAccess(MediaAccess.PARTIAL)
            withTimeout(30_000) { repo.library.first { it.loaded && !it.checkingAccess } }
        }
        try {
            val library = readSelection()
            assertNull(library.error)
            assertNull(library.trashError)
            assertEquals(COUNT, library.items.size)
            assertEquals(COUNT, library.byId.size)
            assertEquals(COUNT, library.photosModel.order.size)
            assertEquals(100, library.folders.size)
            assertEquals(COUNT, library.folders.sumOf { it.count })
            assertEquals(COUNT / 4, library.videosInfo.count)
            assertEquals(COUNT - COUNT / 4, library.photosInfo.count)
            val large = library.largeFiles
            assertEquals(COUNT, large.all.items.size)
            assertEquals(library.videosInfo.count, large.videos.model.order.size)
            assertEquals(library.photosInfo.count, large.photos.model.order.size)
            val start = SystemClock.elapsedRealtime()
            for (index in 0 until COUNT) {
                val id = library.items[index].id
                assertEquals(index, library.photosModel.order.indexOf(id))
                assertEquals(id, library.photosModel.order.idAt(index))
                assertSame(library.items[index], library.byId[id])
                assertEquals(1024L + COUNT - 1 - index, large.all.items[index].sizeBytes)
            }
            val lookups = SystemClock.elapsedRealtime() - start
            val rows = library.items.toMutableList()
            val last = rows.last()
            rows[rows.lastIndex] = last.copy()
            assertSame(library, library.unchangedCatalog(rows))
            rows[rows.lastIndex] = last.copy(generationModified = last.generationModified + 1)
            assertNull(library.unchangedCatalog(rows))
            rows[rows.lastIndex] = last.copy(volumeVersion = last.volumeVersion + "-new")
            assertNull(library.unchangedCatalog(rows))
            val pss = Debug.getPss()
            provider.visible = 3
            val subset = readSelection()
            assertEquals(setOf(1L, 2L, 3L), subset.byId.keys)
            assertEquals(3, subset.largeFiles.all.model.order.size)
            assertEquals(0, subset.videosInfo.count)
            assertFalse(4L in subset.photosModel.order)
            Log.i("GalleryPerfTest", "catalog rows=$COUNT loadMs=${library.loadMs} lookupsMs=$lookups " +
                "pssKiB=$pss subsetMs=${subset.loadMs} subsetRows=${subset.items.size}")
        } finally {
            repo.setAccess(MediaAccess.NONE)
        }
    }
}
