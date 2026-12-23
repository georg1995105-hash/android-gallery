package io.personal.gallery.data.face

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineFacesSmokeTest {
    @Test fun sameFabricatedFaceRemainsTogetherAfterRotation() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        OfflineFaces.open(context).use { model ->
            val tags=mutableListOf<io.personal.gallery.core.FaceGrouping.Tag>()
            for((i,tilt) in listOf(0f,9f).withIndex()){
                val b=ProceduralPortraits.render(0,tilt)
                val v=try{model.descriptors(b)}finally{b.recycle()}
                assertEquals("YuNet should detect the fabricated face",1,v.size)
                tags.add(io.personal.gallery.core.FaceGrouping.Tag(i,v.single()))
            }
            assertEquals(listOf(listOf(0,1)),io.personal.gallery.core.FaceGrouping.groups(tags.asSequence()))
        }
    }
    @Test fun packagedNetworksOpenOfflineAndBlankNeverFormsAGroup() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val b=Bitmap.createBitmap(320,480,Bitmap.Config.ARGB_8888)
        try {
            b.eraseColor(Color.rgb(180,172,168))
            OfflineFaces.open(context).use { model -> assertTrue(model.descriptors(b).isEmpty()) }
        } finally { b.recycle() }
    }
}
