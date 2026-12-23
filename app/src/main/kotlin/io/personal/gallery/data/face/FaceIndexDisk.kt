package io.personal.gallery.data.face

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.personal.gallery.core.FaceBounds
import io.personal.gallery.core.MediaItem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Worker-thread only. App-private, no backup, no originals/portraits, never usable without local opt-in.
 * Both positive and negative observations are cached. Names and identity labels are never collected. */
internal class FaceIndexDisk(private val app: Context) : AutoCloseable {
    private val consent = FaceConsent.forApp(app)
    private var db: SQLiteDatabase? = null
    private var secret: SecretKey? = null
    private val generation = synchronized(lock) { epoch }
    private fun allowed() = generation == epoch && consent.saved.value == true && !consent.paused.value
    private fun database(): SQLiteDatabase = db ?: SQLiteDatabase.openOrCreateDatabase(file(app), null).also {
        try {
            it.execSQL("CREATE TABLE IF NOT EXISTS face_cache_v1(k TEXT PRIMARY KEY NOT NULL, v BLOB NOT NULL)")
            db = it; openStores.add(this)
        } catch (e: Exception) { it.close(); throw e }
    }
    private fun key(): SecretKey = secret ?: run {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }).also { secret = it }
    }

    private fun seal(k: String, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key()); updateAAD(k.toByteArray(Charsets.UTF_8)); require(iv.size == 12); iv + doFinal(data)
    }
    private fun unseal(k: String, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        require(data.size >= 28); init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128,data,0,12))
        updateAAD(k.toByteArray(Charsets.UTF_8)); doFinal(data,12,data.size-12)
    }
    private fun read(k: String): ByteArray? = synchronized(lock) {
        if (!allowed()) return@synchronized null
        try {
            database().rawQuery("SELECT v FROM face_cache_v1 WHERE k=?", arrayOf(k)).use { c ->
                if (!c.moveToFirst()) null else unseal(k, c.getBlob(0))
            }
        } catch (_: Exception) { null } // Treat unavailable, obsolete or invalid cache as a miss, never as an empty result.
    }
    private fun write(k: String, data: ByteArray): Unit = synchronized(lock) {
        if (allowed()) try {
            database().insertWithOnConflict("face_cache_v1", null, ContentValues().apply {
                put("k",k);put("v",seal(k,data))
            }, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Exception) { /* analysis still works without a disk cache */ }
    }
    fun prune(live: Set<String>): Unit = synchronized(lock) {
        if (allowed()) try {
            val d=database()
            val old=mutableListOf<String>()
            d.rawQuery("SELECT k FROM face_cache_v1", null).use { c -> while(c.moveToNext()) {
                val k=c.getString(0); if(k!=SUMMARY && k !in live) old.add(k)
            } }
            if(old.isNotEmpty()) { d.beginTransaction();try {
                old.forEach { d.delete("face_cache_v1","k=?",arrayOf(it)) };d.setTransactionSuccessful()
            } finally { d.endTransaction() } }
        } catch (_: Exception) { }
    }
    fun observations(item: MediaItem): List<OfflineFaces.Observation>? = read(stamp(item))?.let { bytes ->
        try { DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val count=input.readInt(); require(count in 0..128 && bytes.size==4+count*(128+4)*4)
            List(count) {
                val bounds=input.bounds()
                val vector=FloatArray(128) { input.readFloat().also { require(it.isFinite()) } }
                OfflineFaces.Observation(vector,bounds)
            }
        } } catch (_: Exception) { null }
    }
    fun store(item: MediaItem, found: List<OfflineFaces.Observation>) {
        if(found.size>128 || found.any{it.descriptor.size!=128})return
        val b=ByteArrayOutputStream()
        DataOutputStream(b).use { out -> out.writeInt(found.size); found.forEach { o ->
            out.bounds(o.bounds);o.descriptor.forEach(out::writeFloat)
        } }; write(stamp(item),b.toByteArray())
    }

    data class Previous(val scan: FaceScan, val complete: Boolean)
    fun previous(items: List<MediaItem>): Previous? = read(SUMMARY)?.let { bytes -> try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val byStamp=items.associateBy(::stamp);val indexed=input.readInt()
            require(indexed in 0..MAX_ITEMS)
            var identical=indexed==items.size
            repeat(indexed) { if(input.readUTF() !in byStamp) identical=false }
            val groupCount=input.readInt();require(groupCount in 0..MAX_ITEMS)
            val covers=mutableListOf<List<FaceCover>>()
            repeat(groupCount) {
                val n=input.readInt();require(n in 0..MAX_ITEMS)
                val group=mutableListOf<FaceCover>()
                repeat(n) { val item=byStamp[input.readUTF()];val b=input.bounds();if(item!=null)group.add(FaceCover(item,b)) }
                if(group.size>=2)covers.add(group)
            }
            require(input.available()==0)
            Previous(FaceScan(covers.map{g->g.map{it.item.id}},0,covers),identical)
        }
    } catch (_: Exception) { null } }
    fun storeSummary(items: List<MediaItem>, scan: FaceScan) {
        // SQLite CursorWindow is commonly 2 MiB. Large libraries can always fall back to per-file rows.
        if(scan.missing!=0 || items.size>MAX_ITEMS)return
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(items.size);items.forEach {out.writeUTF(stamp(it));if(bytes.size()>MAX_SUMMARY)return}
            out.writeInt(scan.covers.size);scan.covers.forEach { g -> out.writeInt(g.size);g.forEach {
                out.writeUTF(stamp(it.item));out.bounds(it.bounds);if(bytes.size()>MAX_SUMMARY)return
            } }
        };write(SUMMARY,bytes.toByteArray())
    }
    override fun close() { synchronized(lock) { db?.close();db=null;secret=null;openStores.remove(this) } }
    companion object {
        private val lock=Any()
        private var epoch=0L
        private val openStores=mutableSetOf<FaceIndexDisk>()
        private const val ALIAS="io.personal.gallery.faceIndex.v1"
        private const val SUMMARY="@summary-v1"
        private const val MAX_ITEMS=100_000
        private const val MAX_SUMMARY=1_000_000
        internal fun stamp(i: MediaItem)="${i.volume}|${i.id}|${i.dateModifiedSec}|${i.sizeBytes}|${i.orientation}|${i.width}x${i.height}|${i.generationModified}"
        private fun file(c: Context)=File(c.noBackupFilesDir,"face-index-v1.db")
        private fun DataOutputStream.bounds(b: FaceBounds){writeFloat(b.left);writeFloat(b.top);writeFloat(b.right);writeFloat(b.bottom)}
        private fun DataInputStream.bounds()=FaceBounds(readFloat(),readFloat(),readFloat(),readFloat()).also{
            require(it.left in 0f..1f && it.top in 0f..1f && it.right in it.left..1f && it.bottom in it.top..1f)
        }

        /** Called on the same IO path as the opt-out marker. Old workers may not read or write after this point. */
        fun erase(c: Context): Unit = synchronized(lock) {
            epoch++
            openStores.toList().forEach { it.close() }
            val f=file(c)
            if (f.exists()) check(SQLiteDatabase.deleteDatabase(f) || !f.exists()) { "face cache not removed" }
            val ks=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
            if(ks.containsAlias(ALIAS))ks.deleteEntry(ALIAS)
        }
    }
}
