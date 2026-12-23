package io.personal.gallery.data.media

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resumeWithException

/** Run inside Coil's fetch context. Cancel an in-flight provider call, not just its completed Job. */
internal suspend fun <T> cancellableThumbnail(
    cancelLoad: () -> Unit,
    discardUndelivered: (T) -> Unit,
    load: () -> T,
): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancelLoad() }
    if (!continuation.isActive) return@suspendCancellableCoroutine
    val value = try {
        load()
    } catch (e: Exception) {
        continuation.resumeWithException(e)
        return@suspendCancellableCoroutine
    }
    // Prompt cancellation can win after load() returned but before the caller receives the bitmap.
    continuation.resume(value) { _, undelivered, _ -> discardUndelivered(undelivered) }
}
