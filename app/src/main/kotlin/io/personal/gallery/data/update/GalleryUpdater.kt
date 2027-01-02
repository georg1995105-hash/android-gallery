package io.personal.gallery.data.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import io.personal.gallery.core.GalleryUpdatePolicy
import io.personal.gallery.core.GalleryUpdatePolicy.Identity
import io.personal.gallery.core.GalleryUpdatePolicy.Release
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Early Android 13 only calls collectCertificates() when GET_SIGNATURES is set.
// That flag is a parsing trigger only. Trust always comes from SigningInfo.
@Suppress("DEPRECATION")
internal fun galleryArchiveFlags(sdk: Int): Int =
    if (sdk == Build.VERSION_CODES.TIRAMISU)
        PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    else PackageManager.GET_SIGNING_CERTIFICATES

/** No device identifiers, cookies, Gallery data, or owner's cloud credentials go into these requests. */
class GalleryUpdater(context: Context) {
    private val app = context.applicationContext
    private val pm get() = app.packageManager
    private val dir get() = File(app.cacheDir,"gallery-official-update")
    private val prefs get() = app.getSharedPreferences("gallery-update-session",Context.MODE_PRIVATE)
    val installAllowed get() = pm.canRequestPackageInstalls()

    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        lock.withLock {
            prune(null, partialOnly = true)
            val bytes=request(URI(GalleryUpdatePolicy.FEED)) { raw, _ ->
                val out=ByteArrayOutputStream(); val buf=ByteArray(4096)
                while(true) { val n=raw.read(buf); if(n<0)break
                    require(out.size()+n<=32768){"Ответ сервера обновлений слишком большой"};out.write(buf,0,n)
                };out.toByteArray()
            }
            val o=JSONObject(bytes.toString(Charsets.UTF_8))
            fun integer(key:String):Long = when(val n=o.get(key)) { is Int->n.toLong();is Long->n;else->error("Некорректное поле: "+key) }
            val release=GalleryUpdatePolicy.validate(Release(integer("versionCode"),o.getString("versionName"),
                o.getString("apkUrl"),integer("size"),o.getString("sha256")))
            val newer=release.takeIf { it.code>installed().code }
            prune(newer?.sha)
            newer
        }
    }

    private suspend fun <T> request(initial:URI, block:(InputStream,Long)->T):T = suspendCancellableCoroutine { continuation ->
        val active=AtomicReference<HttpURLConnection?>()
        continuation.invokeOnCancellation { active.get()?.disconnect() }
        try {
            val result=performRequest(initial,{ c ->
                active.set(c)
                if(c!=null && !continuation.isActive) {
                    c.disconnect()
                    throw java.util.concurrent.CancellationException("Отменено")
                }
            },block)
            if(continuation.isActive)continuation.resumeWith(Result.success(result))
        }catch(e:Exception){if(continuation.isActive)continuation.resumeWith(Result.failure(e))}
    }
    private fun <T> performRequest(initial:URI, track:(HttpURLConnection?)->Unit, block:(InputStream,Long)->T):T {
        var next=initial
        for(i in 0..5){
            require(GalleryUpdatePolicy.allowUrl(next,initial,i!=0)){"Недопустимый адрес сервера обновлений"}
            val c=next.toURL().openConnection() as HttpURLConnection
            try {
                track(c)
                c.instanceFollowRedirects=false;c.useCaches=false;c.connectTimeout=15_000;c.readTimeout=30_000
                c.setRequestProperty("Accept-Encoding","identity")
                val code=c.responseCode
                if(code in listOf(301,302,303,307,308)){
                    next=next.resolve(c.getHeaderField("Location")?:throw IOException("Переход без адреса"))
                } else {
                    if(code!=200)throw IOException("Сервер обновлений: HTTP "+code)
                    return c.inputStream.use { block(it,c.contentLengthLong) }
                }
            } finally { c.disconnect();track(null) }
        }
        throw IOException("Слишком много перенаправлений")
    }

    suspend fun download(r:Release):Unit=withContext(Dispatchers.IO){
        val job=currentCoroutineContext()
        lock.withLock {
            GalleryUpdatePolicy.validate(r)
            require(dir.isDirectory || dir.mkdirs()){"Не удалось открыть кэш обновлений"}
            val ready=file(r)
            if(ready.isFile && ready.length()==r.size){
                try {
                    ready.inputStream().use { GalleryUpdatePolicy.copyVerified(it,DiscardBytes,r){!job.isActive} }
                    verifyArchive(r,ready);return@withLock
                }catch(e:java.util.concurrent.CancellationException){throw e}
                catch(_:Exception){ready.delete()}
            }
            require(dir.usableSpace>=r.size+16L*1024*1024){"Недостаточно места для загрузки обновления"}
            prune(r.sha)
            val tmp=File.createTempFile("transfer-",".part.apk",dir)
            try {
                request(URI(r.url)){raw,advertised->
                    require(advertised<0 || advertised==r.size){"Размер APK не совпадает с описанием"}
                    FileOutputStream(tmp).use { GalleryUpdatePolicy.copyVerified(raw,it,r){!job.isActive} }
                }
                job.ensureActive();verifyArchive(r,tmp)
                Files.move(tmp.toPath(),ready.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            }finally{tmp.delete()}
            Unit
        }
    }
    suspend fun discard(waitingSession:Int=-1)=withContext(Dispatchers.IO){lock.withLock{
        if(waitingSession>=0 && prefs.getInt("id",-1)==waitingSession){
            runCatching{pm.packageInstaller.abandonSession(waitingSession)}
            prefs.edit().remove("id").remove("sha").apply()
        }
        prune(null)
    }}
    private fun file(r:Release)=File(dir,r.sha+".apk")
    private fun prune(keep:String?,partialOnly:Boolean=false) {
        dir.listFiles()?.forEach { f->
            if(f.isFile && ((f.name.startsWith("transfer-")&&f.name.endsWith(".part.apk")) ||
                    (!partialOnly && f.name.matches(Regex("[0-9a-f]{64}\\.apk")) && f.name!=keep?.plus(".apk")))) f.delete()
        }
    }
    @Suppress("DEPRECATION")
    private fun installed()=identity(pm.getPackageInfo(app.packageName,PackageManager.GET_SIGNING_CERTIFICATES))
    internal fun identity(p:PackageInfo):Identity {
        val current=p.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?:throw IOException("Android не подтвердил подпись APK")
        val signers=current.mapTo(mutableSetOf()) {
            GalleryUpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))
        }
        return Identity(p.packageName,p.longVersionCode,p.versionName.orEmpty(),signers)
    }
    @Suppress("DEPRECATION")
    internal fun archiveIdentity(f:File):Identity {
        val a=pm.getPackageArchiveInfo(f.absolutePath,galleryArchiveFlags(Build.VERSION.SDK_INT))
            ?:throw IOException("Android не распознал APK обновления")
        return identity(a)
    }
    private fun verifyArchive(r:Release,f:File){
        GalleryUpdatePolicy.verifyIdentity(r,installed(),archiveIdentity(f))
    }

    /** User pressed Install in our dialog. Android performs its own signature checks and asks for its own consent. */
    suspend fun stage(r:Release):Int=withContext(Dispatchers.IO){
        val job=currentCoroutineContext()
        lock.withLock{
            GalleryUpdatePolicy.validate(r); require(installAllowed){"Android не разрешил установку из Галереи"}
            val f=file(r); require(f.isFile && f.length()==r.size){"Повторите загрузку обновления"}
            verifyArchive(r,f)
            val installer=pm.packageInstaller
            // Only a session previously created by this updater may be superseded on an explicit retry.
            val prev=prefs.getInt("id",-1)
            if(prev>=0)runCatching { installer.abandonSession(prev) }
            val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName);setSize(r.size)
                if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            val id=installer.createSession(params);var committed=false
            try{
                require(prefs.edit().putInt("id",id).putString("sha",r.sha).commit()){"Не удалось сохранить состояние установки"}
                GalleryInstallEvents.state.value=null
                installer.openSession(id).use { session->
                    session.openWrite("base.apk",0,r.size).use { out->
                        f.inputStream().use { input->GalleryUpdatePolicy.copyVerified(input,out,r){!job.isActive} }
                        session.fsync(out)
                    }
                    job.ensureActive()
                    val callback=Intent(app,GalleryInstallReceiver::class.java).setAction(GalleryInstallEvents.ACTION).putExtra("expected",id)
                    val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0)
                    val pending=PendingIntent.getBroadcast(app,id,callback,flags)
                    session.commit(pending.intentSender);committed=true
                }
                // The PackageInstaller has its own verified bytes. Never keep a second 250+ MB copy needlessly.
                f.delete()
                id
            }finally{
                if(!committed){runCatching{installer.abandonSession(id)};f.delete();prefs.edit().remove("id").remove("sha").apply()}
            }
        }
    }
}

