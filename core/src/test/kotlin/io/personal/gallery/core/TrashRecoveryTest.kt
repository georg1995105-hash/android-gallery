package io.personal.gallery.core

import org.junit.Assert.*
import org.junit.Test

class TrashRecoveryTest {
    private data class Row(val volume: String, val id: Long, val generation: Long)
    private val video = Row("external_primary", 17L, 3L)
    private val other = Row("external_primary", 18L, 9L)
    private val replacement = video.copy(generation = 4L)
    @Test fun resultOkWithoutEffectRequestsForUnchangedOriginalOnlyOnce() {
        val gate = TrashRecovery(listOf(video, other))
        assertEquals(listOf(video), gate.request(listOf(video, video, replacement, video.copy(volume="sdcard"))))
        assertTrue(gate.request(listOf(other)).isEmpty())
        assertEquals(listOf(video), gate.consume(true, listOf(video, replacement, other)))
        assertTrue(gate.consume(true, listOf(video)).isEmpty())
    }
    @Test fun declinedSecondSystemConsentNeverWrites() {
        val gate = TrashRecovery(listOf(video)); gate.request(listOf(video))
        assertTrue(gate.consume(false, listOf(video)).isEmpty())
        assertTrue(gate.consume(true, listOf(video)).isEmpty())
    }
    @Test fun missingOrReplacedMediaAfterGrantNeverWrites() {
        val gate = TrashRecovery(listOf(video, other)); gate.request(listOf(video, other))
        assertTrue(gate.consume(true, listOf(replacement)).isEmpty())
    }
    @Test fun noOriginalIdentityNoAutomaticWriteOrPrompt() {
        assertTrue(TrashRecovery(emptyList<Row>()).request(listOf(video)).isEmpty())
        assertTrue(TrashRecovery(listOf(video)).request(emptyList()).isEmpty())
        assertTrue(TrashRecovery(listOf(video)).consume(true, listOf(video)).isEmpty())
    }
}
