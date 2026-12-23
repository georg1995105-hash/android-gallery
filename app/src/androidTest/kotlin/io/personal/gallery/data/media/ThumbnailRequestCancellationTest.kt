package io.personal.gallery.data.media

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** The latches model a delayed MediaProvider; these tests neither read media nor require Android APIs. */
class ThumbnailRequestCancellationTest {
    private val timeout = 3L
    private fun CountDownLatch.expect() = assertTrue("fixture timeout", await(timeout, TimeUnit.SECONDS))

    @Test fun cancelBeforeProviderSkipsLoad() = runBlocking {
        val poised = CountDownLatch(1)
        val begin = CountDownLatch(1)
        val calls = AtomicInteger()
        val signals = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            poised.countDown()
            begin.expect()
            cancellableThumbnail({ signals.incrementAndGet() }, { _: Int -> error("nothing to discard") }) {
                calls.incrementAndGet()
            }
            error("cancelled request returned to caller")
        }
        try { poised.expect(); job.cancel() } finally { begin.countDown() }
        job.join()
        assertTrue(job.isCancelled); assertEquals(0, calls.get()); assertEquals(1, signals.get())
    }

    @Test fun cancelDuringLoadUnblocksProviderAndKeepsCancellation() = runBlocking {
        val entered = CountDownLatch(1)
        val wake = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val signals = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            cancellableThumbnail<Int>(
                { signals.incrementAndGet(); wake.countDown() }, { error("no result to discard") },
            ) {
                entered.countDown()
                try { wake.expect(); throw IOException("provider acknowledged cancellation") }
                finally { ended.countDown() }
            }
            error("cancelled request returned to caller")
        }
        try { entered.expect(); job.cancel(); ended.expect() } finally { wake.countDown() }
        job.join()
        assertTrue(job.isCancelled); assertEquals(1, signals.get())
    }

    @Test fun lateBitmapIsDiscardedExactlyOnceAndNeverDelivered() = runBlocking {
        val entered = CountDownLatch(1)
        val wake = CountDownLatch(1)
        val bitmap = Any()
        val discarded = AtomicInteger()
        val delivered = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            cancellableThumbnail(
                { wake.countDown() }, { result -> assertSame(bitmap, result); discarded.incrementAndGet() },
            ) { entered.countDown(); wake.expect(); bitmap } // provider returned despite cancel
            delivered.incrementAndGet()
        }
        try { entered.expect(); job.cancel() } finally { wake.countDown() }
        job.join()
        assertEquals(1, discarded.get()); assertEquals(0, delivered.get())
    }

    @Test fun cancellationAfterOwnershipTransferDoesNotRecycleUsedBitmap() = runBlocking {
        val delivered = CountDownLatch(1)
        val bitmap = Any()
        val discarded = AtomicInteger()
        val signals = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            val result = cancellableThumbnail({ signals.incrementAndGet() }, { _: Any -> discarded.incrementAndGet() }) { bitmap }
            assertSame(bitmap, result)
            delivered.countDown()
            awaitCancellation()
        }
        delivered.expect(); job.cancelAndJoin()
        assertEquals(0, discarded.get()); assertEquals(0, signals.get())
    }

    @Test fun providerExceptionIsNotReplacedBySuccessOrCancellation() = runBlocking {
        val original = IOException("provider error")
        try {
            cancellableThumbnail<Int>({ error("not cancelled") }, { error("nothing to discard") }) { throw original }
            fail("provider error lost")
        } catch (e: IOException) { assertSame(original, e) }
    }
}
