package io.personal.gallery.core

import io.personal.gallery.core.GalleryUpdatePolicy as P
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GalleryUpdatePolicyTest {
    private val payload="synthetic test APK bytes".toByteArray()
    private val sha=P.hex(MessageDigest.getInstance("SHA-256").digest(payload))
    private val url="https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v0.1.35/gallery-stable.apk"
    private val r=P.Release(1000035,"0.1.35",url,payload.size.toLong(),sha)
    private val old=P.Identity("io.personal.gallery",1000031,"0.1.31",setOf("trusted"))
    private val next=old.copy(code=1000035,name="0.1.35")
    @Test fun exactVerifiedDataAndIdentityAreAccepted() {
        val out=ByteArrayOutputStream()
        P.copyVerified(ByteArrayInputStream(payload),out,r)
        assertArrayEquals(payload,out.toByteArray()); P.verifyIdentity(r,old,next)
    }
    @Test fun badHashTruncatedOverlongAndCancelledTransfersCannotInstall() {
        assertThrows(IllegalArgumentException::class.java){P.copyVerified(payload.inputStream(),ByteArrayOutputStream(),r.copy(sha="0".repeat(64)))}
        assertThrows(EOFException::class.java){P.copyVerified(payload.copyOf(3).inputStream(),ByteArrayOutputStream(),r)}
        assertThrows(IllegalArgumentException::class.java){P.copyVerified((payload+1.toByte()).inputStream(),ByteArrayOutputStream(),r)}
        assertThrows(CancellationException::class.java){P.copyVerified(payload.inputStream(),ByteArrayOutputStream(),r){true}}
    }
    @Test fun tamperedMetadataWrongSignerDifferentPackageAndDowngradeAreRejected() {
        for (invalid in listOf(next.copy(pkg="wrong"),next.copy(signers=setOf("other")),next.copy(signers=emptySet()),next.copy(code=42),next.copy(name="0.2.0"))) {
            assertThrows(IllegalArgumentException::class.java){P.verifyIdentity(r,old,invalid)}
        }
        assertThrows(IllegalArgumentException::class.java){P.verifyIdentity(r,next,next)}
        assertThrows(IllegalArgumentException::class.java){P.validate(r.copy(url="https://example.org/gallery.apk"))}
        assertTrue(P.validate(r.copy(size=2_000_000_000L)).size==2_000_000_000L)
        assertThrows(IllegalArgumentException::class.java){P.validate(r.copy(size=2_000_000_001L))}
        assertTrue(P.canStage(2_000_000_000L+64L*1024*1024,2_000_000_000L))
        assertFalse(P.canStage(2_000_000_000L+64L*1024*1024-1,2_000_000_000L))
    }
    @Test fun networkEnforcesOfficialRepoAndRejectsCredentialOrCrossRepositoryRedirects() {
        val feed=URI(P.FEED)
        val cdn=URI("https://release-assets.githubusercontent.com/github-production-release-asset/1433410701/asset-id?sig=example")
        assertTrue(P.allowUrl(feed,feed,false));assertTrue(P.allowUrl(URI(url),URI(url),false))
        assertTrue(P.allowUrl(URI(url.replace("gallery-stable.apk","ota.json")),feed,true))
        assertTrue(P.allowUrl(cdn,feed,true));assertFalse(P.allowUrl(cdn,feed,false))
        for (u in listOf("http://github.com", "https://github.com.evil.example/a",url.replace("android-gallery","other"),
            url.replace("https://","https://user@"),url+"#other",cdn.toString().replace("1433410701","999"),
            cdn.toString().replace(".com/",".com:444/"),
            cdn.toString().replace("asset-id","../asset-id"))) assertFalse(P.allowUrl(URI(u),feed,true))
    }
}
