package io.github.lswlc33.zeehocoui.platform

import kotlin.math.min

/**
 * Pure decoder for the vehicle pairing text carried in `vehicle_home.wifiAddress`.
 *
 * The same key=value text the instrument shows as a QR code: `v`, `action`/`mode`,
 * `modelid`, `ssid`, `pwd`, `mac`, `sn`. Android re-validates it in `CastProfile`
 * before any Wi-Fi Direct work; this copy exists so the shared host can show the
 * network name and hand iOS the hotspot credentials without a platform round trip.
 * The values are one-time credentials: they must never reach a log or a report.
 */
public data class CastPairing(
    val modelId: String,
    val ssid: String,
    val password: String,
    val p2pMac: String,
    val serial: String,
) {
    public val valid: Boolean get() = ssid.isNotEmpty() && password.length in PASSWORD_MIN..PASSWORD_MAX

    /** Default Wi-Fi channel; the pairing text does not carry one. */
    public val channel: Int get() = DEFAULT_CHANNEL

    public companion object {
        public const val SUPPORTED_VERSION: Int = 1
        public const val SUPPORTED_MODE: String = "9"
        public const val QR_MAX_CHARS: Int = 4096
        public const val SSID_MAX_CHARS: Int = 32
        public const val PASSWORD_MIN: Int = 8
        public const val PASSWORD_MAX: Int = 63
        public const val SERIAL_MAX_CHARS: Int = 128
        private const val DEFAULT_CHANNEL = 36
        private val modelIdPattern = Regex("[A-Za-z0-9_.-]{1,64}")
        private val p2pMacPattern = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")

        /** Returns null when the text is blank or not a complete, well-formed pairing payload. */
        public fun parse(raw: String?): CastPairing? = parse(raw, requireMac = true)

        // A wallpaper session may verify a manually joined SSID without a Wi-Fi Direct MAC.
        internal fun parseForWallpaper(raw: String?): CastPairing? = parse(raw, requireMac = false)

        private fun parse(raw: String?, requireMac: Boolean): CastPairing? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty() || text.length > QR_MAX_CHARS) return null
            val map = splitQuery(text)
            val versionRaw = pick(map, "v", "version", "ver")
            val modeRaw = pick(map, "action", "mode")
            val modelId = pick(map, "modelid", "model_id", "modelId", "channel")
            val ssid = pick(map, "ssid")
            val password = pick(map, "pwd", "password")
            val macRaw = pick(map, "mac", "p2pmac", "p2p_mac")
            val serial = pick(map, "sn", "serial")
            if (versionRaw.isNotEmpty() && parseIntPrefix(versionRaw) != SUPPORTED_VERSION) return null
            if (modeRaw != SUPPORTED_MODE) return null
            if (modelId.isEmpty() || ssid.isEmpty() || password.isEmpty() || (requireMac && macRaw.isEmpty())) return null
            if (!modelIdPattern.matches(modelId)) return null
            if (ssid.length > SSID_MAX_CHARS || '\u0000' in ssid) return null
            if (password.length !in PASSWORD_MIN..PASSWORD_MAX) return null
            val p2pMac = macRaw.replace('-', ':').uppercase()
            if (p2pMac.isNotEmpty() && !p2pMacPattern.matches(p2pMac)) return null
            if (serial.length > SERIAL_MAX_CHARS) return null
            return CastPairing(modelId, ssid, password, p2pMac, serial)
        }

        /** Lenient view for display only: the network name even when the rest is incomplete. */
        public fun ssidOf(raw: String?): String = splitQuery(raw?.trim().orEmpty())["ssid"].orEmpty().take(SSID_MAX_CHARS)

        /** `********ab` style mask; the password itself never leaves the platform layer. */
        public fun mask(value: String, keep: Int = 0): String {
            if (value.isEmpty()) return ""
            val kept = min(keep, value.length)
            return "*".repeat(value.length - kept) + value.takeLast(kept)
        }

        private fun splitQuery(text: String): Map<String, String> {
            val query = text.substringAfter('?', text)
            val map = LinkedHashMap<String, String>()
            for (segment in query.split('&', ';', '\n')) {
                val eq = segment.indexOf('=')
                if (eq <= 0) continue
                val key = decodeUrl(segment.substring(0, eq)).trim().lowercase()
                val value = decodeUrl(segment.substring(eq + 1)).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) map[key] = value
            }
            return map
        }

        private fun decodeUrl(text: String): String {
            val plus = text.replace('+', ' ')
            return buildString(plus.length) {
                var index = 0
                while (index < plus.length) {
                    val c = plus[index]
                    // A well-formed %XX escape; anything else is kept as-is so the field
                    // validation above, not the decoder, reports a malformed payload.
                    if (c == '%' && index + 2 < plus.length) {
                        val hex = plus.substring(index + 1, index + 3).toIntOrNull(16)
                        if (hex != null) { append(hex.toChar()); index += 3; continue }
                    }
                    append(c); index++
                }
            }
        }

        private fun pick(map: Map<String, String>, vararg keys: String): String =
            keys.firstNotNullOfOrNull { key -> map[key]?.takeIf { it.isNotEmpty() } }.orEmpty()

        /** Mirrors `Number.parseInt`: leading integer part only, or null when there is none. */
        private fun parseIntPrefix(text: String): Int? {
            val trimmed = text.trim()
            val digits = trimmed.dropWhile { it == '+' || it == '-' }.takeWhile { it.isDigit() }
            if (digits.isEmpty()) return null
            val negative = trimmed.startsWith("-")
            val value = digits.toIntOrNull() ?: return null
            return if (negative) -value else value
        }
    }
}
