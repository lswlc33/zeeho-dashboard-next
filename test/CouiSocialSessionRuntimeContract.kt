package io.github.lswlc33.zeehowebnext

import java.lang.reflect.Modifier
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONObject

// Synthetic identities and rows only. The runner compiles actual CouiModels and extracted
// production helpers. It executes no Compose remember/effect, Android UI, network or vehicle API.
private val failures = mutableListOf<String>()
private var assertions = 0
private var scenarios = 0
private fun verify(condition: Boolean, message: String) {
    assertions++
    check(condition) { message }
}
private fun scenario(label: String, action: () -> Unit) {
    scenarios++
    try { action(); println("PASS " + label) }
    catch (failure: Throwable) {
        failures += label + ": " + (failure.message ?: failure.javaClass.simpleName)
        println("FAIL " + failures.last())
    }
}
private fun stateA(): CouiState {
    val a = CouiAccount("synthetic-social-a", "synthetic-token-a", "synthetic-user-a", "Synthetic A")
    val b = CouiAccount("synthetic-social-b", "synthetic-token-b", "synthetic-user-b", "Synthetic B")
    return CouiState(accounts = listOf(a, b), currentAccountId = a.id,
        accountEpoch = 41L, vehicleEpoch = 73L, updatedAt = 1L)
}
private fun row(id: String? = null, text: String = "synthetic-row"): JSONObject =
    JSONObject().put("text", text).also { if (id != null) it.put("id", id) }
private fun sameRows(actual: List<JSONObject>, expected: List<JSONObject>, message: String) {
    verify(actual.size == expected.size && actual.indices.all { actual[it] === expected[it] }, message)
}
private fun unique(keys: List<Long>, size: Int, message: String) {
    verify(keys.size == size && keys.toSet().size == size, message)
}

private class QueuedDispatcher : CoroutineDispatcher() {
    private val pending = ArrayDeque<Runnable>()
    val pendingCount: Int get() = pending.size
    override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
    fun drain() {
        var turns = 0
        while (pending.isNotEmpty()) {
            check(++turns < 1000) { "Synthetic dispatcher failed to settle" }
            pending.removeFirst().run()
        }
    }
}

// Read only the helper's own object graph and standard containers. JSONObject is a terminal node;
// java.lang.ref.Reference is deliberately not followed because this assertion concerns strong refs.
// No System.gc, timing, heap-size or VM implementation assumption is used.
private fun retainedRows(registry: SocialRowKeyRegistry): Set<JSONObject> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    val result = Collections.newSetFromMap(IdentityHashMap<JSONObject, Boolean>())
    val pending = ArrayDeque<Any>()
    pending.add(registry)
    fun enqueue(value: Any?) { if (value != null) pending.add(value) }
    while (pending.isNotEmpty()) {
        check(seen.size < 10_000) { "Unexpected registry reference graph" }
        val item = pending.removeFirst()
        if (!seen.add(item)) continue
        when (item) {
            is JSONObject -> result.add(item)
            is java.lang.ref.Reference<*> -> Unit
            is Map<*, *> -> item.forEach { (key, value) -> enqueue(key); enqueue(value) }
            is Map.Entry<*, *> -> { enqueue(item.key); enqueue(item.value) }
            is Iterable<*> -> item.forEach { enqueue(it) }
            is Array<*> -> item.forEach { enqueue(it) }
            is Pair<*, *> -> { enqueue(item.first); enqueue(item.second) }
            is Triple<*, *, *> -> { enqueue(item.first); enqueue(item.second); enqueue(item.third) }
            else -> if (item.javaClass.name.startsWith("io.github.lswlc33.zeehowebnext.")) {
                var type: Class<*>? = item.javaClass
                while (type != null && type.name.startsWith("io.github.lswlc33.zeehowebnext.")) {
                    for (field in type.declaredFields) {
                        if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                        field.isAccessible = true
                        enqueue(field.get(item))
                    }
                    type = type.superclass
                }
            }
        }
    }
    return result
}

