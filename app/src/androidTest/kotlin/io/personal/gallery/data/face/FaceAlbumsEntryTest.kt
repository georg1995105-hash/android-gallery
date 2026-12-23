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
    @Test fun rootOpensWithoutScanningAndOnlySyntheticFolderGroupsTwoRotations() {
        check(Build.FINGERPRINT.contains("generic") || Build.HARDWARE in setOf("goldfish","ranchu")) { "Только изолированный эмулятор" }
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val resolver=ctx.contentResolver;val name="FaceAlbumQA_"+System.nanoTime()
        val inserted=mutableListOf<Uri>()
        fun back()=compose.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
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
            compose.onNodeWithTag("face_groups_enable").assertIsOff()
            back()
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag("folder_"+name))
            compose.onNodeWithTag("folder_"+name).performClick()
            compose.onNodeWithTag("content_album_face_groups").performClick()
            compose.onNodeWithTag("face_groups_enable").assertIsOff().performClick()
            compose.waitUntil(75_000){compose.onAllNodesWithTag("face_group_0").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("face_groups_error").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("face_groups_empty").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("face_group_0").assertIsDisplayed().performClick()
            compose.onNodeWithTag("media_grid").assertExists()
            back()
            compose.onNodeWithTag("face_groups_enable").assertIsOn().performClick()
            compose.onNodeWithTag("face_group_0").assertDoesNotExist()
            assertTrue(inserted.all{uri->resolver.openInputStream(uri)?.use{it.read()>=0}==true})
        } finally { inserted.forEach{resolver.delete(it,null,null)} }
    }
}
