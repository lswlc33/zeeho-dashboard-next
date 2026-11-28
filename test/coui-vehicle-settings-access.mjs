// Offline regression: compile the page's actual eligibility/identity predicates, with synthetic boundaries only.
// No Gradle, network, credentials, device or vehicle. Full Compose/real-server acceptance remains separate.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const page = readFileSync(path.join(source, 'CouiVehicleSettingsPage.kt'), 'utf8');
const dashboard = readFileSync(path.join(source, 'CouiDashboard.kt'), 'utf8');
function between(start, end) {
  const from = page.indexOf(start), to = page.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, 'Production predicate anchors must remain present');
  return page.slice(from, to).trim();
}
const supported = between('    fun supported(spec:', '    fun validIdentity(');
const identity = between('    fun validIdentity(write:', '    fun offer(');
assert.match(dashboard, /id == "settings" -> CouiVehicleSettingsPage\(/);
assert.match(dashboard, /1 -> CouiVehicleSettingsPage\(/);
assert.doesNotMatch(dashboard, /isOwner/);
assert.match(dashboard, /id == "inductive" -> CouiInductiveUnlockPage\(/);
assert.match(page, /VehicleSetting\(VehicleGroup\.Key, R\.string\.cv_inductive_distance/);
assert.equal(page.match(/VehicleSetting\(VehicleGroup\.Key, R\.string\.(\w+)/)?.[1], 'cv_inductive_distance');
assert.match(page, /if \(group == VehicleGroup\.Key\) item\(key = "inductive-unlock"\) \{[^}]*onClick = \{ onOpen\("inductive"\) \},\s*\)\s*\}\s*list\.forEach/);
assert.doesNotMatch(readFileSync(path.join(root, 'app-shell/webnext/src/main/AndroidManifest.xml'), 'utf8'), /InductiveKeyActivity/);
assert.match(page, /shared = !state.demo && sharedVehicle && spec.bodyKind in setOf\("share", "nfc"\)/);
const execute = between('    suspend fun execute(write:', '    // 用户反馈（选项跳动');
assert.equal((execute.match(/isCurrent = \{ validIdentity\(write\) \}/g) || []).length, 5,
  'Every setting write variant must preserve the captured identity callback');
assert.match(execute, /!CouiVehicleSettingPolicy.writeAccepted\(sent.ok, sent.data\)[\s\S]*cv_toast_failed/);
assert.match(execute, /if \(verified\) R.string.cv_verified else R.string.cv_toast_not_applied/);
const kotlin = `package io.github.lswlc33.zeehowebnext
private data class Cap(val fields: Map<String, Any?>) {
    fun optString(key: String) = fields[key]?.toString().orEmpty()
    fun opt(key: String) = fields[key]
    fun optJSONArray(key: String): Rows? = null
}
private class Rows {
    fun length() = 0
    fun optJSONObject(index: Int): Cap? = null
}
private data class VehicleSetting(val key: String = "unit", val bodyKind: String = "property",
    val capabilities: List<String> = listOf("UNIT"), val modelAe7: Boolean = false,
    val modelJoystick: Boolean = false, val noWrite: Boolean = false, val noState: Boolean = false)
private data class Account(val id: String, val token: String = "synthetic-token")
private data class Vehicle(val ownerAccountId: String = "owner")
private data class State(val demo: Boolean = false, val accountEpoch: Long = 1, val vehicleEpoch: Long = 2,
    val account: Account = Account("active"), val accounts: List<Account> = listOf(Account("owner")),
    val vehicle: Vehicle? = Vehicle(), val selectedVin: String = "SYNTHETIC-VIN")
private class Cell(var value: State = State())
private object repository { val state = Cell() }
private object NativeStore { var receipt = 1; fun receiptState(native: Int) = receipt }
private data class PendingVehicleWrite(val accountEpoch: Long = 1, val vehicleEpoch: Long = 2,
    val account: Account = Account("active"), val owner: Account = Account("owner"),
    val vin: String = "SYNTHETIC-VIN", val native: Int = 1)
private var state = State()
private var sharedVehicle = false
private var confirmedModel = "AE7"
private var capabilities = listOf<Cap>()
private var currentValue = "1"
private fun valueOf(spec: VehicleSetting) = currentValue
private ` + supported + "\nprivate " + identity + `
fun main() {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    val regular = VehicleSetting()
    for (shared in listOf(false, true)) {
        sharedVehicle = shared
        expect(supported(regular), "Ordinary setting available for both roles with readback")
        expect(supported(VehicleSetting(bodyKind = "tire_band", capabilities = emptyList())), "Local tire bands available to both roles")
        capabilities = listOf(Cap(mapOf("functionCode" to "UNIT", "isSupport" to false)))
        expect(!supported(regular), "Explicit unsupported capability remains disabled")
        capabilities = listOf(Cap(mapOf("functionCode" to "UNIT", "isSupportSetting" to false)))
        expect(!supported(regular), "Explicit unsupported setting remains disabled")
        capabilities = emptyList(); currentValue = ""
        expect(!supported(regular), "Missing state never fabricated")
        currentValue = "1"; confirmedModel = "AE4"
        expect(!supported(regular.copy(modelAe7 = true)), "AE7 model restriction preserved")
        confirmedModel = "AE7"
        for (kind in listOf("nfc", "share"))
            expect(supported(regular.copy(bodyKind = kind)) == !shared, "Management restriction preserved")
        capabilities = listOf(Cap(mapOf("functionCode" to "UNIT", "isSupport" to true)))
        expect(supported(regular.copy(bodyKind = "chargePower")), "Charge settings available to both roles")
        currentValue = "49"
        expect(supported(regular.copy(bodyKind = "speed:eco")) == !shared, "Speed special restriction preserved")
        capabilities = emptyList(); currentValue = "1"
        val write = PendingVehicleWrite()
        repository.state.value = State()
        expect(validIdentity(write), "Current account and vehicle identity accepted for both roles")
        val staleStates = listOf(State(accountEpoch = 9), State(vehicleEpoch = 9),
            State(account = Account("other")), State(account = Account("active", "rotated")),
            State(accounts = listOf(Account("owner", "rotated"))), State(vehicle = Vehicle("other-owner")),
            State(selectedVin = "SYNTHETIC-OTHER-VIN"), State(vehicle = null))
        for (changed in staleStates) {
            repository.state.value = changed
            expect(!validIdentity(write), "Account/vehicle/credentials/owner changes reject old confirmation")
        }
        repository.state.value = State(); NativeStore.receipt = 0
        expect(!validIdentity(write), "Native receipt revocation rejects old confirmation")
        NativeStore.receipt = 1
    }
    expect(!CouiVehicleSettingPolicy.writeAccepted(true, false), "Server denial must not be accepted")
    expect(!CouiVehicleSettingPolicy.writeAccepted(false, true), "Failed response must not become success")
    println("PASS settings access/identity: " + checks + " assertions; synthetic boundaries, actual production predicates")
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
const temp = mkdtempSync(path.join(tmpdir(),'coui-settings-access-'));
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const fixture = path.join(temp,'AccessContract.kt'); writeFileSync(fixture,kotlin);
  const commands = [
    ['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations].join(path.delimiter),'-d',classes,path.join(source,'CouiVehicleSettingPolicy.kt'),fixture],
    ['-cp',[classes,std].join(path.delimiter),'io.github.lswlc33.zeehowebnext.AccessContractKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java,['-Dfile.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status,0,'Kotlin access regression failed');
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