private fun sessionCases() {
    scenario("session stable account and full-width epoch") {
        val a = stateA()
        verify(socialSessionMatches(a, a.currentAccountId, a.accountEpoch), "Stable captured session must match")
        verify(!socialSessionMatches(a, a.currentAccountId, a.accountEpoch + (1L shl 32)), "Epoch must not truncate to Int")
        val wide = a.copy(accountEpoch = Long.MAX_VALUE - 1)
        verify(socialSessionMatches(wide, wide.currentAccountId, wide.accountEpoch), "Large epoch must match exactly")
        verify(!socialSessionMatches(wide, wide.currentAccountId, wide.accountEpoch + 1), "Adjacent large epoch must differ")
    }
    scenario("session A-B-A rejects original captured confirmation") {
        val a1 = stateA()
        val b = a1.copy(currentAccountId = "synthetic-social-b", accountEpoch = 42L)
        val a2 = a1.copy(accountEpoch = 43L)
        verify(!socialSessionMatches(b, a1.currentAccountId, a1.accountEpoch), "Account B must reject A1")
        verify(!socialSessionMatches(a2, a1.currentAccountId, a1.accountEpoch), "Returned A2 must reject A1 epoch")
        verify(socialSessionMatches(a2, a2.currentAccountId, a2.accountEpoch), "Freshly captured A2 must match")
    }
    scenario("session same-account epoch change revokes old work") {
        val a = stateA()
        val next = a.copy(accountEpoch = a.accountEpoch + 1)
        verify(a.accounts == next.accounts && a.currentAccountId == next.currentAccountId, "Only epoch changes")
        verify(!socialSessionMatches(next, a.currentAccountId, a.accountEpoch), "Equal account object must not hide epoch change")
        verify(socialSessionMatches(next, next.currentAccountId, next.accountEpoch), "New same-account generation is valid")
    }
    scenario("session missing or unselected account never matches") {
        val a = stateA()
        verify(!socialSessionMatches(CouiState(), "", 0L), "Empty default account must not count as a session")
        verify(!socialSessionMatches(a.copy(accounts = emptyList()), a.currentAccountId, a.accountEpoch), "Missing selected account must reject")
        verify(!socialSessionMatches(a.copy(currentAccountId = ""), "", a.accountEpoch), "Unselected account must reject")
        verify(!socialSessionMatches(a, "synthetic-social-b", a.accountEpoch), "Nonselected existing account must reject")
    }
    scenario("session nickname and vehicle-only changes preserve account work") {
        val a = stateA()
        val renamed = a.copy(accounts = a.accounts.map { if (it.id == a.currentAccountId)
            it.copy(name = "Synthetic renamed", confirmedName = "Synthetic profile") else it },
            vehicleEpoch = a.vehicleEpoch + 1, updatedAt = 2L, busy = true)
        verify(renamed.account != a.account, "Nickname control must change account data equality")
        verify(socialSessionMatches(renamed, a.currentAccountId, a.accountEpoch), "Display or vehicle changes must not revoke account session")
    }
}

private fun conflationCase(aba: Boolean) {
    val a1 = stateA()
    val a2 = a1.copy(accountEpoch = 43L)
    val dispatcher = QueuedDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val flow = MutableStateFlow(a1)
    val observed = mutableListOf<CouiState>()
    val matchesA1 = mutableListOf<Boolean>()
    val release = CompletableDeferred<Unit>()
    var delayedResult: Boolean? = null
    try {
        scope.launch { flow.collect { state ->
            observed += state
            matchesA1 += socialSessionMatches(state, a1.currentAccountId, a1.accountEpoch)
        } }
        scope.launch {
            release.await()
            delayedResult = socialSessionMatches(flow.value, a1.currentAccountId, a1.accountEpoch)
        }
        dispatcher.drain()
        verify(observed == listOf(a1) && delayedResult == null, "A1 must be observed with pending synthetic completion")
        if (aba) flow.value = a1.copy(currentAccountId = "synthetic-social-b", accountEpoch = 42L)
        flow.value = a2
        verify(observed == listOf(a1) && dispatcher.pendingCount > 0, "Collector must remain queued during publication")
        verify(!socialSessionMatches(flow.value, a1.currentAccountId, a1.accountEpoch), "Current A2 must revoke A1 before collector resumes")
        release.complete(Unit)
        dispatcher.drain()
        verify(observed == listOf(a1, a2), "Real StateFlow must deliver A1,A2 only")
        verify(matchesA1 == listOf(true, false), "Observed generation must invalidate the original capture")
        verify(delayedResult == false, "Delayed A1 completion must reject current A2")
        verify(socialSessionMatches(flow.value, a2.currentAccountId, a2.accountEpoch), "A fresh capture is valid after collection")
    } finally {
        scope.cancel()
        dispatcher.drain()
    }
}

