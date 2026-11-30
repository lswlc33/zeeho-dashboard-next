package io.github.lswlc33.zeehocoui.platform

/** User-initiated system JSON exchange. Implementations never open a picker during construction. */
interface PlatformFileExchange {
    /** Returns UTF-8 JSON, or null only when the user cancels. Other failures are thrown. */
    suspend fun importJson(): String?

    /** Returns true after the system reports export completion, false on user cancellation. */
    suspend fun exportJson(suggestedName: String, json: String): Boolean
}
