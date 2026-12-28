package app.snaptok.download

import android.content.Context
import app.snaptok.R
import org.bouncycastle.bcpg.BCPGInputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import org.bouncycastle.util.encoders.Hex
import java.io.IOException

internal class EngineSignature(private val encodedKey: ByteArray, private val fingerprint: String) {
    fun verify(checksums: ByteArray, detachedSignature: ByteArray) {
        val verified = try {
            val key = PGPUtil.getDecoderStream(encodedKey.inputStream()).use {
                PGPPublicKeyRing(it, BcKeyFingerprintCalculator()).publicKey
            }
            BCPGInputStream.wrap(detachedSignature.inputStream()).use { packets ->
                val signature = PGPSignature(packets)
                if (packets.nextPacketTag() != -1 ||
                    !Hex.toHexString(key.fingerprint).equals(fingerprint, ignoreCase = true) ||
                    signature.keyID != key.keyID ||
                    signature.signatureType != PGPSignature.BINARY_DOCUMENT ||
                    signature.hashAlgorithm !in allowedHashes
                ) {
                    false
                } else {
                    signature.init(BcPGPContentVerifierBuilderProvider(), key)
                    signature.update(checksums)
                    signature.verify()
                }
            }
        } catch (error: Exception) {
            throw IOException("Invalid OpenPGP engine signature.", error)
        }
        if (!verified) throw IOException("Invalid OpenPGP engine signature.")
    }

    companion object {
        private val allowedHashes = setOf(HashAlgorithmTags.SHA256, HashAlgorithmTags.SHA384, HashAlgorithmTags.SHA512)

        // The upstream README links this key and documents the detached checksum signature.
        // https://github.com/yt-dlp/yt-dlp/blob/2026.12.12/README.md#release-files
        // https://github.com/yt-dlp/yt-dlp/blob/2026.12.12/public.key
        // A key rotation requires a SnapTok app update. The current or bundled engine remains available.
        private const val UPSTREAM_FINGERPRINT = "AC0CBBE6848D6A873464AF4E57CF65933B5A7581"

        fun upstream(context: Context): EngineSignature {
            val key = context.resources.openRawResource(R.raw.ytdlp_release_key).use { it.readBytes() }
            return EngineSignature(key, UPSTREAM_FINGERPRINT)
        }
    }
}
