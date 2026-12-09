package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.platform.SystemHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal enum class AutomationSettingsIssue { Fields, Time, Range, Accounts, Gap, Content }
internal enum class AutomationSettingsOutcome { Saved, ReadFailed, SaveUnconfirmed, ReadbackMismatch }

internal fun JsonObject.automationBoolean(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

/** A malformed host value remains unknown; opening the picker never repairs the draft. */
internal fun automationTimeParts(value: String): Pair<Int, Int>? {
    if (!Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(value)) return null
    return value.take(2).toInt() to value.takeLast(2).toInt()
}

internal fun automationTimeText(hour: Int, minute: Int): String? =
    if (hour in 0..23 && minute in 0..59) hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0') else null

internal fun automationSettingsIssue(data: JsonObject, accountIds: Set<String>): AutomationSettingsIssue? {
    if (listOf("enabled", "background", "random").any { data.automationBoolean(it) == null }) return AutomationSettingsIssue.Fields
    if (automationTimeParts(data.systemText("time")) == null) return AutomationSettingsIssue.Time
    if (data.systemText("range").toIntOrNull() !in listOf(30, 60)) return AutomationSettingsIssue.Range
    val array = data["accounts"] as? JsonArray ?: return AutomationSettingsIssue.Accounts
    val rows = array.mapNotNull { it as? JsonObject }
    val ids = rows.map { it.systemText("id") }
    if (rows.size != array.size || ids.any(String::isBlank) || ids.toSet().size != ids.size || ids.toSet() != accountIds ||
        rows.any { it.automationBoolean("available") != true || it.automationBoolean("participating") == null }) return AutomationSettingsIssue.Accounts
    if (rows.any { row -> listOf("sign", "tasks", "delete").any { row.automationBoolean(it) == null } }) return AutomationSettingsIssue.Fields
    if (rows.any { row -> (row["content"] as? JsonPrimitive)?.isString != true || row.systemText("content").length > 2000 }) return AutomationSettingsIssue.Content
    if (rows.any { it.systemText("gap").toIntOrNull()?.let { gap -> gap in 0..60000 } != true }) return AutomationSettingsIssue.Gap
    return null
}

/** Compare editable settings only. Run metadata must neither dirty nor erase a draft. */
internal fun automationEditableSettings(data: JsonObject): JsonObject {
    val globals = listOf("enabled", "background", "time", "random", "range")
    val accountKeys = listOf("id", "sign", "tasks", "content", "delete", "gap")
    return JsonObject(data.filterKeys { it in globals } + ("accounts" to JsonArray(data.systemRows("accounts")
        .sortedBy { it.systemText("id") }.map { row -> JsonObject(row.filterKeys { it in accountKeys }.mapValues { (key, value) ->
            // The editor holds numeric input as text; the native read returns an integer.
            if (key == "gap") (value as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let(::JsonPrimitive) ?: value else value
        }) })))
}

/** Transient page draft: never saved UI state, never writes on entry, account selection or disposal. */
@Stable
internal class AutomationSettingsModel(
    private val port: SystemHostPort,
    private val identity: SystemHostIdentity,
    private val accountIds: Set<String>,
    private val isCurrent: () -> Boolean,
) {
    var baseline by mutableStateOf<JsonObject?>(null); private set
    var draft by mutableStateOf<JsonObject?>(null); private set
    var selectedAccountId by mutableStateOf(identity.accountId.takeIf { it in accountIds }); private set
    var busy by mutableStateOf(false); private set
    var outcome by mutableStateOf<AutomationSettingsOutcome?>(null); private set
    var pendingReadback by mutableStateOf<JsonObject?>(null); private set
    private var active = true
    val dirty: Boolean get() = draft?.let { automationEditableSettings(it) != baseline?.let(::automationEditableSettings) } == true
    val issue: AutomationSettingsIssue? get() = draft?.let { automationSettingsIssue(it, accountIds) }
    val canSave: Boolean get() = active && isCurrent() && !busy && dirty && issue == null && pendingReadback == null
    private fun current() = active && isCurrent()

    fun dispose() { active = false }
    fun selectAccount(id: String) {
        if (!busy && id in accountIds && draft?.systemRows("accounts")?.any { it.systemText("id") == id } == true) selectedAccountId = id
    }
    fun patch(key: String, value: JsonElement) {
        if (busy || pendingReadback != null || !current() || key !in setOf("enabled", "background", "time", "random", "range")) return
        draft = draft?.let { JsonObject(it + (key to value)) }
        outcome = null
    }
    fun patchAccount(id: String, key: String, value: JsonElement) {
        if (busy || pendingReadback != null || !current() || key !in setOf("sign", "tasks", "content", "delete", "gap")) return
        val old = draft ?: return
        val rows = old["accounts"] as? JsonArray ?: return
        draft = JsonObject(old + ("accounts" to JsonArray(rows.map { element ->
            val row = element as? JsonObject
            if (row?.systemText("id") == id && row.automationBoolean("available") == true) JsonObject(row + (key to value)) else element
        })))
        outcome = null
    }

    suspend fun reload(discardDraft: Boolean = false) {
        if (busy || !current() || (dirty || pendingReadback != null) && !discardDraft) return
        busy = true
        try {
            val next = port.read("automation", identity)
            currentCoroutineContext().ensureActive()
            if (!current()) return
            baseline = next
            draft = next
            pendingReadback = null
            outcome = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) outcome = AutomationSettingsOutcome.ReadFailed }
        finally { busy = false }
    }

    /** A read failure after perform is an unconfirmed write, not permission to silently retry it. */
    suspend fun save() {
        if (!canSave) return
        val submitted = draft ?: return
        busy = true
        outcome = null
        pendingReadback = submitted
        try {
            currentCoroutineContext().ensureActive()
            if (!current()) return
            port.perform("automation.save", identity, submitted)
            currentCoroutineContext().ensureActive()
            if (!current()) return
            verify(submitted)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) outcome = AutomationSettingsOutcome.SaveUnconfirmed }
        finally { busy = false }
    }

    suspend fun retryReadback() {
        val submitted = pendingReadback ?: return
        if (busy || !current()) return
        busy = true
        try { verify(submitted) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) outcome = AutomationSettingsOutcome.SaveUnconfirmed }
        finally { busy = false }
    }

    private suspend fun verify(submitted: JsonObject) {
        val actual = port.read("automation", identity)
        currentCoroutineContext().ensureActive()
        if (!current()) return
        if (automationSettingsIssue(actual, accountIds) == null && automationEditableSettings(actual) == automationEditableSettings(submitted)) {
            baseline = actual
            draft = actual
            pendingReadback = null
            outcome = AutomationSettingsOutcome.Saved
        } else outcome = AutomationSettingsOutcome.ReadbackMismatch
    }
}
