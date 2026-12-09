package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.platform.SystemHostPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutomationSettingsModelTest {
    private val identity = SystemHostIdentity("a", 1, "vehicle", 2)
    private fun snapshot() = Json.parseToJsonElement("""{
        "enabled":false,"background":false,"time":"09:00","random":false,"range":30,"lastAt":0,"lastResult":"",
        "opaqueFuture":{"api":"keep-unknown"},
        "accounts":[
            {"id":"a","available":true,"participating":true,"sign":false,"tasks":false,"content":"","delete":true,"gap":2000,"api":"keep-A"},
            {"id":"b","available":true,"participating":true,"sign":false,"tasks":false,"content":"","delete":false,"gap":500,"api":"keep-B"}
        ]}
    """).jsonObject

    private class FakePort(var stored: JsonObject) : SystemHostPort {
        override val capabilities = setOf("automation")
        var reads = 0
        val writes = mutableListOf<JsonObject>()
        var failReads = false
        var failAfterWrite = false
        var ignoreWrite = false
        var onRead: (suspend () -> Unit)? = null
        override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
            assertEquals("automation", section)
            reads++
            onRead?.invoke()
            if (failReads) error("synthetic-read-failure")
            return stored
        }
        override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
            assertEquals("automation.save", action)
            writes += args
            if (!ignoreWrite) stored = args
            if (failAfterWrite) failReads = true
            return JsonObject(emptyMap())
        }
    }
    private fun model(port: FakePort, current: () -> Boolean = { true }) =
        AutomationSettingsModel(port, identity, setOf("a", "b"), current)

    @Test fun invalidTimesAndUnknownOptionsAreNotDefaulted() {
        assertEquals(23 to 59, automationTimeParts("23:59"))
        for (value in listOf("", "9:00", "24:00", "09:60", "09:00 ", "unknown")) assertNull(automationTimeParts(value))
        assertEquals("00:00", automationTimeText(0, 0))
        assertNull(automationTimeText(24, 0))
        assertEquals(AutomationSettingsIssue.Time, automationSettingsIssue(JsonObject(snapshot() + ("time" to JsonPrimitive("bad"))), setOf("a", "b")))
        assertEquals(AutomationSettingsIssue.Range, automationSettingsIssue(JsonObject(snapshot() + ("range" to JsonPrimitive(45))), setOf("a", "b")))
        assertEquals(AutomationSettingsIssue.Fields, automationSettingsIssue(JsonObject(snapshot() - "enabled"), setOf("a", "b")))
        assertEquals(AutomationSettingsIssue.Accounts, automationSettingsIssue(snapshot(), setOf("a")))
    }

    @Test fun switchingAccountsRetainsBothDraftsAndDoesNotWriteOrRefreshThem() = runTest {
        val port = FakePort(snapshot()); val model = model(port)
        model.reload()
        model.patchAccount("a", "content", JsonPrimitive("draft-A"))
        model.selectAccount("b")
        model.patchAccount("b", "gap", JsonPrimitive("700"))
        model.selectAccount("a")
        model.reload() // A pull refresh without explicit discard must not erase drafts.
        assertEquals(1, port.reads)
        assertEquals("a", model.selectedAccountId)
        assertEquals("draft-A", model.draft!!.systemRows("accounts")[0].systemText("content"))
        assertEquals("700", model.draft!!.systemRows("accounts")[1].systemText("gap"))
        assertEquals("keep-A", model.draft!!.systemRows("accounts")[0].systemText("api"))
        assertEquals(snapshot()["opaqueFuture"], model.draft!!["opaqueFuture"])
        assertTrue(model.dirty)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun savingRequiresValidInputAndLeavesFlagsUntouched() = runTest {
        val port = FakePort(snapshot()); val model = model(port)
        model.reload()
        model.patchAccount("a", "gap", JsonPrimitive("invalid"))
        assertFalse(model.canSave)
        model.save()
        assertTrue(port.writes.isEmpty())
        model.patchAccount("a", "gap", JsonPrimitive("2500"))
        model.save()
        assertEquals(AutomationSettingsOutcome.Saved, model.outcome)
        assertFalse(model.dirty)
        assertEquals(2, port.reads)
        assertEquals(false, port.writes.single().automationBoolean("enabled"))
        assertEquals(false, port.writes.single().automationBoolean("background"))
        assertEquals("keep-B", port.writes.single().systemRows("accounts")[1].systemText("api"))
    }

    @Test fun failedReadbackPreservesDraftAndRetryOnlyReads() = runTest {
        val port = FakePort(snapshot()); val model = model(port)
        model.reload()
        model.patch("time", JsonPrimitive("10:45"))
        port.failAfterWrite = true
        model.save()
        assertEquals(AutomationSettingsOutcome.SaveUnconfirmed, model.outcome)
        assertTrue(model.dirty)
        assertFalse(model.canSave)
        assertEquals("10:45", model.draft!!.systemText("time"))
        model.save()
        assertEquals(1, port.writes.size)
        port.failReads = false
        model.retryReadback()
        assertEquals(1, port.writes.size)
        assertEquals(AutomationSettingsOutcome.Saved, model.outcome)
        assertFalse(model.dirty)
    }

    @Test fun mismatchedReadbackRequiresExplicitDiscardAndPreservesDraft() = runTest {
        val port = FakePort(snapshot()); val model = model(port)
        model.reload()
        model.patch("time", JsonPrimitive("11:20"))
        port.ignoreWrite = true
        model.save()
        assertEquals(AutomationSettingsOutcome.ReadbackMismatch, model.outcome)
        assertEquals("11:20", model.draft!!.systemText("time"))
        assertEquals("09:00", model.baseline!!.systemText("time"))
        assertFalse(model.canSave)
        model.reload(discardDraft = true)
        assertEquals("09:00", model.draft!!.systemText("time"))
        assertFalse(model.dirty)
        assertEquals(1, port.writes.size)
    }

    @Test fun lateReadsAndDisposedDraftsCannotWriteOrPublish() = runTest {
        val port = FakePort(snapshot()); var current = true; val model = model(port) { current }
        val gate = CompletableDeferred<Unit>()
        port.onRead = { gate.await() }
        val reading = launch { model.reload() }
        runCurrent()
        current = false
        gate.complete(Unit); reading.join()
        assertNull(model.draft)
        current = true; port.onRead = null
        model.reload()
        model.patch("time", JsonPrimitive("12:00"))
        model.dispose()
        model.save()
        assertTrue(port.writes.isEmpty())
    }

    @Test fun numericReadbackAndRunMetadataDoNotCreateFalseDirtyChanges() {
        val before = snapshot()
        val after = JsonObject(before + mapOf("lastAt" to JsonPrimitive(1234), "lastResult" to JsonPrimitive("synthetic"),
            "accounts" to JsonArray(before.systemRows("accounts").reversed().map { JsonObject(it + ("gap" to JsonPrimitive(it.systemText("gap")))) })))
        assertEquals(automationEditableSettings(before), automationEditableSettings(after))
    }
}
