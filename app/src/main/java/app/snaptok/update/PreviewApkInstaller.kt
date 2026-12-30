package app.snaptok.update

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class PreviewInstallException(message: String, internal val discardApk: Boolean = false) : IOException(message)

/** Verifies an APK in the private update cache and opens Android's interactive installer. */
class PreviewApkInstaller(context: Context) {
    private val app = context.applicationContext
    private val packages = app.packageManager

    fun canInstallPackages(): Boolean = packages.canRequestPackageInstalls()

    fun permissionIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.fromParts("package", app.packageName, null)
    )

    fun verify(apk: File, offeredVersionCode: Long, expectedSha256: String? = null) {
        verifiedApk(apk, offeredVersionCode, expectedSha256)
    }

    fun installIntent(apk: File, offeredVersionCode: Long, expectedSha256: String? = null): Intent {
        if (!canInstallPackages()) {
            throw PreviewInstallException("Allow SnapTok to install updates in Android Settings, then try again.")
        }
        val file = verifiedApk(apk, offeredVersionCode, expectedSha256)
        val uri = try {
            FileProvider.getUriForFile(app, "${app.packageName}.preview-updates", file)
        } catch (_: IllegalArgumentException) {
            throw PreviewInstallException("Android could not open the update file.")
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Pass the APK's temporary read grant only to a system installer.
        val installer = packages.queryIntentActivities(
            intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        ).mapNotNull { it.activityInfo }.firstOrNull { activity ->
            activity.exported && (activity.permission == null ||
                app.checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED)
        }
            ?: throw PreviewInstallException("Android's package installer is unavailable on this device.")
        return intent.setComponent(ComponentName(installer.packageName, installer.name))
    }

    @Suppress("DEPRECATION") // The int flags work on every supported Android version.
    private fun verifiedApk(apk: File, offeredVersionCode: Long, expectedSha256: String?): File {
        val unavailable = "The downloaded update is unavailable. Download it again."
        val file = try {
            val directory = File(app.cacheDir.canonicalFile, "app-updates")
            apk.canonicalFile.takeIf { it.parentFile == directory }
        } catch (_: IOException) {
            throw PreviewInstallException(unavailable, discardApk = true)
        }
        if (file == null || !file.isFile || file.extension != "apk") {
            throw PreviewInstallException(unavailable, discardApk = true)
        }
        if (expectedSha256 != null) {
            verifySha256(file, expectedSha256)
        }
        val installed = try {
            packages.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            throw PreviewInstallException("Android could not verify the installed SnapTok version.")
        }
        // Older Android implementations require GET_SIGNATURES to collect archive certificates.
        val archiveFlags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val candidate = packages.getPackageArchiveInfo(file.path, archiveFlags)
            ?: throw PreviewInstallException("Android could not read the downloaded update.", discardApk = true)
        if (candidate.packageName != installed.packageName) {
            throw PreviewInstallException("The downloaded update is for a different app.", discardApk = true)
        }
        if (candidate.longVersionCode != offeredVersionCode || candidate.longVersionCode <= installed.longVersionCode) {
            throw PreviewInstallException("The downloaded update does not match the offered newer version.", discardApk = true)
        }
        if ((candidate.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT) {
            throw PreviewInstallException("This update does not support your Android version.", discardApk = true)
        }
        val installedInfo = installed.signingInfo
        val candidateInfo = candidate.signingInfo
        val installedSigners = installedInfo?.apkContentsSigners.orEmpty().toSet()
        val candidateSigners = candidateInfo?.apkContentsSigners.orEmpty().toSet()
        val exactMatch = installedSigners.isNotEmpty() && installedSigners == candidateSigners
        // Allow valid APK Signature Scheme v3 single-signer key rotation when candidate lineage proves continuity.
        val validRotation = !exactMatch &&
            installedSigners.size == 1 &&
            candidateSigners.size == 1 &&
            candidateInfo?.hasMultipleSigners() == false &&
            candidateInfo.hasPastSigningCertificates() &&
            installedSigners.single() in candidateInfo.signingCertificateHistory.orEmpty()
        if (!exactMatch && !validRotation) {
            throw PreviewInstallException("The update could not be verified against SnapTok's installed signing certificate.", discardApk = true)
        }
        return file
    }

    private fun verifySha256(file: File, expectedHex: String) {
        if (!SHA256_REGEX.matches(expectedHex)) {
            throw PreviewInstallException("The downloaded update failed its integrity check. Download it again.", discardApk = true)
        }
        val actual = try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest()
        } catch (_: IOException) {
            throw PreviewInstallException("The downloaded update is unavailable. Download it again.", discardApk = true)
        }
        val expected = expectedHex.lowercase().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(actual, expected)) {
            throw PreviewInstallException("The downloaded update failed its integrity check. Download it again.", discardApk = true)
        }
    }

    private companion object {
        val SHA256_REGEX = Regex("[A-Fa-f0-9]{64}")
    }
}