internal data class InstallSignal(val id:Int,val confirmation:Intent?,val text:String?)
internal object GalleryInstallEvents {
    const val ACTION="io.personal.gallery.OFFICIAL_UPDATE_RESULT"
    val state=MutableStateFlow<InstallSignal?>(null)
}

/** Explicit, non-exported callback. The receiver never launches an activity from the background. */
class GalleryInstallReceiver:BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!=GalleryInstallEvents.ACTION)return
        val prefs=context.getSharedPreferences("gallery-update-session",Context.MODE_PRIVATE)
        val id=intent.getIntExtra("expected",-1)
        if(id<0 || prefs.getInt("id",-1)!=id || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,id)!=id)return
        val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            val native=if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            GalleryInstallEvents.state.value=InstallSignal(id,native,if(native==null)"Android не открыл подтверждение установки" else null)
        }else{
            val msg=when(status){
                PackageInstaller.STATUS_SUCCESS->"Обновление установлено"
                PackageInstaller.STATUS_FAILURE_ABORTED->"Установка отменена"
                PackageInstaller.STATUS_FAILURE_STORAGE->"Недостаточно места для установки"
                else->"Android не установил обновление (код "+status+")"
            }
            prefs.edit().remove("id").remove("sha").apply();GalleryInstallEvents.state.value=InstallSignal(id,null,msg)
        }
    }
}
private object DiscardBytes:OutputStream() {
    override fun write(b:Int)=Unit
    override fun write(b:ByteArray,off:Int,len:Int)=Unit
}
private val lock=Mutex()
