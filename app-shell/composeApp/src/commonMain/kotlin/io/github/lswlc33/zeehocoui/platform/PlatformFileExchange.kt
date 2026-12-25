package io.github.lswlc33.zeehocoui.platform

/** User-initiated system JSON exchange. Implementations never open a picker during construction. */
interface PlatformFileExchange {
    var firmwareSources: String
        get() = ""
        set(value) { error("Unavailable") }
    suspend fun cachedFirmware(name: String, sha256: String): FirmwareFile? = null
    suspend fun saveFirmware(
        name: String, sha256: String, download: suspend ((ByteArray, Int) -> Unit) -> Unit, ready: (FirmwareFile) -> Unit,
    ): Unit = error("Unavailable")
    /** Returns UTF-8 JSON, or null only when the user cancels. Other failures are thrown. */
    suspend fun importJson(): String?

    /** Returns true after the system reports export completion, false on user cancellation. */
    suspend fun exportJson(suggestedName: String, json: String): Boolean
}
internal val LocalFirmwareFiles = androidx.compose.runtime.staticCompositionLocalOf<PlatformFileExchange?> { null }

/** A verified cache file. Ownership passes to the receiver of the ready callback. */
public class FirmwareFile(public val path: String, public val name: String, public val bytes: Long, public val discard: () -> Unit)
