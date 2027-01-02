package io.personal.gallery.data.face

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.FaceBounds
import io.personal.gallery.core.MediaItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FaceIndexDiskTest {
    @Test fun coldCacheIsScopedToCurrentMediaAndRemovedOnOptOut() {
        check(Build.FINGERPRINT.contains("generic") || Build.HARDWARE in setOf("goldfish", "ranchu"))
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val consent=FaceConsent.forApp(ctx)
        check(consent.refresh()==false)
        val a=MediaItem(5L,"external_primary",false,"image/png","fixture",1000L,DateSource.TAKEN,1L,0L,
            64,64,0,96L,1L,"test","Pictures/test/",generationModified=9L)
        val b=a.copy(id=6L)
        val box=FaceBounds(.2f,.2f,.8f,.8f)
        val observation=OfflineFaces.Observation(FloatArray(128){if(it==1)1f else 0f},box)
        val scan=FaceScan(listOf(listOf(5L,6L)),0,listOf(listOf(FaceCover(a,box),FaceCover(b,box))))
        try {
            FaceIndexDisk(ctx).use { it.store(a,listOf(observation));assertNull(it.observations(a)) }
            assertEquals(true,consent.saveAndReadBack(true,consent.begin(true)))
            FaceIndexDisk(ctx).use { it.store(a,listOf(observation));it.store(b,emptyList());it.storeSummary(listOf(a,b),scan) }
            FaceIndexDisk(ctx).use { fresh ->
                assertTrue(fresh.previous(listOf(a,b))!!.complete)
                assertEquals(scan.groups,fresh.previous(listOf(a,b))!!.scan.groups)
                assertArrayEquals(observation.descriptor,fresh.observations(a)!!.single().descriptor,0f)
                assertEquals(emptyList<OfflineFaces.Observation>(),fresh.observations(b))
                val reset = a.copy(volumeVersion = "reset")
                assertNull(fresh.observations(reset))
                assertFalse(fresh.previous(listOf(reset,b))!!.complete)
                val changed=a.copy(generationModified=10L)
                assertNull(fresh.observations(changed))
                assertFalse(fresh.previous(listOf(changed,b))!!.complete)
                assertTrue(fresh.previous(listOf(b))!!.scan.groups.isEmpty())
                fresh.prune(setOf(FaceIndexDisk.stamp(b)))
                assertNull(fresh.observations(a))
                assertEquals(false,consent.saveAndReadBack(false,consent.begin(false)))
                assertFalse(java.io.File(ctx.noBackupFilesDir,"face-index-v1.db").exists())
                assertEquals(true,consent.saveAndReadBack(true,consent.begin(true)))
                fresh.store(a,listOf(observation))
                FaceIndexDisk(ctx).use { renewed -> assertNull(renewed.observations(a));assertNull(renewed.previous(listOf(a,b))) }
            }
        } finally { assertEquals(false,consent.saveAndReadBack(false,consent.begin(false))) }
    }
}
