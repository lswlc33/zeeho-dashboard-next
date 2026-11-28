// Offline page regression: execute production identity/eligibility/session code with synthetic dependencies.
// No Gradle, credentials, network, phone, Bluetooth radio or vehicle. Full Compose/system acceptance is separate.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const page = readFileSync(path.join(source, 'CouiInductiveUnlockPage.kt'), 'utf8').replace(/\r\n/g, '\n');
const ui = page.slice(page.indexOf('@Composable\ninternal fun CouiInductiveUnlockPage('));
assert.ok(ui.startsWith('@Composable'), 'The production page must remain available');
assert.equal((ui.match(/BasicComponent\(/g) || []).length, 2, 'Only vehicle name and version rows remain');
assert.equal((ui.match(/\bButton\(/g) || []).length, 1, 'Only the bottom pairing button remains');
assert.match(ui, /bottomBar = \{[\s\S]*Button\(/);
assert.match(ui, /navigationBarsPadding\(\)/, 'The bottom action must avoid system navigation');
assert.match(ui, /ciu_vehicle_label/); assert.match(ui, /ciu_version_label/);
assert.doesNotMatch(page, /queryPairStatus\(|\.pair\(2\)|createBond\(|setEnabled\(|CouiOverlayDialog|PairAction/);
assert.doesNotMatch(ui, /registrationVerified|cloudRegistered|vehicleRegistered|queryState|automaticUnlockVerified/);
assert.match(ui, /pendingRequest && value\.optBoolean\("pairRequestStarted"\)/);
assert.match(ui, /!value\.optBoolean\("busy"\) && value\.optString\("state"\) == "ready"/,
  'An existing bond without a new request must release the pending button without a started message');
assert.match(ui, /RequestPermission\(\)\) \{ \}/);
assert.match(ui, /StartActivityForResult\(\)\) \{ \}/, 'System prerequisites must never resume a captured pair request');
assert.equal((ui.match(/session\?\.requestPair\(\)/g) || []).length, 1, 'The explicit click is the sole request dispatch');
assert.match(ui, /Lifecycle\.Event\.ON_STOP -> \{ stop\(\); status = JSONObject\(\) \}/);
assert.match(ui, /Lifecycle\.Event\.ON_PAUSE -> resumed = false/,
  'The system prompt may pause without silently confirming or resending pairing');

const stringMaps = ['values', 'values-en'].map(locale => {
  const xml = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'coui_inductive_unlock.xml'), 'utf8');
  return new Map([...xml.matchAll(/<string name="([^"]+)">([^<]*)<\/string>/g)].map(([,key,value]) => [key,value]));
});
assert.deepEqual([...stringMaps[0].keys()].sort(), [...stringMaps[1].keys()].sort(), 'Chinese/English resources stay aligned');
const referenced = new Set([...page.matchAll(/R\.string\.(ciu_\w+)/g)].map(match => match[1]));
assert.deepEqual([...referenced].sort(), [...stringMaps[0].keys()].sort(), 'The dedicated resources contain only this UI');
assert.equal(stringMaps[0].get('ciu_vehicle_label'), '当前车辆名称');
assert.equal(stringMaps[0].get('ciu_version_label'), '当前车辆版本');
assert.equal(stringMaps[0].get('ciu_pair_step_pair'), '配对本手机');
for (const strings of stringMaps) {
  assert.ok(strings.get('ciu_request_started'));
  assert.doesNotMatch(strings.get('ciu_request_started'), /成功|已配对|已验证|success|paired|verified/i);
}

function between(start, end) {
  const from = page.indexOf(start), to = page.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, 'Production Kotlin anchors must remain present: ' + start);
  return page.slice(from, to).trim();
}
const identity = between('private fun pairingIdentity(', 'private fun pairingPermission(');
const guard = between('private fun JSONObject.allowsPairRequest()', '/** Existing key manager');
const session = between('private class CouiPairingSession(', '@Composable\ninternal fun CouiInductiveUnlockPage(');
const kotlin = String.raw`package io.github.lswlc33.zeehowebnext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
private class JSONObject(private val fields: MutableMap<String, Any?> = mutableMapOf()) {
    fun optBoolean(key: String) = fields[key] == true
    fun optInt(key: String, fallback: Int) = (fields[key] as? Number)?.toInt() ?: fallback
    fun optString(key: String) = fields[key]?.toString().orEmpty()
    fun opt(key: String) = fields[key]
    fun put(key: String, value: Any?): JSONObject = apply { fields[key] = value }
    fun remove(key: String): JSONObject = apply { fields.remove(key) }
    fun copy() = JSONObject(fields.toMutableMap())
}
private class JSONArray
private object BluetoothDevice { const val BOND_BONDED = 12 }
private class Context { var bluetooth = true }
private fun pairingBluetooth(app: Context) = app.bluetooth
private data class Account(val id: String, val token: String, val userid: String)
private data class Vehicle(val ownerAccountId: String, val name: String = "Synthetic vehicle")
private data class CouiState(
    val accountEpoch: Long = 1, val vehicleEpoch: Long = 1,
    val currentAccountId: String = "synthetic-active", val selectedVin: String = "SYNTHETIC-VIN-A",
    val accounts: List<Account> = listOf(Account("synthetic-active", "synthetic-token-a", "synthetic-user-a"),
        Account("synthetic-owner", "synthetic-token-o", "synthetic-user-o")),
    val vehicle: Vehicle? = Vehicle("synthetic-owner"), val demo: Boolean = false,
) { val account get() = accounts.firstOrNull { it.id == currentAccountId } }
private class State(var value: CouiState)
private class CouiRepository(val state: State)
private object NativeStore {
    data class Session(val vehicleToken: String = "synthetic-token-o", val vin: String = "SYNTHETIC-VIN-A")
    var receipt = 1; var matches = true; var sameVehicle = true
    fun snapshot(app: Context) = Session()
    fun receiptState(captured: Session) = receipt
    fun sameVehicle(app: Context, captured: Session) = sameVehicle
}
private fun couiWidgetIdentityMatches(state: CouiState, session: NativeStore.Session) = NativeStore.matches
private class ApiClient(token: String) {
    data class Result(val ok: Boolean, val data: Any?)
    fun vehicleSetItems(vin: String): Result { calls++; return Result(ok, JSONArray()) }
    companion object { var calls = 0; var ok = true }
}
private class Looper(val isMain: Boolean = false) {
    val queue = ArrayDeque<Runnable>(); val delayed = mutableListOf<Runnable>()
    init { all.add(this) }
    companion object {
        val all = mutableListOf<Looper>()
        private val main = Looper(true)
        fun getMainLooper() = main
        fun reset() { all.forEach { it.queue.clear(); it.delayed.clear() }; all.removeAll { !it.isMain } }
        fun drainActors() {
            repeat(20) {
                val ready = all.filter { !it.isMain && it.queue.isNotEmpty() }
                if (ready.isEmpty()) return
                ready.forEach { while (it.queue.isNotEmpty()) it.queue.removeFirst().run() }
            }
            error("Synthetic actor queue failed to settle")
        }
        fun drainMain() { while (main.queue.isNotEmpty()) main.queue.removeFirst().run() }
        fun drain() { drainActors(); drainMain() }
        fun tick() {
            all.filter { !it.isMain }.forEach { loop ->
                val pending = loop.delayed.toList(); loop.delayed.clear(); pending.forEach { it.run() }
            }
            drain()
        }
    }
}
private class Handler(val looper: Looper) {
    fun post(task: Runnable): Boolean { looper.queue.add(task); return true }
    fun postDelayed(task: Runnable, delay: Long): Boolean { looper.delayed.add(task); return true }
    fun removeCallbacks(task: Runnable) { looper.queue.remove(task); looper.delayed.remove(task) }
}
private class HandlerThread(name: String) {
    val looper = Looper()
    fun start() {}
    fun quitSafely() = true
}
private fun readyStatus() = InductiveKeyManager.json("busy", false, "supported2", true, "generation", 2,
    "ownerVerified", true, "authorizationFresh", true, "materialReady", true, "cloudEnabled", true,
    "canPair", true, "connected", false, "bond1", 10, "state", "ready")
private class InductiveKeyManager(app: Context, captured: NativeStore.Session, actor: Handler,
    private val emit: (JSONObject) -> Unit) {
    var value = readyStatus(); var requests = 0; var refreshes = 0; var closed = 0; var foregroundOn = true
    var metadata: JSONArray? = null
    private var load: ((NativeStore.Session) -> JSONArray?)? = null
    init { instances.add(this) }
    fun snapshot() = value.copy()
    fun configureUserEntry(readOnly: Boolean, loader: (NativeStore.Session) -> JSONArray?) { load = loader }
    fun refresh() { refreshes++; metadata = load?.invoke(NativeStore.Session()); emit(snapshot()) }
    fun requestPairOnly(generation: Int) {
        require(generation == 2); requests++
        value.put("pairRequestStarted", false).put("state", "connecting").put("busy", true)
        emit(snapshot())
    }
    fun signalStarted() { value.put("pairRequestStarted", true); emit(snapshot()) }
    fun checkSession() {}
    fun setForeground(visible: Boolean) { foregroundOn = visible }
    fun close() { closed++ }
    companion object {
        val instances = mutableListOf<InductiveKeyManager>()
        var reserveAllowed = true; var reservations = 0; var releases = 0
        fun reserveUserTransport(): Boolean { reservations++; return reserveAllowed }
        fun releaseUserTransport() { releases++ }
        fun json(vararg pairs: Any?): JSONObject = JSONObject().apply {
            pairs.toList().chunked(2).forEach { put(it[0] as String, it[1]) }
        }
    }
}
${identity}
${guard}
${session}
private var checks = 0
private fun expect(value: Boolean, message: String) { checks++; check(value) { message } }
private data class Fixture(val app: Context, val repo: CouiRepository, val session: CouiPairingSession,
    val emitted: MutableList<JSONObject>)
private fun fixture(ready: Boolean = true, receipt: Int = 1, matches: Boolean = true,
    sameVehicle: Boolean = true, reserve: Boolean = true, apiOk: Boolean = true): Fixture {
    Looper.reset(); NativeStore.receipt = receipt; NativeStore.matches = matches; NativeStore.sameVehicle = sameVehicle
    InductiveKeyManager.instances.clear(); InductiveKeyManager.reserveAllowed = reserve
    InductiveKeyManager.reservations = 0; InductiveKeyManager.releases = 0; ApiClient.calls = 0; ApiClient.ok = apiOk
    val app = Context(); val repo = CouiRepository(State(CouiState())); val out = mutableListOf<JSONObject>()
    val session = CouiPairingSession(app, repo, pairingIdentity(repo.state.value)) { out.add(it) }
    val fixture = Fixture(app, repo, session, out)
    if (ready) { session.start(); Looper.drain() }
    return fixture
}
fun main() {
    val state = CouiState(); val identity = pairingIdentity(state)
    val changes = listOf(
        state.copy(accountEpoch = 2), state.copy(vehicleEpoch = 2), state.copy(currentAccountId = "synthetic-other"),
        state.copy(selectedVin = "SYNTHETIC-VIN-B"), state.copy(demo = true),
        state.copy(accounts = state.accounts.map { if (it.id == state.currentAccountId) it.copy(token = "synthetic-rotated-a") else it }),
        state.copy(accounts = state.accounts.map { if (it.id == state.currentAccountId) it.copy(userid = "synthetic-rotated-user-a") else it }),
        state.copy(vehicle = Vehicle("synthetic-other-owner")),
        state.copy(accounts = state.accounts.map { if (it.id == "synthetic-owner") it.copy(token = "synthetic-rotated-o") else it }),
        state.copy(accounts = state.accounts.map { if (it.id == "synthetic-owner") it.copy(userid = "synthetic-rotated-user-o") else it }),
        state.copy(accounts = state.accounts.filterNot { it.id == "synthetic-owner" }), state.copy(vehicle = null),
    )
    changes.forEachIndexed { index, changed -> expect(pairingIdentity(changed) != identity, "Identity change " + index + " must retire old work") }
    expect(pairingIdentity(state.copy(vehicle = state.vehicle!!.copy(name = "Renamed synthetic vehicle"))) == identity,
        "A vehicle display-name update must not masquerade as an identity change")
    expect(readyStatus().allowsPairRequest(), "A fully authorized synthetic request is eligible")
    listOf("supported2", "ownerVerified", "authorizationFresh", "materialReady", "cloudEnabled", "canPair").forEach { field ->
        expect(!readyStatus().put(field, false).allowsPairRequest(), field + " false must block")
        expect(!readyStatus().remove(field).allowsPairRequest(), field + " unknown must block")
    }
    expect(!readyStatus().put("busy", true).allowsPairRequest(), "Busy must block duplicate writes")
    expect(!readyStatus().put("generation", 3).allowsPairRequest(), "Generation 3 must not enter the generation 2 workflow")
    expect(!readyStatus().put("connected", true).put("bond1", 12).allowsPairRequest(), "An existing connected bond is not a new request")
    expect(readyStatus().put("connected", true).put("bond1", 10).allowsPairRequest(), "Unbonded ready transport remains eligible")

    var f = fixture(); var manager = InductiveKeyManager.instances.single()
    expect(manager.refreshes == 1 && manager.requests == 0 && ApiClient.calls == 1, "Opening the page only refreshes authorization")
    expect(manager.metadata != null, "Only accepted capability metadata is supplied to the manager")
    f.session.requestPair(); Looper.drain()
    expect(manager.requests == 1 && f.emitted.none { it.optBoolean("pairRequestStarted") }, "Calling the manager is not request acceptance")
    manager.signalStarted(); Looper.drain()
    expect(f.emitted.count { it.optBoolean("pairRequestStarted") } == 1, "Only the actual started signal may reach the page")
    manager.signalStarted(); Looper.drain()
    expect(f.emitted.count { it.optBoolean("pairRequestStarted") } == 1, "A sticky manager flag is delivered once per attempt")
    f.session.close(); Looper.drain()
    expect(!manager.foregroundOn && manager.closed == 1 && InductiveKeyManager.releases == 1, "Leaving retires foreground work and the lease")
    f.session.close(); Looper.drain()
    expect(InductiveKeyManager.releases == 1, "Repeated lifecycle disposal releases once")

    f = fixture(apiOk = false); manager = InductiveKeyManager.instances.single()
    expect(manager.metadata == null, "Unaccepted server metadata is never forwarded as success")
    f.session.close(); Looper.drain()
    for (case in 0..3) {
        f = when (case) { 0 -> fixture(receipt = -1); 1 -> fixture(matches = false); 2 -> fixture(sameVehicle = false); else -> fixture(reserve = false) }
        expect(InductiveKeyManager.instances.isEmpty() && ApiClient.calls == 0, "Invalid captured context/lease " + case + " blocks manager initialization")
        f.session.requestPair(); Looper.drain()
        expect(InductiveKeyManager.instances.isEmpty() && f.emitted.none { it.optBoolean("pairRequestStarted") }, "Retired context cannot later request pairing")
        f.session.close(); Looper.drain()
    }
    f = fixture(ready = false); f.session.start(); f.session.close(); Looper.drain()
    expect(InductiveKeyManager.instances.isEmpty(), "Close before actor dispatch prevents initialization")

    for (changed in changes) {
        f = fixture(); manager = InductiveKeyManager.instances.single()
        f.session.requestPair(); f.repo.state.value = changed; Looper.drain()
        expect(manager.requests == 0 && f.emitted.none { it.optBoolean("pairRequestStarted") }, "Account/owner/VIN changes before dispatch suppress the write")
        f.session.close(); Looper.drain()
    }
    f = fixture(); manager = InductiveKeyManager.instances.single()
    f.session.requestPair(); NativeStore.receipt = -1; Looper.drain()
    expect(manager.requests == 0, "Revoked NativeStore receipt blocks a queued request")
    f.session.close(); Looper.drain()

    for (field in listOf("supported2", "ownerVerified", "authorizationFresh", "materialReady", "cloudEnabled", "canPair")) {
        f = fixture(); manager = InductiveKeyManager.instances.single()
        manager.value.put(field, false).put("pairRequestStarted", true)
        f.session.requestPair(); Looper.drain()
        expect(manager.requests == 0 && f.emitted.last().optBoolean("requestRejected") && !f.emitted.last().optBoolean("pairRequestStarted"),
            "Actor recheck blocks " + field + " and cannot reuse an earlier started bit")
        f.session.close(); Looper.drain()
    }
    f = fixture(); manager = InductiveKeyManager.instances.single(); f.app.bluetooth = false
    f.session.requestPair(); Looper.drain()
    expect(manager.requests == 0 && f.emitted.last().optBoolean("requestRejected"), "Bluetooth loss after click blocks dispatch")
    f.session.close(); Looper.drain()

    f = fixture(); manager = InductiveKeyManager.instances.single()
    f.session.requestPair(); f.session.close(); Looper.drain()
    expect(manager.requests == 0 && f.emitted.none { it.optBoolean("pairRequestStarted") }, "Leaving before request dispatch cancels unsent work")

    for (invalidReceipt in listOf(false, true)) {
        f = fixture(); manager = InductiveKeyManager.instances.single()
        f.session.requestPair(); Looper.drain(); manager.signalStarted()
        if (invalidReceipt) NativeStore.receipt = -1 else f.repo.state.value = f.repo.state.value.copy(selectedVin = "SYNTHETIC-VIN-B")
        Looper.drain()
        expect(f.emitted.none { it.optBoolean("pairRequestStarted") }, "Late acceptance cannot cross changed identity/authorization")
        f.session.close(); Looper.drain()
    }
    f = fixture(); manager = InductiveKeyManager.instances.single()
    f.session.requestPair(); Looper.drain(); manager.signalStarted()
    manager.value = readyStatus()
    f.session.requestPair(); Looper.drainActors(); Looper.drainMain()
    expect(manager.requests == 2 && f.emitted.none { it.optBoolean("pairRequestStarted") }, "An older queued acceptance cannot satisfy a later click")
    manager.signalStarted(); Looper.drain()
    expect(f.emitted.count { it.optBoolean("pairRequestStarted") } == 1, "The new attempt requires its own acceptance")
    f.session.close(); Looper.drain()

    f = fixture(); manager = InductiveKeyManager.instances.single()
    f.session.requestPair(); Looper.drain(); f.app.bluetooth = false; Looper.tick()
    expect(manager.closed == 1 && InductiveKeyManager.releases == 1, "Radio loss retires an active foreground pairing lease")
    expect(f.emitted.last().optString("reason") == "bluetooth_unavailable", "Radio loss stays a failure")
    f.session.close(); Looper.drain()
    println("COUI inductive unlock page: " + checks + " offline identity/guard/session checks passed")
}
`;

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory,candidate))) {
      const file = path.join(directory,candidate,hash,artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1','bin',process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-inductive-page-'));
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const fixture = path.join(temp,'InductivePageContract.kt'); writeFileSync(fixture,kotlin);
  const commands = [
    ['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',[std,annotations].join(path.delimiter),'-d',classes,fixture],
    ['-cp',[classes,std].join(path.delimiter),'io.github.lswlc33.zeehowebnext.InductivePageContractKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java,['-Dfile.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status,0,'Kotlin inductive page regression failed');
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
