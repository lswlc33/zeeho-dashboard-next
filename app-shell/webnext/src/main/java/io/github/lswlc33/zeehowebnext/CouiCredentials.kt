package io.github.lswlc33.zeehowebnext

import android.net.Uri
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

/** Pure Kotlin signing; constants and the validated car cipher stay in the copied ApiClient. */
internal object CouiCredentials {
    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private val random = SecureRandom()
    data class Signed(val param: String, val sign: String)

    fun query(values: Map<String, String>): String = values.entries.asSequence()
        .filter { it.value.isNotEmpty() }.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }

    fun signApp(params: Map<String, String>, body: String?): Signed {
        val ts = System.currentTimeMillis()
        val nonce = buildString(16) { repeat(16) { append(CHARS[random.nextInt(CHARS.length)]) } }
        val param = "appId=${ApiClient.APP_ID}&nonce=$ts$nonce&timestamp=$ts"
        return Signed(param, digest("MD5", digest("SHA-1", query(params) + body.orEmpty() + param + ApiClient.APP_SECRET)))
    }

    /** Two H5 families: signin uses H5 credentials; vehicle queries use app credentials. */
    fun signH5(params: Map<String, String>, body: String?, signin: Boolean): Signed {
        val ts = System.currentTimeMillis()
        val appId = if (signin) ApiClient.H5_APP_ID else ApiClient.APP_ID
        val secret = if (signin) ApiClient.H5_SECRET else ApiClient.APP_SECRET
        val param = "appId=$appId&nonce=${UUID.randomUUID()}&timestamp=$ts"
        val payload = query(params) + if (signin) body.orEmpty() else ""
        return Signed(param, digest("MD5", digest("SHA-1", payload + param + secret)))
    }

    fun unlockSecret(vin: String, flag: Int): String {
        require(vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) && flag in 0..1)
        return ApiClient.unlockSecret(vin, flag)
    }

    /** Prefix first; never select a refresh token or a nonce from an ambiguous paste. */
    fun extractToken(input: String): String? {
        if (input.length > 1_048_576) return null
        val raw = input.trim()
        if (raw.isEmpty()) return null
        fun candidate(value: String): String? = cleanToken(Uri.decode(value)).trim('"', '\'', '`', ',', ';', '<', '>', ')', ']')
            .takeIf(::validToken)
        fun pick(pattern: String): String? {
            val candidates = Regex(pattern, RegexOption.IGNORE_CASE).findAll(raw)
                .mapNotNull { candidate(it.groupValues[1]) }.distinct().toList()
            return candidates.singleOrNull()
        }
        val sep = "[\"'`]?\\s*[:=]\\s*[\"'`]?\\s*"
        val atom = "([^\\s\"'`&,;}\\]>#]+)"
        for (pattern in listOf("access[_-]?token$sep$atom", "(?:^|[^A-Za-z0-9_])token$sep$atom",
            "authorization$sep(?:bearer\\s+)?[\"'`]?\\s*$atom", "\\bbearer\\s+$atom")) {
            if (Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(raw)) return pick(pattern)
        }
        val whole = cleanToken(raw)
        if (validToken(whole) && !whole.any { it in "=:&,;{}\"'`" }) return whole
        val uuids = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
            .findAll(raw).map { it.value }.distinct().toList()
        if (uuids.size == 1 && !Regex("(?:refresh[_-]?token|nonce)$sep${Regex.escape(uuids[0])}", RegexOption.IGNORE_CASE).containsMatchIn(raw)) return uuids[0]
        return null
    }

    fun cleanToken(token: String): String = token.trim().replace(Regex("^bearer\\s+", RegexOption.IGNORE_CASE), "").trim()
    fun validToken(token: String): Boolean = token.length in 12..8192 && Regex("[A-Za-z0-9._~+/=-]+").matches(token)
    fun normalizeUid(value: Any?): String? = when (value) {
        is String -> value
        is Number -> value.toString()
        else -> null
    }?.takeIf { it.isNotBlank() && it.length <= 128 && it.none { c -> c.code < 32 || c.code == 127 } }

    private fun digest(algorithm: String, value: String): String = MessageDigest.getInstance(algorithm)
        .digest(value.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
}
