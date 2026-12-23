package io.personal.gallery.core

import org.junit.Assert.*
import org.junit.Test

class FaceGroupingTest {
    private fun t(id: Int, vararg v: Float) = FaceGrouping.Tag(id, v)
    @Test fun repeatDifferentFacesInTwoPhotos() {
        val tags = sequenceOf(t(0,1f,0f),t(0,0f,1f),t(1,.98f,.02f),t(1,.01f,1f),t(2,.99f,.02f))
        assertEquals(listOf(listOf(0,1,2),listOf(0,1)), FaceGrouping.groups(tags))
    }
    @Test fun singletonAmbiguousAndInvalidCannotForceMatch() {
        val tags = sequenceOf(t(0,1f,0f),t(1,0f,1f),t(2,1f,1f),t(3,Float.NaN,0f),t(4,0f,0f))
        assertTrue(FaceGrouping.groups(tags).isEmpty())
    }
    @Test fun faceTwiceInOneImageIsNotTwoPhotos() {
        assertTrue(FaceGrouping.groups(sequenceOf(t(9,1f,0f),t(9,1f,0f))).isEmpty())
    }
}
