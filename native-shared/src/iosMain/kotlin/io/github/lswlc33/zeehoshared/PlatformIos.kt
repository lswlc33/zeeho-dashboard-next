@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehoshared

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.kCCAlgorithmAES128
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.Foundation.NSDate
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.timeIntervalSince1970
import platform.posix.size_tVar

internal actual fun platformNowMillis(): Long =
    (NSDate().timeIntervalSince1970 * 1000).toLong()
internal actual class StateLock {
    private val lock = NSRecursiveLock()
    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try { block() } finally { lock.unlock() }
    }
}
internal actual fun platformSha256(bytes: ByteArray): ByteArray {
    val digest = ByteArray(32)
    val input = if (bytes.isEmpty()) byteArrayOf(0) else bytes
    input.usePinned { source ->
        digest.usePinned { target -> CC_SHA256(source.addressOf(0), bytes.size.convert(), target.addressOf(0).reinterpret()) }
    }
    return digest
}
internal actual fun platformDecryptChallenge(encrypted: ByteArray, key: ByteArray): ByteArray = memScoped {
    // Check before addressOf(0); valid PKCS7 ciphertext contains at least one AES block.
    require(key.size == 16 || key.size == 24 || key.size == 32) { "challenge_decryption" }
    require(encrypted.isNotEmpty() && encrypted.size % 16 == 0) { "challenge_decryption" }
    // Decryption cannot produce more bytes than the ciphertext, including a full padding block.
    val output = ByteArray(encrypted.size)
    val dataOutMoved = alloc<size_tVar>()
    dataOutMoved.value = 0uL
    try {
        val status = key.usePinned { keyPtr ->
            encrypted.usePinned { source ->
                output.usePinned { target ->
                    CCCrypt(
                        kCCDecrypt, kCCAlgorithmAES128, kCCOptionECBMode or kCCOptionPKCS7Padding,
                        keyPtr.addressOf(0), key.size.convert(), null,
                        source.addressOf(0), encrypted.size.convert(), target.addressOf(0), output.size.convert(),
                        dataOutMoved.ptr
                    )
                }
            }
        }
        require(status == kCCSuccess) { "challenge_decryption" }
        val length = dataOutMoved.value
        require(length <= output.size.toULong()) { "challenge_decryption" }
        // CCCrypt already removed PKCS7 padding. Only its reported bytes are plaintext.
        output.copyOf(length.toInt())
    } finally { output.fill(0) }
}

internal actual fun platformHttpClient(): HttpClient = HttpClient(Darwin) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout)
    engine {
        // Ktor 3.6.1 的 KtorNSURLSessionDelegate 明确 completionHandler(null) 禁止 NSURLSession 自带 redirect；
        // 上面的 followRedirects = false 同时关闭 Ktor 层。没有 Retry / ContentNegotiation 插件。
        //
        // 这里只做 session 级配置；不再用 configureRequest 设置 Accept-Encoding / cachePolicy：
        // 该 lambda 的 receiver 是平台类型 NSMutableURLRequest，但 setValue:forHTTPHeaderField: 与
        // Kotlin 的 KMutableProperty.setValue 扩展重载同名，cachePolicy 又是只读属性，写不出可编译的调用。
        // 请求级 Cache-Control 由调用方在 headers 里显式给出（TxnPolicy 白名单允许 content-type/accept）。
        configureSession {
            HTTPShouldSetCookies = false
            HTTPCookieStorage = null
            URLCache = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
        }
    }
}
