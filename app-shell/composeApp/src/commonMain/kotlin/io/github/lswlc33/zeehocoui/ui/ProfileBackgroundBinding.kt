package io.github.lswlc33.zeehocoui.profile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Read-only platform summaries, retained only for this account/owner/VIN/epoch frame. */
@Composable
internal fun rememberProfileBackgroundModel(state: AppState): ProfileBackgroundModel {
    val port = LocalSystemHostPort.current
    val identity = SystemHostIdentity.capture(state)
    val focused = LocalWindowInfo.current.isWindowFocused
    val latestState = rememberUpdatedState(state)
    val latestFocus = rememberUpdatedState(focused)
    var reads by remember(port, identity) { mutableStateOf(ProfileBackgroundReads()) }
    LaunchedEffect(port, identity, focused) {
        if (!focused) return@LaunchedEffect
        fun current() = latestFocus.value && identity.matches(latestState.value) &&
            port.repository?.state?.value?.let(identity::matches) != false
        val sections = listOf("background", "automation", "notifications").filter { it in port.capabilities }
        if (sections.isEmpty()) return@LaunchedEffect
        while (isActive && current()) {
            supervisorScope {
                sections.map { section -> launch {
                    try {
                        val reply = port.read(section, identity)
                        ensureActive()
                        if (current()) reads = reads.accept(section, reply)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep this section's last good facts for the same identity. */ }
                } }.joinAll()
            }
            delay(3_000)
        }
    }
    return remember(reads) { profileBackgroundModel(reads) }
}

// Pure readback projection; also exercised by the offline contract.
internal data class ProfileBackgroundReads(
    val background: JsonObject? = null,
    val automation: JsonObject? = null,
    val notifications: JsonObject? = null,
) {
    fun accept(section: String, reply: JsonObject): ProfileBackgroundReads {
        if (reply.isEmpty()) return this
        return when (section) {
            "background" -> copy(background = reply)
            "automation" -> copy(automation = reply)
            "notifications" -> copy(notifications = reply)
            else -> this
        }
    }
}

internal fun profileBackgroundModel(reads: ProfileBackgroundReads): ProfileBackgroundModel {
    val background = reads.background
    val root = background?.get("root") as? JsonObject
    val protections = if (background == null) emptyList() else listOf(
        background.profileFlag("notificationsAllowed"), background.profileFlag("batteryIgnoring"),
        background.profileFlag("exactAlarm"), when (background.profileFlag("overlay")) {
            false -> false
            true -> when {
                background.profileFlag("overlayGranted") == false || background.profileFlag("overlayAttached") == false -> false
                background.profileFlag("overlayGranted") == true && background.profileFlag("overlayAttached") == true -> true
                else -> null
            }
            null -> null
        },
    )
    val guard = when {
        background?.profileFlag("background") == false -> ProfileBackgroundIndicator.OFF
        background?.profileFlag("background") != true -> ProfileBackgroundIndicator.UNKNOWN
        background.profileFlag("running") == true -> ProfileBackgroundIndicator.RUNNING
        background.profileFlag("scheduleReadError") != true && background.profileFlag("scheduled") == true -> ProfileBackgroundIndicator.PERIODIC
        background.profileFlag("running") == false && background.profileFlag("scheduleReadError") != true &&
            background.profileFlag("scheduled") == false -> ProfileBackgroundIndicator.STOPPED
        else -> ProfileBackgroundIndicator.UNKNOWN
    }
    var model = ProfileBackgroundModel(
        guard = guard,
        rootEnhanced = background?.profileFlag("rootReadError") != true && root?.profileFlag("rootGranted") == true &&
            root.profileFlag("running") == true && root.profileFlag("active") == true,
        optimized = protections.count { it == true }, protectionTotal = protections.size,
        protectionUnknown = protections.count { it == null },
    )
    val automation = reads.automation
    if (automation?.profileFlag("enabled") == false) model = model.copy(tasks = ProfileBackgroundIndicator.OFF)
    else if (automation?.profileFlag("enabled") == true) {
        val time = automation.profileText("time").takeIf { Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(it) }
        val array = automation["accounts"] as? JsonArray
        val rows = array?.mapNotNull { it as? JsonObject }
        val validRows = array != null && rows != null && rows.size == array.size && rows.all { row ->
            row.profileFlag("available") != null && row.profileFlag("participating") != null &&
                (row.profileFlag("available") != true || row.profileFlag("participating") != true ||
                    row.profileFlag("sign") != null && row.profileFlag("tasks") != null)
        }
        val random = automation.profileFlag("random")
        val range = (automation["range"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        // The stored random range can be a legacy value (the previous Android build defaulted to
        // 15 minutes), so any positive range keeps the schedule known; only a missing or
        // non-positive range leaves it unknown.
        if (time != null && validRows && random != null && (random == false || (range != null && range > 0))) {
            val active = rows.orEmpty().filter { it.profileFlag("available") == true && it.profileFlag("participating") == true }
            val signs = if (active.any { it.profileFlag("sign") == true }) listOf(time) else emptyList()
            val tasks = if (active.any { it.profileFlag("tasks") == true }) listOf(time) else emptyList()
            val presets = if (rows.orEmpty().any { it.profileFlag("sign") == true || it.profileFlag("tasks") == true }) listOf(time) else emptyList()
            model = model.copy(
                tasks = if (signs.isEmpty() && tasks.isEmpty()) ProfileBackgroundIndicator.NEEDS_SETUP else ProfileBackgroundIndicator.ENABLED,
                signTimes = signs, taskTimes = tasks, presetTimes = presets, randomRangeMinutes = if (random) range else null,
            )
        }
    }
    val notifications = reads.notifications
    val allowed = notifications?.profileFlag("allowed")
    val groups = notifications?.get("groups") as? JsonObject
    val channels = notifications?.get("channels") as? JsonObject
    val effective = groups?.map { (id, _) ->
        when (groups.profileFlag(id)) {
            false -> false
            true -> when (allowed) { false -> false; true -> channels?.profileFlag(id); null -> null }
            null -> null
        }
    }.orEmpty()
    val wanted = groups?.keys?.filter { groups.profileFlag(it) == true }.orEmpty()
    val notificationState = when {
        allowed == false -> ProfileBackgroundIndicator.BLOCKED
        groups.isNullOrEmpty() -> ProfileBackgroundIndicator.UNKNOWN
        groups.keys.all { groups.profileFlag(it) == false } -> ProfileBackgroundIndicator.OFF
        allowed == true && effective.any { it == true } -> ProfileBackgroundIndicator.ENABLED
        allowed == true && wanted.any { channels?.profileFlag(it) == false } -> ProfileBackgroundIndicator.BLOCKED
        else -> ProfileBackgroundIndicator.UNKNOWN
    }
    return model.copy(
        notifications = notificationState, notificationEnabled = effective.count { it == true },
        notificationTotal = effective.size, notificationUnknown = effective.count { it == null },
    )
}

private fun JsonObject.profileFlag(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonObject.profileText(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
