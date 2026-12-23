package io.personal.gallery.data.face

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.GalleryApp
import io.personal.gallery.MainActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FaceAlbumsEntryTest {
    @get:Rule(order=0) val permission:GrantPermissionRule=if(Build.VERSION.SDK_INT>=33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
        else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    @get:Rule(order=1) val compose=createAndroidComposeRule<MainActivity>()
    @Test fun failedOptOutNeverClaimsDurableOffAndRetryWorksWithoutOriginals() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(),"face-consent-test-").toFile()
        val marker=java.io.File(dir,"marker")
        var failure=true
        val consent=FaceConsent(marker){f->
            if(failure) throw java.io.IOException("injected fixture unlink failure")
            java.nio.file.Files.delete(f.toPath())
        }
        try {
            assertEquals(true,consent.saveAndReadBack(true,consent.begin(true)))
            val off=consent.begin(false)
            assertTrue(consent.paused.value)
            assertEquals(true,consent.saveAndReadBack(false,off))
            assertTrue(consent.paused.value)
            assertEquals(true,consent.read()) // A return to the screen must show persisted ON + paused warning.
            assertEquals(true,FaceConsent(marker).read()) // Fresh process would read ON, not durable OFF.
            failure=false
            assertEquals(false,consent.saveAndReadBack(false,consent.begin(false)))
            assertEquals(false,FaceConsent(marker).read())
            assertEquals(true,consent.saveAndReadBack(true,consent.begin(true)))
            assertFalse(consent.paused.value)
        } finally { marker.delete();dir.delete() }
    }

    @Test fun startsFromGalleryRootAndOnlySyntheticFolderGroupsTwoRotations() {
        check(Build.FINGERPRINT.contains("generic") || Build.HARDWARE in setOf("goldfish","ranchu")) { "Только изолированный эмулятор" }
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val resolver=ctx.contentResolver;val name="FaceAlbumQA_"+System.nanoTime()
        val inserted=mutableListOf<Uri>()
        fun back() { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); compose.waitForIdle() }
        try {
            for ((i,tilt) in listOf(0f,9f).withIndex()){
                val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),ContentValues().apply{
                    put(MediaStore.MediaColumns.DISPLAY_NAME,"p"+i+".png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH,"Pictures/"+name+"/")
                    put(MediaStore.MediaColumns.MIME_TYPE,"image/png");put(MediaStore.MediaColumns.IS_PENDING,1)
                }))
                inserted.add(uri)
                val b=ProceduralPortraits.render(0,tilt)
                try{checkNotNull(resolver.openOutputStream(uri)).use{check(b.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{b.recycle()}
                resolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
            }
            compose.onNodeWithTag("tab_folders").performClick()
            compose.waitUntil(30_000){(ctx.applicationContext as GalleryApp).container.media.library.value.folders.any{it.name==name}}
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag("content_album_face_groups"))
            compose.onNodeWithTag("content_album_face_groups").performClick()
            compose.onNodeWithTag("face_groups_enable").assertIsEnabled().performClick()
            compose.waitUntil(5_000){ FaceConsent.forApp(ctx).saved.value == true }
            back()
            compose.onNodeWithTag("tab_photos").performClick()
            val session=(ctx.applicationContext as GalleryApp).container.faceAlbums
            compose.waitUntil(75_000) { session.state.value.result?.groups?.any { it.size>=2 } == true && !session.state.value.running }
            val finished=session.state.value
            compose.onNodeWithTag("tab_folders").performClick()
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag("content_album_face_groups"))
            compose.onNodeWithTag("content_album_face_groups").performClick()
            assertSame(finished,session.state.value) // entering the folder cannot restart/reset the session
            compose.waitUntil(75_000){compose.onAllNodesWithTag("face_group_0").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("face_groups_error").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("face_groups_empty").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("face_group_0").assertIsDisplayed().performClick()
            compose.onNodeWithTag("media_grid").assertExists()
            back()
            compose.onNodeWithTag("face_group_0").assertIsDisplayed()
            back()
            compose.onNodeWithTag("folders_grid").assertIsDisplayed()
            compose.onNodeWithTag("open_settings").assertIsDisplayed().performClick()
            compose.onNodeWithTag("face_groups_enable").assertIsOn().performClick()
            back()
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag("content_album_face_groups"))
            compose.onNodeWithTag("content_album_face_groups").performClick()
            compose.onNodeWithTag("face_groups_enable").assertIsEnabled()
            compose.onNodeWithTag("face_group_0").assertDoesNotExist()
            assertTrue(inserted.all{uri->resolver.openInputStream(uri)?.use{it.read()>=0}==true})
        } finally { inserted.forEach{resolver.delete(it,null,null)} }
    }
}
