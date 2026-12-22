package io.personal.gallery

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.ui.gallery.ThumbnailStatus
import io.personal.gallery.ui.gallery.rememberThumbnailStatus
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryThumbnailStateTest {
    @get:Rule(order = 0) val access: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun changingRequestAndSuccessBothClearOldFailure() {
        // Only identity is used: this synthetic URI is never opened.
        val uri = Uri.parse("content://gallery-test/images/1")
        val request = mutableStateOf(ThumbRequest(uri, 1, 180))
        lateinit var visible: ThumbnailStatus
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val slot = rememberThumbnailStatus(request.value)
                SideEffect { visible = slot }
            }
        }
        lateinit var old: ThumbnailStatus
        compose.runOnIdle {
            old = visible
            old.failure()
            assertTrue(old.failed)
            old.success()
            assertFalse(old.failed)
            old.failure()
            // The same item's timestamp / grid column size changed.
            request.value = ThumbRequest(uri, 2, 360)
        }
        compose.runOnIdle {
            assertNotSame(old, visible)
            assertFalse(visible.failed)
            old.failure()
            assertFalse(visible.failed)
            visible.failure()
            assertTrue(visible.failed)
            visible.success()
            assertFalse(visible.failed)
        }
    }
}