private fun appendCases() {
    scenario("append initial batch deduplicates IDs and retains anonymous rows") {
        val first = row("synthetic-1", "first")
        val duplicate = row("synthetic-1", "later")
        val second = row("synthetic-2")
        val anonymous = row(text = "anonymous")
        val sameContent = row(text = "anonymous")
        val input = listOf(first, duplicate, anonymous, sameContent, anonymous, second)
        sameRows(socialAppendRows(emptyList(), input), listOf(first, anonymous, sameContent, anonymous, second),
            "Initial duplicates must keep first ID and every anonymous occurrence")
    }
    scenario("append server ID aliases deduplicate across pages") {
        val article = row().put("tuuid", "synthetic-article")
        val fan = row().put("fansId", "synthetic-fan")
        val articleAgain = row().put("uuid", "synthetic-article")
        val fanAgain = row().put("followerId", "synthetic-fan")
        sameRows(socialAppendRows(listOf(article, fan), listOf(articleAgain, fanAgain)),
            listOf(article, fan), "Recognized server ID aliases must share the same identity")
    }
    scenario("append pagination drops old and within-page duplicate IDs") {
        val first = row("synthetic-first")
        val next = row("synthetic-next", "first next")
        val anonymous = row()
        sameRows(socialAppendRows(listOf(first, anonymous),
            listOf(row("synthetic-first", "duplicate"), next, row("synthetic-next", "later"), anonymous)),
            listOf(first, anonymous, next, anonymous), "Pagination must preserve order and anonymous multiplicity")
    }
    scenario("append delimiter IDs and known string hash collisions stay distinct") {
        verify("Aa".hashCode() == "BB".hashCode(), "Synthetic IDs must be a real Java string hash collision")
        val input = listOf("synthetic", "synthetic#0", "synthetic#1", "synthetic#0#1", "Aa", "BB").map { row(it) }
        sameRows(socialAppendRows(input.take(2), input.drop(2) + row("synthetic#0")), input,
            "Full ID strings must remain distinct regardless of delimiter or hash")
    }
    scenario("append blank null and missing IDs remain independent anonymous occurrences") {
        val missing = row()
        val blank = row("")
        val whitespace = row(" ")
        val jsonNull = row().put("id", JSONObject.NULL)
        val dash = row("\u2014")
        val nullText = row("null")
        val input = listOf(missing, blank, whitespace, jsonNull, dash, nullText)
        sameRows(socialAppendRows(emptyList(), input + input), input + input,
            "Every occurrence with invalid or absent ID must remain, including exact repeated objects")
    }
    scenario("append leaves caller lists and source JSON unmodified") {
        val first = row("synthetic-immutable", "original")
        val duplicate = row("synthetic-immutable", "newer")
        val next = row("synthetic-new")
        val current = mutableListOf(first)
        val page = mutableListOf(duplicate, next)
        val originalJson = (current + page).map { it.toString() }
        sameRows(socialAppendRows(current, page), listOf(first, next), "First occurrence must survive")
        sameRows(current, listOf(first), "Current mutable list must not change")
        sameRows(page, listOf(duplicate, next), "Incoming mutable list must not change")
        verify((current + page).map { it.toString() } == originalJson, "JSON content must not change")
    }
}

