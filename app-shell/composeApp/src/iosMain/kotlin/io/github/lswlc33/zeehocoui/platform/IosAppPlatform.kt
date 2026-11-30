@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppPlatform
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5
import platform.CoreCrypto.CC_SHA1
import platform.CoreCrypto.CC_SHA256
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

/** Apple primitives used by the existing signing protocol; never derives identifiers from hardware. */
class IosAppPlatform : AppPlatform {
    override fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

    override fun randomId(): String {
        val bytes = iosSecureRandom(16)
        try {
            bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
            bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
            val hex = bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" +
                hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20)
        } finally { bytes.fill(0) }
    }

    // MD5 / SHA-1 exist ONLY for interoperability with the vendor's current request signature.
    override fun digest(algorithm: String, bytes: ByteArray): ByteArray {
        val name = algorithm.uppercase().replace("-", "")
        val output = ByteArray(when (name) {
            "MD5" -> 16
            "SHA1" -> 20
            "SHA256" -> 32
            else -> throw AppFailure("DIGEST_ALGORITHM")
        })
        // A zero-length array has no addressOf(0); the dummy byte is never included in the hash.
        val input = if (bytes.isEmpty()) byteArrayOf(0) else bytes
        input.usePinned { source -> output.usePinned { target ->
            val result = when (name) {
                "MD5" -> CC_MD5(source.addressOf(0), bytes.size.convert(), target.addressOf(0).reinterpret())
                "SHA1" -> CC_SHA1(source.addressOf(0), bytes.size.convert(), target.addressOf(0).reinterpret())
                else -> CC_SHA256(source.addressOf(0), bytes.size.convert(), target.addressOf(0).reinterpret())
            }
            if (result == null) throw AppFailure("DIGEST_FAILED")
        } }
        return output
    }
}

internal fun iosSecureRandom(size: Int): ByteArray {
    require(size > 0)
    val bytes = ByteArray(size)
    val status = bytes.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) }
    if (status != errSecSuccess) {
        bytes.fill(0)
        throw AppFailure("SECURE_RANDOM")
    }
    return bytes
}
