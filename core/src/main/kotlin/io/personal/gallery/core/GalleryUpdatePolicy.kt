package io.personal.gallery.core

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException

object GalleryUpdatePolicy {
    const val FEED = "https://github.com/georg1995105-hash/android-gallery/releases/latest/download/ota.json"
    private const val PREFIX = "/georg1995105-hash/android-gallery/releases/"
    const val MAX_SIZE = 2_000_000_000L
        fun canStage(free: Long, size: Long): Boolean = size in 1..MAX_SIZE && free >= size + 64L * 1024 * 1024
    private val version = Regex("""[0-9]+(?:\.[0-9]+){1,3}""")
    private val digest = Regex("[0-9a-f]{64}")
    data class Release(val code: Long, val name: String, val url: String, val size: Long, val sha: String)
    data class Identity(val pkg: String, val code: Long, val name: String, val signers: Set<String>)

    fun validate(r: Release): Release {
        require(r.code > 0 && version.matches(r.name)) { "Некорректная версия обновления" }
        require(r.size in 1..MAX_SIZE && digest.matches(r.sha)) { "Некорректная контрольная сумма или размер" }
        require(r.url == "https://github.com${PREFIX}download/personal-v${r.name}/gallery-stable.apk") { "Неофициальный адрес APK" }
        return r
    }

    /** Only the initial repository URL may be supplied by the feed. A CDN URL is accepted only as a server redirect. */
    fun allowUrl(uri: URI, initial: URI, redirected: Boolean): Boolean {
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in setOf(-1,443)) return false
        if (!redirected) return uri == initial && (uri.toString() == FEED ||
            (uri.host == "github.com" && uri.rawQuery == null && uri.rawPath.matches(Regex("""/georg1995105-hash/android-gallery/releases/download/personal-v[0-9]+(?:\.[0-9]+){1,3}/gallery-stable\.apk"""))))
        if (uri.host == "github.com") {
            if (uri.rawQuery != null) return false
            if (initial.toString() != FEED) return uri == initial
            return uri == initial || uri.rawPath.matches(Regex("""/georg1995105-hash/android-gallery/releases/download/personal-v[0-9]+(?:\.[0-9]+){1,3}/ota\.json"""))
        }
        // GitHub signs expiring query parameters for its release-asset CDN; never log/accept these from the metadata.
        return uri.host in setOf("release-assets.githubusercontent.com","objects.githubusercontent.com") &&
            uri.rawPath.matches(Regex("""/github-production-release-asset/1433410701/[A-Za-z0-9._-]+"""))
    }

    fun verifyIdentity(r: Release, current: Identity, archive: Identity) {
        validate(r)
        require(archive.pkg == current.pkg && archive.code == r.code && archive.name == r.name && archive.code > current.code) {
            "APK не для этой Галереи или не новее установленного"
        }
        require(current.signers.isNotEmpty() && current.signers == archive.signers) { "Подпись APK не совпадает с установленной Галереей" }
    }

    fun copyVerified(input: InputStream, output: OutputStream, r: Release, cancelled: () -> Boolean = { false }) {
        validate(r)
        val hash = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            if (cancelled()) throw CancellationException("Отменено")
            val n = input.read(b)
            if (n < 0) break
            if (n == 0) continue
            copied += n
            require(copied <= r.size) { "APK больше указанного в обновлении" }
            output.write(b,0,n); hash.update(b,0,n)
        }
        if (copied != r.size) throw EOFException("Загрузка APK прервалась")
        require(hex(hash.digest()) == r.sha) { "Контрольная сумма APK не совпала" }
    }
    fun hex(value: ByteArray): String = value.joinToString("") { "%02x".format(it.toInt() and 255) }
}
