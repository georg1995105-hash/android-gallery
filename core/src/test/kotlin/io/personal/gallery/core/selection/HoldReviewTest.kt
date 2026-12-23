package io.personal.gallery.core.selection

import org.junit.Assert.assertEquals
import org.junit.Test

class HoldReviewTest {
    @Test fun verticalIntentIsStrictAndReversible() {
        val n = HoldReview.Choice.NEUTRAL
        val t = HoldReview.Choice.TRASH
        val k = HoldReview.Choice.KEEP
        listOf(Triple(0f, 0f, n), Triple(0f, -63f, n), Triple(0f, -64f, t),
            Triple(0f, 64f, k), Triple(80f, -80f, n), Triple(48f, -80f, t),
            Triple(0f, Float.NaN, n), Triple(Float.POSITIVE_INFINITY, -80f, n))
            .forEach { (dx, dy, want) -> assertEquals(want, HoldReview.choice(dx, dy, 64f)) }
        assertEquals(n, HoldReview.choice(0f, -20f, 0f))
        // Releasing back near the initial position does not act on a previous upward crossing.
        assertEquals(t, HoldReview.choice(0f, -100f, 64f))
        assertEquals(k, HoldReview.choice(0f, 100f, 64f))
        assertEquals(n, HoldReview.choice(0f, -2f, 64f))
    }
}
