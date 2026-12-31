package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.platform.SystemHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal enum class AutomationSettingsIssue { Fields, Time, Range, Accounts, Gap, Content }
internal enum class AutomationSettingsOutcome { Saved, ReadFailed, SaveUnconfirmed, ReadbackMismatch }

/** A single editable setting whose save is tracked independently in the page. */
internal data class AutomationSettingKey(val accountId: String?, val field: String) {
    companion object {
        fun global(field: String) = AutomationSettingKey(null, field)
        fun account(accountId: String, field: String) = AutomationSettingKey(accountId, field)
    }
}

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

private fun automationSettingValue(data: JsonObject?, key: AutomationSettingKey): JsonElement? {
    val value = if (key.accountId == null) data?.get(key.field) else data?.systemRows("accounts")?.firstOrNull { it.systemText("id") == key.accountId }?.get(key.field)
    if (key.field != "gap") return value
    return (value as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let(::JsonPrimitive) ?: value
}

private fun automationSettingValid(data: JsonObject, key: AutomationSettingKey): Boolean {
    val value = automationSettingValue(data, key) ?: return false
    return when (key.field) {
        "enabled", "background", "random", "sign", "tasks", "delete" -> (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull != null
        "time" -> automationTimeParts((value as? JsonPrimitive)?.contentOrNull.orEmpty()) != null
        "range" -> (value as? JsonPrimitive)?.contentOrNull?.toIntOrNull() in listOf(30, 60)
        "content" -> (value as? JsonPrimitive)?.isString == true && value.content.length <= 2000
        "gap" -> (value as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let { it in 0..60000 } == true
        else -> false
    }
}

private fun automationReplaceSetting(source: JsonObject, actual: JsonObject, key: AutomationSettingKey): JsonObject {
    if (key.accountId == null) return actual[key.field]?.let { JsonObject(source + (key.field to it)) } ?: source
    val actualRow = actual.systemRows("accounts").firstOrNull { it.systemText("id") == key.accountId } ?: return source
    val value = actualRow[key.field] ?: return source
    val rows = source.systemRows("accounts").map { row ->
        if (row.systemText("id") == key.accountId) JsonObject(row + (key.field to value)) else row
    }
    return JsonObject(source + ("accounts" to JsonArray(rows)))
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
    var refreshing by mutableStateOf(false); private set
    var outcome by mutableStateOf<AutomationSettingsOutcome?>(null); private set
    var pendingReadback by mutableStateOf<JsonObject?>(null); private set
    private var active = true
    private val saveMutex = Mutex()
    private var savingCounts by mutableStateOf<Map<AutomationSettingKey, Int>>(emptyMap())
    private var keyRevisions by mutableStateOf<Map<AutomationSettingKey, Int>>(emptyMap())
    private var pendingKeyReadbacks by mutableStateOf<Map<AutomationSettingKey, JsonObject>>(emptyMap())
    val dirty: Boolean get() = draft?.let { automationEditableSettings(it) != baseline?.let(::automationEditableSettings) } == true
    val issue: AutomationSettingsIssue? get() = draft?.let { automationSettingsIssue(it, accountIds) }
    val canSave: Boolean get() = active && isCurrent() && !busy && !refreshing && savingCounts.isEmpty() && dirty && issue == null && pendingReadback == null
    val hasPendingKeyReadbacks: Boolean get() = pendingKeyReadbacks.isNotEmpty()
    val hasSavingKeys: Boolean get() = savingCounts.isNotEmpty()
    private fun current() = active && isCurrent()

    fun isSaving(key: AutomationSettingKey): Boolean = (savingCounts[key] ?: 0) > 0

    private fun nextRevision(key: AutomationSettingKey): Int {
        val revision = (keyRevisions[key] ?: 0) + 1
        keyRevisions = keyRevisions + (key to revision)
        return revision
    }

    private fun changeSaving(key: AutomationSettingKey, delta: Int) {
        val next = (savingCounts[key] ?: 0) + delta
        savingCounts = if (next > 0) savingCounts + (key to next) else savingCounts - key
    }

    fun dispose() { active = false }
    fun selectAccount(id: String) {
        if (!busy && id in accountIds && draft?.systemRows("accounts")?.any { it.systemText("id") == id } == true) selectedAccountId = id
    }
    fun patch(key: String, value: JsonElement): Int? {
        if (pendingReadback != null || !current() || key !in setOf("enabled", "background", "time", "random", "range")) return null
        val setting = AutomationSettingKey.global(key)
        draft = draft?.let { JsonObject(it + (key to value)) }
        pendingKeyReadbacks = pendingKeyReadbacks - setting
        outcome = null
        return nextRevision(setting)
    }
    fun patchAccount(id: String, key: String, value: JsonElement): Int? {
        if (pendingReadback != null || !current() || key !in setOf("sign", "tasks", "content", "delete", "gap")) return null
        val old = draft ?: return null
        val rows = old["accounts"] as? JsonArray ?: return null
        val setting = AutomationSettingKey.account(id, key)
        val matches = rows.any { element -> (element as? JsonObject)?.let { it.systemText("id") == id && it.automationBoolean("available") == true } == true }
        if (!matches) return null
        draft = JsonObject(old + ("accounts" to JsonArray(rows.map { element ->
            val row = element as? JsonObject
            if (row?.systemText("id") == id && row.automationBoolean("available") == true) JsonObject(row + (key to value)) else element
        })))
        pendingKeyReadbacks = pendingKeyReadbacks - setting
        outcome = null
        return nextRevision(setting)
    }

    /** Save one setting immediately while keeping other controls usable. The host still receives its full snapshot contract. */
    suspend fun saveKey(key: AutomationSettingKey, revision: Int) {
        changeSaving(key, 1)
        try {
            saveMutex.withLock {
                if (!current() || busy || pendingReadback != null || keyRevisions[key] != revision || pendingKeyReadbacks.containsKey(key)) return@withLock
                val edited = draft ?: return@withLock
                if (!automationSettingValid(edited, key)) return@withLock
                val submitted = baseline?.let { automationReplaceSetting(it, edited, key) } ?: edited
                if (automationSettingValue(submitted, key) == automationSettingValue(baseline, key)) return@withLock
                try {
                    currentCoroutineContext().ensureActive()
                    if (!current()) return@withLock
                    port.perform("automation.save", identity, submitted)
                    currentCoroutineContext().ensureActive()
                    if (!current()) return@withLock
                    if (keyRevisions[key] == revision) pendingKeyReadbacks = pendingKeyReadbacks + (key to submitted)
                    verifyKey(key, submitted, revision)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (current()) {
                        if (keyRevisions[key] == revision) {
                            pendingKeyReadbacks = pendingKeyReadbacks + (key to submitted)
                            outcome = AutomationSettingsOutcome.SaveUnconfirmed
                        }
                    }
                }
            }
        } finally { changeSaving(key, -1) }
    }

    suspend fun retryKeyReadbacks() {
        if (!current() || refreshing || busy || pendingKeyReadbacks.isEmpty()) return
        for ((key, submitted) in pendingKeyReadbacks.entries.toList()) {
            if (!current()) return
            saveMutex.withLock {
                if (!current() || !pendingKeyReadbacks.containsKey(key)) return@withLock
                changeSaving(key, 1)
                try {
                    try { verifyKey(key, submitted, keyRevisions[key] ?: 0) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (current()) outcome = AutomationSettingsOutcome.SaveUnconfirmed }
                } finally { changeSaving(key, -1) }
            }
        }
    }

    suspend fun reload(discardDraft: Boolean = false) {
        if (refreshing || busy || hasSavingKeys || !current() || (dirty || pendingReadback != null || hasPendingKeyReadbacks) && !discardDraft) return
        val revisions = keyRevisions
        refreshing = true
        try {
            val next = port.read("automation", identity)
            currentCoroutineContext().ensureActive()
            if (!current() || revisions != keyRevisions) return
            baseline = next
            draft = next
            pendingReadback = null
            pendingKeyReadbacks = emptyMap()
            outcome = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current() && revisions == keyRevisions) outcome = AutomationSettingsOutcome.ReadFailed }
        finally { refreshing = false }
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
        if (refreshing || busy || hasSavingKeys || !current()) return
        busy = true
        try { verify(submitted) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) outcome = AutomationSettingsOutcome.SaveUnconfirmed }
        finally { busy = false }
    }

    private suspend fun verifyKey(key: AutomationSettingKey, submitted: JsonObject, revision: Int) {
        val actual = port.read("automation", identity)
        currentCoroutineContext().ensureActive()
        if (!current()) return
        if (automationSettingValid(actual, key) && automationSettingValue(actual, key) == automationSettingValue(submitted, key)) {
            baseline = baseline?.let { automationReplaceSetting(it, actual, key) } ?: actual
            val currentDraft = draft
            if (currentDraft != null && automationSettingValue(currentDraft, key) == automationSettingValue(submitted, key)) {
                draft = automationReplaceSetting(currentDraft, actual, key)
            }
            if (keyRevisions[key] == revision) pendingKeyReadbacks = pendingKeyReadbacks - key
            outcome = AutomationSettingsOutcome.Saved
        } else {
            if (keyRevisions[key] == revision) {
                pendingKeyReadbacks = pendingKeyReadbacks + (key to submitted)
                outcome = AutomationSettingsOutcome.ReadbackMismatch
            }
        }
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
