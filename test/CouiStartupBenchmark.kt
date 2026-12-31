package io.github.lswlc33.zeehocoui.data

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*

// Only the Android framework boundary is replaced. Store code runs against a new private JVM temp directory.
internal object Measurements {
    var parses = 0
    var syncs = 0
    var syncNs = 0L
    fun reset() { parses = 0; syncs = 0; syncNs = 0L }
    fun sync(stream: FileOutputStream) {
        val start = System.nanoTime()
        stream.fd.sync()
        syncNs += System.nanoTime() - start
        syncs++
    }
}
class Context(val filesDir: File) {
    val applicationContext get() = this
    val applicationInfo = ApplicationInfo()
    fun getSharedPreferences(name: String, mode: Int): Preferences = error("unexpected preferences access")
    companion object { const val MODE_PRIVATE = 0 }
}
class ApplicationInfo { val flags = 0; companion object { const val FLAG_DEBUGGABLE = 2 } }
class Preferences {
    val all = emptyMap<String, Any>()
    fun getString(key: String, fallback: String?) = fallback
    fun edit() = this
    fun putString(key: String, value: String) = this
    fun remove(key: String) = this
    fun apply() = Unit
}
object Log { fun w(tag: String, message: String) = Unit }
class AtomicFile(val baseFile: File) {
    private val staging = File(baseFile.path + ".new")
    fun openRead() = FileInputStream(baseFile)
    fun startWrite() = FileOutputStream(staging)
    fun finishWrite(stream: FileOutputStream) { stream.close(); check(staging.renameTo(baseFile)) }
    fun failWrite(stream: FileOutputStream) { stream.close(); staging.delete() }
    fun delete() { baseFile.delete(); staging.delete() }
}

// Stand-in for the native participant. Keep the codec checks, omit Android preferences, native files and org.json.
private class OfflineBridge(private val marker: File) : AndroidVerifiedStorageBridge {
    private var prepared: String? = null
    var prepares = 0
    override fun prepare(transactionId: String, previousSnapshot: String?, nextSnapshot: String) =
        prepareVerified(transactionId, previousSnapshot, nextSnapshot, emptySet())
    override fun prepareVerified(transactionId: String, previousSnapshot: String?, nextSnapshot: String, verifiedAccountIds: Set<String>): String {
        prepares++
        val state = AndroidLegacySnapshotCodec.inspect(nextSnapshot).state
        val result = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(nextSnapshot, "[]", "[]")
        check(AndroidLegacySnapshotCodec.inspect(result).state == state)
        prepared = result
        return result
    }
    override fun commit(transactionId: String, nextSnapshot: String) {
        check(AndroidLegacySnapshotCodec.snapshot(checkNotNull(prepared)) == AndroidLegacySnapshotCodec.snapshot(nextSnapshot))
        AndroidLegacySnapshotCodec.inspect(nextSnapshot)
        marker.writeText(nextSnapshot)
    }
    override fun isReconciled(snapshot: String): Boolean = marker.isFile && marker.readText() == snapshot
    override fun rollback(transactionId: String, previousSnapshot: String?) = error("unexpected rollback")
}

private fun ms(ns: Long) = String.format(Locale.ROOT, "%.1f", ns / 1e6)
fun main(args: Array<String>) = runBlocking {
    val n = args.first().toInt().also { require(it in 0..2400) }
    val otherDelay = args.getOrNull(1)?.toLong()?.also { require(it in 0..10000) }
    val base = Files.createTempDirectory("coui-synthetic-startup-").toFile()
    try {
        val clock = SyntheticPlatform()
        val vehicle = syntheticState(otherDelay != null)
        val data = AppSnapshotCodec.encode(vehicle.copy(history = List(n) { i ->
            AppHistorySample(syntheticA.id, syntheticA.id, SYNTHETIC_VEHICLE, clock.now - (n - i) * 60_000L, 72.1, 26.0, 52.0)
        }))
        println("samples=" + n + " bytes=" + data.length + " times_ms: first_request first_live total sync_ms parses_before/total syncs")
        repeat(if (otherDelay == null) 6 else 1) { iteration ->
            val dir = File(base, iteration.toString()).also { check(it.mkdir()) }
            File(dir, "coui_kmp_snapshot_v1.json").writeText(data)
            val marker = File(dir, "offline-bridge-committed.txt")
            val store = AndroidSecureAppStore(Context(dir), storageBridge = OfflineBridge(marker))
            val transport = SyntheticTransport(clock)
            var first = 0L
            var parsesAtRequest = 0
            var homeReplied = 0L
            transport.handler = { req ->
                if (first == 0L) { first = System.nanoTime(); parsesAtRequest = Measurements.parses }
                if (otherDelay != null && req.endpointId == "vehicle_list" && req.token == syntheticB.token) delay(otherDelay)
                if (req.endpointId == "vehicle_home") homeReplied = System.nanoTime()
                transport.reply(req)
            }
            val repo = AppRepository(store, clock, transport)
            val live = async(start = CoroutineStart.UNDISPATCHED) {
                repo.state.first { it.responses["vehicle_home"]?.live == true }
                System.nanoTime()
            }
            Measurements.reset()
            val start = System.nanoTime()
            repo.loadAndRefresh()
            val end = System.nanoTime()
            check(first > 0 && repo.state.value.responses["vehicle_home"]?.live == true && repo.state.value.responses["battery_info"]?.live == true)
            val shown = live.await()
            if (otherDelay != null) println("second_account_delay=" + otherDelay + " home_reply_ms=" + ms(homeReplied-start) +
                " wait_after_home_ms=" + ms(shown-homeReplied))
            println(listOf(iteration, ms(first-start), ms(shown-start), ms(end-start), ms(Measurements.syncNs),
                parsesAtRequest.toString()+"/"+Measurements.parses, Measurements.syncs).joinToString(" "))
            // A fresh repository/store on the same directory models another process start. The
            // synthetic bridge reports the last committed snapshot; reconcile must reuse it.
            val warmMarker = File(dir, "offline-bridge-committed.txt")
            val warmBridge = OfflineBridge(warmMarker)
            val warmStore = AndroidSecureAppStore(Context(dir), storageBridge = warmBridge)
            val warmRepo = AppRepository(warmStore, clock, SyntheticTransport(clock))
            val warmStart = System.nanoTime()
            warmRepo.load()
            val warmEnd = System.nanoTime()
            check(warmRepo.state.value.accountsLoaded && warmRepo.state.value.accounts.isNotEmpty())
            check(warmBridge.prepares == 0) { "reconciled cold read unexpectedly prepared native work" }
            println("warm_load_ms=" + ms(warmEnd - warmStart) + " warm_bridge_prepares=" + warmBridge.prepares)
        }
    } finally { check(base.deleteRecursively()) }
}