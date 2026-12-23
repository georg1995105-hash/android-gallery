package io.personal.gallery.data.face

import android.content.Context
import android.graphics.ImageDecoder
import android.util.LruCache
import io.personal.gallery.core.FaceGrouping
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

internal data class FaceScan(val groups: List<List<Long>>, val missing: Int)
/** Bounded, process-only cache. No image, descriptor or group is written to storage or backup. */
internal class FaceAlbums {
    private data class Key(val volume: String, val id: Long, val modified: Long, val bytes: Long, val orientation: Int)
    private fun MediaItem.key() = Key(volume,id,dateModifiedSec,sizeBytes,orientation)
    private val cache = object : LruCache<Key,List<FloatArray>>(2*1024*1024) {
        override fun sizeOf(key: Key, value: List<FloatArray>) = 128+value.sumOf { it.size*4+32 }
    }
    fun clear() { cache.evictAll() }
    suspend fun scan(context: Context, items: List<MediaItem>, progress: suspend (Int)->Unit): FaceScan =
        withContext(Dispatchers.Default) {
            val permitted = items.mapTo(HashSet()){it.key()}
            for (key in cache.snapshot().keys) if (key !in permitted) cache.remove(key)
            val vectors = ArrayList<FaceGrouping.Tag>()
            var missing = 0
            var model: OfflineFaces? = null
            try {
                for ((i,item) in items.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val k=item.key()
                    val hit=cache.get(k)
                    val found = if (hit != null) hit else {
                        val bitmap = try {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,MediaStoreSource.uriOf(item))) { decoder,info,_->
                                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                                val factor=960.0/max(info.size.width,info.size.height)
                                if(factor<1) decoder.setTargetSize(max(1,(factor*info.size.width).roundToInt()),max(1,(factor*info.size.height).roundToInt()))
                            }
                        } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
                        if (bitmap == null) { missing++; emptyList() } else try {
                            val m=model ?: OfflineFaces.open(context).also { model=it }
                            val v=m.descriptors(bitmap)
                            currentCoroutineContext().ensureActive()
                            cache.put(k,v)
                            v
                        } finally { bitmap.recycle() }
                    }
                    for (v in found) vectors.add(FaceGrouping.Tag(i,v))
                    if (i%10==0 || i==items.lastIndex) progress(i+1)
                }
                currentCoroutineContext().ensureActive()
                val groups=FaceGrouping.groups(vectors.asSequence()).map { member -> member.map { items[it].id } }
                FaceScan(groups,missing)
            } finally { model?.close() }
        }
}
