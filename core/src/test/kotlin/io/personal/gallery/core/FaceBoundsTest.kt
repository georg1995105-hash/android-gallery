package io.personal.gallery.core
import org.junit.Assert.*
import org.junit.Test
class FaceBoundsTest {
    @Test fun actualFaceCropsRemainDistinctAndBoundedInBothOrientations() {
        val a=FaceBounds(.1f,.2f,.2f,.4f)
        val b=FaceBounds(.7f,.2f,.8f,.4f)
        for ((w,h) in listOf(1600 to 900,900 to 1600)) {
            val x=requireNotNull(a.crop(w,h)); val y=requireNotNull(b.crop(w,h))
            assertTrue(x.right<y.right)
            for(c in listOf(x,y)) {
                assertTrue(c.left>=0 && c.top>=0 && c.right<=w && c.bottom<=h)
                assertEquals(c.width,c.height)
            }
        }
        assertNull(FaceBounds(Float.NaN,0f,1f,1f).crop(100,100))
        assertNull(FaceBounds(.5f,.5f,.4f,.7f).crop(100,100))
        val edge=requireNotNull(FaceBounds(.93f,.9f,1f,1f).crop(1000,600))
        assertTrue(edge.right<=1000 && edge.bottom<=600)
    }
    @Test fun groupingRetainsSpecificDetectionTokensWithoutMatchingSamePhoto() {
        val tags=sequenceOf(
            FaceGrouping.Tag(0,floatArrayOf(1f,0f),10),
            FaceGrouping.Tag(0,floatArrayOf(0f,1f),11),
            FaceGrouping.Tag(1,floatArrayOf(1f,0f),20),
            FaceGrouping.Tag(1,floatArrayOf(0f,1f),21))
        val result=FaceGrouping.clusters(tags)
        assertEquals(listOf(listOf(10,20),listOf(11,21)),result.map{it.tokens})
        assertEquals(listOf(listOf(0,1),listOf(0,1)),result.map{it.items})
    }
}
