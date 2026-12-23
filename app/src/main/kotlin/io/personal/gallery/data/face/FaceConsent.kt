package io.personal.gallery.data.face

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Private opt-in marker; the session veto is shared across album screens, never stored as a face result. */
internal class FaceConsent(private val marker:File,private val remove:(File)->Unit={ Files.delete(it.toPath()) }) {
    private val stored=MutableStateFlow<Boolean?>(null)
    val saved:StateFlow<Boolean?> = stored
    private val checked=MutableStateFlow(false)
    val initialized:StateFlow<Boolean> = checked
    fun refresh():Boolean? = read().also { stored.value=it; checked.value=true }
    private val hold=MutableStateFlow(false)
    val paused:StateFlow<Boolean> = hold
    private val revision=AtomicLong()
    private val ioLock=Any()

    /** null means unreadable or an unexpected file type, not an observed opt-out. */
    fun read():Boolean? = try {
        if (Files.readAttributes(marker.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS).isRegularFile) true else null
    } catch (_:NoSuchFileException) { false }
      catch (_:IOException) { null } catch (_:SecurityException) { null }

    @Synchronized fun begin(enable:Boolean):Long {
        if(!enable) hold.value=true
        return revision.incrementAndGet()
    }

    /** IO thread. A switch may only report a durable change after independent marker readback. */
    fun saveAndReadBack(enable:Boolean,ticket:Long):Boolean? = synchronized(ioLock) {
        if(ticket!=revision.get()) return@synchronized read()
        try {
            when(read()) {
                true -> if(!enable) remove(marker) else Unit
                false -> if(enable) Files.createFile(marker.toPath()) else Unit
                null -> Unit // Never overwrite an unknown object.
            }
        } catch (_:IOException) { } catch (_:SecurityException) { }
        val actual=read()
        stored.value=actual
        checked.value=true
        synchronized(this) {
            if(enable && actual==true && ticket==revision.get()) hold.value=false
        }
        actual
    }
    companion object {
        private var instance:FaceConsent?=null
        @Synchronized fun forApp(context:Context):FaceConsent = instance ?: FaceConsent(
            File(context.applicationContext.noBackupFilesDir,"local_face_albums_enabled")
        ) { marker ->
            try { FaceIndexDisk.erase(context.applicationContext) } catch (e: Exception) { throw IOException("Failed to clear the private face index", e) }
            Files.delete(marker.toPath())
        }.also { instance=it }
    }
}
