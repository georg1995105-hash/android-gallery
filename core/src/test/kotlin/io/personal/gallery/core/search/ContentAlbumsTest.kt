package io.personal.gallery.core.search

import org.junit.Assert.*
import org.junit.Test

class ContentAlbumsTest {
    private val vocabulary = listOf("cat", "receipt", "person", "text")
    private fun row(vararg pairs: Pair<Int,Float>, text: String = "") = SearchEntry(1L, 7L, 11L,
        ByteArray(0), 1f, pairs.map { it.first }.toIntArray(), pairs.map { it.second }.toFloatArray(), text)
    private fun test(a: ContentAlbum, r: SearchEntry?, path: String? = null) =
        ContentAlbums.matches(a, path, r, vocabulary, 2, .20f)
    @Test fun strictVisualDocumentNotTextCaptionOrFilename() {
        assertTrue(test(ContentAlbum.DOCUMENTS, row(1 to .48f)))
        assertFalse(test(ContentAlbum.DOCUMENTS,row(0 to .61f,3 to .22f,text="документ")))
        assertFalse(test(ContentAlbum.DOCUMENTS,row(1 to .08f)))
        assertFalse(test(ContentAlbum.DOCUMENTS,row(0 to .40f,2 to .32f,1 to .24f)))
    }
    @Test fun paperLikeImageCanBeClassifiedByTwoIndependentDocumentSignals() {
        assertTrue(test(ContentAlbum.DOCUMENTS,row(3 to .8f,text="Договор аренды квартиры")))
        assertFalse(test(ContentAlbum.DOCUMENTS,row(0 to .8f,text="Договор аренды квартиры")))
        assertFalse(test(ContentAlbum.DOCUMENTS,row(3 to .8f,text="Только договор")))
    }
    @Test fun peopleIsOnlyAVisualCategory() {
        assertTrue(test(ContentAlbum.PEOPLE,row(2 to .8f)))
        assertFalse(test(ContentAlbum.PEOPLE,row(1 to .8f)))
    }
    @Test fun screenshotIsScopedToAnExactDirectory() {
        assertTrue(test(ContentAlbum.SCREENSHOTS,null,"Pictures/Screenshots/"))
        assertFalse(test(ContentAlbum.SCREENSHOTS,null,"Pictures/ScreenshotsFromChats/"))
        assertFalse(test(ContentAlbum.DOCUMENTS,null,"Documents/"))
    }
}
