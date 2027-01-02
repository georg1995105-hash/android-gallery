package io.personal.gallery.data.update

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.GalleryUpdatePolicy
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only. No network, installer session, personal APK or signing key. */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class GalleryArchiveIdentityTest {
    @Test fun onlyAndroid13NeedsTheAdditionalCollectionFlag() {
        val modern = PackageManager.GET_SIGNING_CERTIFICATES
        assertEquals(modern or PackageManager.GET_SIGNATURES, galleryArchiveFlags(33))
        for (api in listOf(30, 32, 34, 35, 36)) assertEquals(modern, galleryArchiveFlags(api))
    }

    @Test fun installedQaApkMatchesItsCurrentSignersAndRejectsOtherIdentities() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        val updater = GalleryUpdater(context)
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = checkNotNull(info.signingInfo?.apkContentsSigners)
        assertTrue(signers.isNotEmpty())
        val installed = updater.identity(info)
        val apk = File(context.applicationInfo.sourceDir)
        val archive = updater.archiveIdentity(apk)
        assertEquals(context.packageName, archive.pkg)
        assertEquals(info.longVersionCode, archive.code)
        assertEquals(info.versionName, archive.name)
        assertEquals(signers.map { signer ->
            GalleryUpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()))
        }.toSet(), archive.signers)
        assertEquals(installed, archive)

        // Simulate only the previous version number, keeping the real archive and signer set.
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val block = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                digest.update(block, 0, n)
            }
        }
        val release = GalleryUpdatePolicy.Release(archive.code, archive.name,
            "https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v${archive.name}/gallery-stable.apk",
            apk.length(), GalleryUpdatePolicy.hex(digest.digest()))
        val previous = installed.copy(code = installed.code - 1)
        GalleryUpdatePolicy.verifyIdentity(release, previous, archive)

        val platform = pm.getPackageInfo("android", PackageManager.GET_SIGNING_CERTIFICATES)
        val unrelated = updater.identity(platform).signers
        assertNotEquals(installed.signers, unrelated)
        for (candidate in listOf(archive.copy(signers = unrelated), archive.copy(signers = emptySet()),
            archive.copy(pkg = "other"), archive.copy(name = "0.0"), archive.copy(code = archive.code + 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                GalleryUpdatePolicy.verifyIdentity(release, previous, candidate)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            GalleryUpdatePolicy.verifyIdentity(release, installed, archive)
        }
        // Even a matching legacy value is insufficient without SigningInfo.
        val legacy = PackageInfo().apply { signatures = arrayOf(signers.first()) }
        assertThrows(IOException::class.java) { updater.identity(legacy) }
    }
}