private fun registryCases() {
    scenario("row keys are unique for delimiter IDs and hash-colliding IDs") {
        val registry = SocialRowKeyRegistry()
        val rows = listOf("synthetic", "synthetic#0", "synthetic#1", "synthetic#0#1", "Aa", "BB").map { row(it) }
        val keys = registry.keysFor(rows)
        unique(keys, rows.size, "All distinct IDs need distinct Long keys")
        verify(registry.keysFor(rows) == keys, "Unchanged rows must retain keys")
    }
    scenario("row keys distinguish equal anonymous JSON and repeated same object") {
        val registry = SocialRowKeyRegistry()
        val first = row(text = "identical anonymous")
        val sameContent = row(text = "identical anonymous")
        verify(first !== sameContent && first.toString() == sameContent.toString(), "Synthetic rows must share exact content but not identity")
        val rows = listOf(first, first, sameContent, sameContent, first)
        val keys = registry.keysFor(rows)
        unique(keys, rows.size, "Every anonymous occurrence including same-object repeats needs a unique key")
        verify(registry.keysFor(rows) == keys, "Unchanged occurrence order must retain all keys")
    }
    scenario("row keys survive append and deletion before existing rows") {
        val registry = SocialRowKeyRegistry()
        val first = row("synthetic-before")
        val anonymous = row(text = "synthetic-anonymous")
        val last = row("synthetic-after")
        val base = listOf(first, anonymous, last)
        val original = registry.keysFor(base)
        val added = row("synthetic-appended")
        val appended = registry.keysFor(socialAppendRows(base, listOf(added)))
        unique(appended, 4, "Append must allocate a new distinct key")
        verify(appended.take(3) == original, "Append must not rekey existing rows")
        val deleted = registry.keysFor(listOf(anonymous, last, added))
        verify(deleted == appended.drop(1), "Deleting an earlier row must preserve every surviving key")
    }
    scenario("row keys retain surviving repeated anonymous occurrences") {
        val registry = SocialRowKeyRegistry()
        val first = row("synthetic-before")
        val anonymous = row()
        val rows = listOf(first, anonymous, anonymous)
        val original = registry.keysFor(rows)
        val afterDelete = registry.keysFor(rows.drop(1))
        verify(afterDelete == original.drop(1), "Removing a different row must preserve repeated-object keys")
        val oneRemaining = registry.keysFor(listOf(anonymous))
        unique(oneRemaining, 1, "Single remaining occurrence must have one key")
        verify(oneRemaining.single() in afterDelete, "A surviving occurrence must retain an existing key")
    }
    scenario("row keys stay stable when an existing anonymous object changes content") {
        val registry = SocialRowKeyRegistry()
        val existing = row(text = "synthetic-before-content")
        val original = registry.keysFor(listOf(existing)).single()
        existing.put("text", "synthetic-after-content")
        verify(registry.keysFor(listOf(existing)).single() == original,
            "Changing existing object content must preserve its identity key")
    }
    scenario("row keys retain business ID across replacement JSON objects") {
        val registry = SocialRowKeyRegistry()
        val previous = row("synthetic-replacement", "synthetic-old-content")
        val original = registry.keysFor(listOf(previous)).single()
        val replacement = row("synthetic-replacement", "synthetic-new-content")
        verify(previous !== replacement, "Replacement control must use a new JSONObject")
        verify(registry.keysFor(listOf(replacement)).single() == original,
            "Continuously present business ID must retain its key across object replacement")
    }
    scenario("clear releases strong JSON references and never reuses issued keys") {
        val registry = SocialRowKeyRegistry()
        val anonymous = row(text = "synthetic-reference")
        val rows = listOf(row("synthetic-retained"), anonymous, anonymous)
        val original = registry.keysFor(rows)
        unique(original, rows.size, "Preclear keys must be distinct")
        registry.clear()
        verify(retainedRows(registry).isEmpty(), "clear must remove all strong references to synthetic JSONObject rows")
        verify(registry.keysFor(emptyList()).isEmpty(), "Empty registry must produce empty keys")
        val next = registry.keysFor(rows)
        unique(next, rows.size, "Postclear rows need distinct keys")
        verify(next.toSet().intersect(original.toSet()).isEmpty(), "clear must not reset the allocation sequence")
        registry.clear()
        registry.clear()
        verify(retainedRows(registry).isEmpty(), "Repeated clear must remain free of row references")
        val third = registry.keysFor(rows)
        unique(third, rows.size, "Second generation after clear must be valid")
        verify(third.toSet().intersect((original + next).toSet()).isEmpty(), "Repeated clear must not reuse any earlier issued key")
    }
    scenario("empty key lists and empty appends are valid") {
        val registry = SocialRowKeyRegistry()
        verify(registry.keysFor(emptyList()).isEmpty(), "Initial empty key list must be valid")
        verify(socialAppendRows(emptyList(), emptyList()).isEmpty(), "Empty append must stay empty")
        registry.clear()
        verify(registry.keysFor(emptyList()).isEmpty(), "Cleared empty key list must be valid")
    }
}

fun main() {
    sessionCases()
    scenario("real StateFlow conflates A-B-A and rejects delayed A1 completion") { conflationCase(true) }
    scenario("real StateFlow same-account generation rejects delayed completion") { conflationCase(false) }
    appendCases()
    registryCases()
    check(failures.isEmpty()) { "Social session runtime contract failed: " + failures.size + "/" + scenarios +
        " scenarios\n" + failures.joinToString("\n") }
    println("PASS social session runtime contract: " + scenarios + " scenarios, " + assertions + " assertions")
}
