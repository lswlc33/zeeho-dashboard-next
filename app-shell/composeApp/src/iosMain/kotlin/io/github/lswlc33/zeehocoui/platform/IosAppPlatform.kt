@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppPlatform
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CC_MD5
import platform.CoreCrypto.CC_SHA1
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.kCCAlgorithmAES128
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import platform.posix.size_tVar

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

    override fun encryptUnlockSecret(vin: String, lockFlag: Int): String = memScoped {
        require(vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { "UNLOCK_VIN" }
        require(lockFlag in 0..1) { "UNLOCK_FLAG" }
        val plaintext = io.github.lswlc33.zeehocoui.data.appUnlockPlaintext(vin, lockFlag).encodeToByteArray()
        val key = "9dbc2cbf2ec327699301b495010316ec".encodeToByteArray()
        val output = ByteArray(plaintext.size + 16)
        val moved = alloc<size_tVar>()
        moved.value = 0uL
        try {
            val status = key.usePinned { keyPtr -> plaintext.usePinned { source -> output.usePinned { target ->
                CCCrypt(kCCEncrypt, kCCAlgorithmAES128, kCCOptionECBMode or kCCOptionPKCS7Padding,
                    keyPtr.addressOf(0), key.size.convert(), null, source.addressOf(0), plaintext.size.convert(),
                    target.addressOf(0), output.size.convert(), moved.ptr)
            } } }
            if (status != kCCSuccess || moved.value == 0uL || moved.value > output.size.toULong()) {
                throw AppFailure("UNLOCK_CRYPTO")
            }
            iosBase64(output.copyOf(moved.value.toInt()))
        } finally {
            plaintext.fill(0); key.fill(0); output.fill(0)
        }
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

private const val IOS_BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

private fun iosBase64(bytes: ByteArray): String {
    val out = StringBuilder(((bytes.size + 2) / 3) * 4)
    var index = 0
    while (index < bytes.size) {
        val first = bytes[index++].toInt() and 0xff
        val hasSecond = index < bytes.size
        val second = if (hasSecond) bytes[index++].toInt() and 0xff else 0
        val hasThird = index < bytes.size
        val third = if (hasThird) bytes[index++].toInt() and 0xff else 0
        out.append(IOS_BASE64_ALPHABET[first ushr 2])
        out.append(IOS_BASE64_ALPHABET[((first and 3) shl 4) or (second ushr 4)])
        out.append(if (hasSecond) IOS_BASE64_ALPHABET[((second and 15) shl 2) or (third ushr 6)] else '=')
        out.append(if (hasThird) IOS_BASE64_ALPHABET[third and 63] else '=')
    }
    return out.toString()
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
