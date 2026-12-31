package io.github.lswlc33.zeehocoui.data

/** Fixed application protocol credentials supplied by generated build input, never user settings.
 * No empty defaults: missing production input must fail at build/bootstrap, not silently disable APIs. */
public class AppProtocolCredentials(
    internal val appId: String, internal val appSecret: String,
    internal val h5AppId: String, internal val h5Secret: String,
) {
    init {
        if (listOf(appId, appSecret, h5AppId, h5Secret).any { s ->
            s.isBlank() || s.length > 8192 || s.any { it.code < 32 || it.code == 127 }
        }) fail("PROTOCOL_CONFIGURATION")
    }
    override fun toString(): String = "AppProtocolCredentials(redacted)"
}

public object AppCredentials {
    public fun cleanToken(value: String): String = value.trim().replace(Regex("^bearer\\s+", RegexOption.IGNORE_CASE), "").trim()
    public fun validToken(value: String): Boolean = value.length in 12..8192 && Regex("[A-Za-z0-9._~+/=-]+").matches(value)
    public fun validUid(value: String): Boolean = value.isNotBlank() && value.length <= 128 && value.none { it.code < 32 || it.code == 127 }

    /** Prefix priority mirrors Android; ambiguous access tokens never fall through to a refresh token. */
    public fun extractToken(input: String): String? {
        if (input.length > 1_048_576) return null
        val raw = input.trim()
        if (raw.isEmpty()) return null
        val sep = "[\"'\u0060]?\\s*[:=]\\s*[\"'\u0060]?\\s*"
        val atom = "([^\\s\"'\u0060&,;}\\]>#]+)"
        val patterns = listOf("access[_-]?token$sep$atom", "(?:^|[^A-Za-z0-9_])token$sep$atom",
            "authorization$sep(?:bearer\\s+)?[\"'\u0060]?\\s*$atom", "\\bbearer\\s+$atom")
        for (pattern in patterns) {
            val regex = Regex(pattern, RegexOption.IGNORE_CASE)
            if (regex.containsMatchIn(raw)) return regex.findAll(raw).mapNotNull {
                decodePercent(it.groupValues[1])?.let(::cleanToken)?.trim('"', '\'', '\u0060', ',', ';', '<', '>', ')', ']')?.takeIf(::validToken)
            }.distinct().toList().singleOrNull()
        }
        val whole = cleanToken(raw)
        if (validToken(whole) && whole.none { it in "=:&,;{}\"'\u0060" }) return whole
        val uuids = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
            .findAll(raw).map { it.value }.distinct().toList()
        return uuids.singleOrNull()?.takeUnless {
            Regex("(?:refresh[_-]?token|nonce)$sep" + Regex.escape(it), RegexOption.IGNORE_CASE).containsMatchIn(raw)
        }
    }

    private fun decodePercent(value: String): String? { return try {
        val out = StringBuilder(); var i = 0
        while (i < value.length) {
            if (value[i] == '%') {
                if (i + 2 >= value.length) return null
                out.append((value.substring(i + 1, i + 3).toIntOrNull(16) ?: return null).toChar()); i += 3
            } else out.append(value[i++])
        }
        out.toString()
    } catch (_: Exception) { null } }
}

public data class AppSignature(val param: String, val sign: String) {
    override fun toString(): String = "AppSignature(redacted)"
}

public class AppRequestSigner(private val platform: AppPlatform, private val credentials: AppProtocolCredentials) {
    public fun query(values: Map<String, String>): String = values.entries.filter { it.value.isNotEmpty() }
        .sortedBy { it.key }.joinToString("&") { it.key + "=" + it.value }

    public fun sign(params: Map<String, String>, body: String?, h5: Boolean = false, signin: Boolean = false): AppSignature {
        val ts = platform.nowMillis()
        val random = platform.randomId()
        val nonce = if (h5) random else {
            val suffix = random.filter { it.isLetterOrDigit() && it.code < 128 }.take(16)
            if (suffix.length != 16) fail("RANDOM_ID")
            ts.toString() + suffix
        }
        val id = if (h5 && signin) credentials.h5AppId else credentials.appId
        val secret = if (h5 && signin) credentials.h5Secret else credentials.appSecret
        val param = "appId=$id&nonce=$nonce&timestamp=$ts"
        val payload = query(params) + (if (!h5 || signin) body.orEmpty() else "") + param + secret
        fun digest(algorithm: String, text: String): String = platform.digest(algorithm, text.encodeToByteArray())
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return AppSignature(param, digest("MD5", digest("SHA-1", payload)))
    }
}
