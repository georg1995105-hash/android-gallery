package io.personal.gallery

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercise the real repository against delayed provider replies without changing OS grants. */
@RunWith(AndroidJUnit4::class)
class MediaAccessRefreshTest {
    private class Selection(val id: Long, hold: Boolean = false) {
        val reading = CountDownLatch(1)
        val proceed = CountDownLatch(if (hold) 1 else 0)
    }

    private class Provider : ContentProvider() {
        @Volatile var current = Selection(11)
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
            val out = MatrixCursor(columns)
            if (args?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED) == MediaStore.MATCH_ONLY) return out
            val selected = current
            selected.reading.countDown()
            check(selected.proceed.await(15, TimeUnit.SECONDS))
            if (selected.id < 0) { out.close(); return null }
            out.addRow(columns.map { col -> when (col) {
                MediaStore.Files.FileColumns._ID -> selected.id
                MediaStore.Files.FileColumns.MEDIA_TYPE -> MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                MediaStore.MediaColumns.VOLUME_NAME -> MediaStore.VOLUME_EXTERNAL_PRIMARY
                MediaStore.MediaColumns.DISPLAY_NAME -> "fixture.jpg"
                MediaStore.MediaColumns.MIME_TYPE -> "image/jpeg"
                MediaStore.MediaColumns.RELATIVE_PATH -> "Pictures/"
                else -> 1L
            } }.toTypedArray())
            if (selected.id == 15L) return object : android.database.CursorWrapper(out) {
                override fun getCount() = super.getCount() + 1
            }
            return out
        }
    }

    @Test fun sameLimitedGrantRequeriesAndRejectsLateOrFailedRows() {
        val target = testContext
        val provider = Provider()
        provider.attachInfo(target, ProviderInfo().apply { authority = "media"; applicationInfo = target.applicationInfo })
        val isolated = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = isolated
        }
        val repo = MediaRepository(context, FavoritesStore(target))
        fun awaitOnly(id: Long) = runBlocking {
            withTimeout(10_000) {
                repo.library.first { !it.checkingAccess && it.byId.keys == setOf(id) }
            }
        }
        repo.setAccess(MediaAccess.PARTIAL)
        awaitOnly(11)
        val late = Selection(12, hold = true)
        val next = Selection(13, hold = true)
        try {
            provider.current = late
            repo.setAccess(MediaAccess.PARTIAL)
            assertTrue(late.reading.await(10, TimeUnit.SECONDS))
            provider.current = next
            repo.setAccess(MediaAccess.PARTIAL)
            late.proceed.countDown()
            assertTrue(next.reading.await(10, TimeUnit.SECONDS))
            assertTrue(repo.library.value.checkingAccess)
            assertFalse(12L in repo.library.value.byId)
            next.proceed.countDown()
            awaitOnly(13)
        } finally {
            late.proceed.countDown()
            next.proceed.countDown()
        }
        for (invalid in listOf(-1L, 15L)) {
            provider.current = Selection(invalid)
            repo.setAccess(MediaAccess.PARTIAL)
            runBlocking { withTimeout(10_000) { repo.library.first { !it.checkingAccess && it.error != null } } }
            assertTrue(repo.library.value.items.isEmpty())
            provider.current = Selection(14)
            repo.setAccess(MediaAccess.PARTIAL)
            awaitOnly(14)
        }
        repo.setAccess(MediaAccess.NONE)
        assertTrue(repo.library.value.items.isEmpty())
        assertTrue(repo.library.value.trash.isEmpty())
    }
}
