package io.github.lswlc33.zeehocoui.profile

/** Display-only vehicle properties. Absent facts stay empty and render as unavailable. */
public data class ProfileVehicleModel(
    val name: String = "",
    val model: String = "",
    val vin: String = "",
    val cloudBoxVersion: String = "",
    val activationDate: String = "",
) {
    override fun toString(): String = "ProfileVehicleModel(redacted)"
}

public enum class ProfileBackgroundIndicator { UNKNOWN, OFF, STOPPED, RUNNING, PERIODIC, NEEDS_SETUP, ENABLED, BLOCKED }

/** Platform facts are injected; an unsupported or unread platform does not imply enabled. */
public data class ProfileBackgroundModel(
    val guard: ProfileBackgroundIndicator = ProfileBackgroundIndicator.UNKNOWN,
    val rootEnhanced: Boolean = false,
    val optimized: Int = 0,
    val protectionTotal: Int = 0,
    val protectionUnknown: Int = 0,
    val tasks: ProfileBackgroundIndicator = ProfileBackgroundIndicator.UNKNOWN,
    val signTimes: List<String> = emptyList(),
    val taskTimes: List<String> = emptyList(),
    val presetTimes: List<String> = emptyList(),
    val randomRangeMinutes: Int? = null,
    val notifications: ProfileBackgroundIndicator = ProfileBackgroundIndicator.UNKNOWN,
    val notificationEnabled: Int = 0,
    val notificationTotal: Int = 0,
    val notificationUnknown: Int = 0,
)

/** The host owns update queries, source persistence and downloads; the UI never invents a result. */
public enum class ProfileUpdatePhase { IDLE, CHECKING, LATEST, AVAILABLE, FAILED, DOWNLOADING }

/** Keep the original Android source order and stable ids, independently of translated labels. */
public enum class ProfileUpdateSource(val id: String) {
    CLOUDFLARE("cf"), GITHUB_FILE("raw"), GITHUB_PAGE("origin"),
    GHFAST("ghfast"), GHPROXY("ghproxy"), JSDELIVR("jsdelivr"),
}

public data class ProfileUpdateModel(
    val currentVersion: String = "",
    val source: ProfileUpdateSource? = null,
    val phase: ProfileUpdatePhase = ProfileUpdatePhase.IDLE,
    val availableVersion: String = "",
    val error: String = "",
    val releaseNotes: String? = null,
    val downloadProgress: Float? = null,
    val ciChannel: Boolean = false,
    /** Host-managed 正式通道：更新源是产物仓库清单，而不是 GitHub Releases。 */
    val stableChannel: Boolean = false,
    val releasePage: String = "",
    val canDownload: Boolean = false,
) {
    val busy: Boolean get() = phase == ProfileUpdatePhase.CHECKING || phase == ProfileUpdatePhase.DOWNLOADING
    val progressFraction: Float? get() = downloadProgress?.takeIf { it.isFinite() && it >= 0f }?.coerceIn(0f, 1f)
    override fun toString(): String = "ProfileUpdateModel(phase=$phase,redacted)"
}

/** Missing callbacks keep the original controls visible and display an explicit unavailable message. */
public class ProfileUpdateActions(
    val check: (() -> Unit)? = null,
    val selectSource: ((ProfileUpdateSource) -> Unit)? = null,
    val download: (() -> Unit)? = null,
    val cancel: (() -> Unit)? = null,
)
