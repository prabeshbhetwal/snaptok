package app.snaptok.update

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPackageManager
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviewApkInstallerTest {
    private val firstSigner = Signature(byteArrayOf(1, 2, 3))
    private val secondSigner = Signature(byteArrayOf(4, 5, 6))
    private lateinit var app: Application
    private lateinit var packages: ShadowPackageManager
    private lateinit var installer: PreviewApkInstaller
    private lateinit var apk: File

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        packages = shadowOf(app.packageManager)
        packages.getInternalMutablePackageInfo(app.packageName).apply {
            longVersionCode = 16L
            signingInfo = signing(firstSigner, secondSigner)
        }
        installer = PreviewApkInstaller(app)
        apk = File(app.cacheDir, "app-updates/update.apk").canonicalFile.apply {
            parentFile!!.mkdirs()
            writeText("APK fixture")
        }
    }

    @Test fun verifiesOfferedNewerVersionWithSameCurrentSignersInAnyOrder() {
        archive(signers = signing(secondSigner, firstSigner))
        installer.verify(apk, 17L)
    }

    @Test fun rejectsOtherPackagesAndNonMatchingOrNonNewerVersions() {
        archive(name = "example.other")
        assertRejected("different app")
        archive(build = 18L)
        assertRejected("offered newer version")
        archive(build = 16L)
        assertRejected("offered newer version", offeredBuild = 16L)
        archive(build = 15L)
        assertRejected("offered newer version", offeredBuild = 15L)
    }

    @Test fun rejectsUnsignedApksAndPartialOrReplacedSignerSets() {
        archive(signers = null)
        assertRejected("signing certificate")
        archive(signers = signing(firstSigner))
        assertRejected("signing certificate")
        archive(signers = signing(firstSigner, Signature(byteArrayOf(7, 8, 9))))
        assertRejected("signing certificate")
    }

    @Test fun rejectsAnUnsupportedAndroidVersionOrApkOutsideUpdateCache() {
        archive(minSdk = 35)
        assertRejected("Android version")
        val outside = File(app.cacheDir, "outside.apk").apply { writeText("APK fixture") }
        assertThrows(PreviewInstallException::class.java) { installer.verify(outside, 17L) }
    }

    @Test fun permissionOnlyTargetsThisAppsAndroidSettings() {
        val intent = installer.permissionIntent()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${app.packageName}", intent.dataString)
    }

    @Test fun reVerifiesApkSha256DigestWhenProvided() {
        archive()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(apk.readBytes()).joinToString("") { "%02x".format(it) }
        installer.verify(apk, 17L, expectedSha256 = digest)
        assertThrows(PreviewInstallException::class.java) {
            installer.verify(apk, 17L, expectedSha256 = "0".repeat(64))
        }
    }

    private fun assertRejected(detail: String, offeredBuild: Long = 17L) {
        val error = assertThrows(PreviewInstallException::class.java) { installer.verify(apk, offeredBuild) }
        assertTrue(error.message, error.message.orEmpty().contains(detail))
    }

    private fun archive(
        name: String = app.packageName,
        build: Long = 17L,
        minSdk: Int = 29,
        signers: SigningInfo? = signing(firstSigner, secondSigner)
    ) {
        packages.setPackageArchiveInfo(apk.path, PackageInfo().apply {
            packageName = name
            longVersionCode = build
            signingInfo = signers
            applicationInfo = ApplicationInfo().apply { minSdkVersion = minSdk }
        })
    }

    private fun signing(vararg signers: Signature): SigningInfo = SigningInfo().also {
        shadowOf(it).setSignatures(signers)
    }
}
