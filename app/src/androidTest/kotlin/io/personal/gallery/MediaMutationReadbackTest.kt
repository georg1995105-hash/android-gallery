package io.personal.gallery

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource as Source
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** A process-local provider, not the phone's media library. Replays stale, partial and
 * unreadable responses that a stock emulator does not reliably produce. */
@RunWith(AndroidJUnit4::class)
class MediaMutationReadbackTest {
    private val video = item(11, true)
    private val photo = item(12, false)
    private fun item(id: Long, video: Boolean) = MediaItem(
        id, MediaStore.VOLUME_EXTERNAL_PRIMARY, video, if(video) "video/mp4" else "image/png",
        if(video) "fixture.mp4" else "fixture.png", 123L, DateSource.ADDED, 123L, 0L,
        32, 32, 0, if(video) 135L*1024*1024 else 2048L, 0L, "fixture", "Pictures/fixture/")

    private data class Row(val item: MediaItem, var trashed: Int, var generation: Long)
    private inner class Fixture : ContentProvider() {
        val rows = linkedMapOf(video.id to Row(video, 0, 17), photo.id to Row(photo, 1, 18))
        var fail = false
        var returnNull = false
        var shortCursor = false
        var approved = false
        var writes = 0
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("not used")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("no deletion")
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            args: Array<out String>?, order: String?): Cursor? = error("expected structured query")
        override fun query(uri: Uri, projection: Array<out String>?, args: Bundle?, signal: CancellationSignal?): Cursor? {
            assertEquals(video.volume, uri.pathSegments.first())
            assertEquals(MediaStore.MATCH_INCLUDE, args?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED))
            if(fail) throw SecurityException("synthetic read refusal")
            if(returnNull) return null
            val wanted = requireNotNull(args?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)).map { it.toLong() }
            val columns = requireNotNull(projection).toList().toTypedArray()
            val result = MatrixCursor(columns).apply {
                for (id in wanted) {
                    val row = rows[id] ?: continue
                    addRow(columns.map { col -> when(col) {
                        MediaStore.Files.FileColumns._ID -> id
                        MediaStore.MediaColumns.IS_TRASHED -> row.trashed
                        MediaStore.MediaColumns.DISPLAY_NAME -> row.item.displayName
                        MediaStore.MediaColumns.SIZE -> row.item.sizeBytes
                        MediaStore.MediaColumns.RELATIVE_PATH -> row.item.relativePath
                        MediaStore.MediaColumns.GENERATION_ADDED -> row.generation
                        else -> error(col)
                    } }.toTypedArray())
                }
            }
            if (shortCursor) return object : android.database.CursorWrapper(result) {
                override fun getCount() = super.getCount() + 1
            }
            return result
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            check(approved)
            assertEquals(setOf(MediaStore.MediaColumns.IS_TRASHED), values!!.keySet())
            assertTrue(values.getAsInteger(MediaStore.MediaColumns.IS_TRASHED) == 1)
            val row = rows[requireNotNull(uri.lastPathSegment).toLong()] ?: return 0
            assertEquals(Source.uriOf(row.item), uri)
            check(selection?.contains(MediaStore.MediaColumns.GENERATION_ADDED) == true)
            val expected = listOf(row.item.displayName, row.item.sizeBytes.toString(), row.item.relativePath, row.generation.toString())
            if (row.trashed != 0 || args?.toList() != expected) return 0
            writes++
            row.trashed = 1
            return 1
        }
    }

    private fun context(provider: Fixture): ContextWrapper {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        provider.attachInfo(target, ProviderInfo().apply { authority = "media"; applicationInfo = target.applicationInfo })
        val isolated = ContentResolver.wrap(provider)
        return object: ContextWrapper(target) {
            override fun getContentResolver() = isolated
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                if(provider.approved && uri == Source.uriOf(video) && modeFlags == Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
    }

    @Test fun stalePartialAndFailedQueriesNeverConfirmUnchangedMedia() {
        val p = Fixture()
        val ctx = context(p)
        val items = listOf(video, photo, item(99, false))
        assertEquals(1, Source.verifiedCount(ctx, items, Source.Match.NORMAL))
        val retry = Source.stillNormal(ctx, items)
        assertEquals(listOf(video), retry.map { it.item })
        p.rows.getValue(video.id).trashed = 1
        assertEquals(2, Source.verifiedCount(ctx, items, Source.Match.NORMAL))
        assertTrue(Source.stillNormal(ctx, items).isEmpty())
        p.shortCursor = true
        assertTrue(runCatching { Source.verifiedCount(ctx, items, Source.Match.NORMAL) }.isFailure)
        p.shortCursor = false
        p.fail = true
        assertTrue(runCatching { Source.verifiedCount(ctx, items, Source.Match.NORMAL) }.isFailure)
        p.fail = false; p.returnNull = true
        assertTrue(runCatching { Source.verifiedCount(ctx, items, Source.Match.NORMAL) }.isFailure)
    }

    @Test fun guardedRetryDoesNotWriteWithoutGrantOrAfterRowReplacement() {
        val p = Fixture(); val ctx = context(p)
        val target = Source.stillNormal(ctx, listOf(video, photo)).single()
        Source.retryTrash(ctx, target)
        assertEquals(0, p.writes)
        p.approved = true
        p.rows.getValue(video.id).generation++
        Source.retryTrash(ctx, target)
        assertEquals(0, p.writes)
        val live = Source.stillNormal(ctx, listOf(video)).single()
        Source.retryTrash(ctx, live)
        assertEquals(1, p.writes)
        assertEquals(1, Source.verifiedCount(ctx, listOf(video), Source.Match.NORMAL))
    }
}
