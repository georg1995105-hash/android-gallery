package io.personal.gallery

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry

/** Downloads survive Gradle uninstalling the test app before adb pulls the evidence. */
internal fun saveQualityEvidence(name: String, bitmap: Bitmap) {
    val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/GalleryQualityEvidence/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: error("Evidence insert failed")
    resolver.openOutputStream(uri)!!.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
}
