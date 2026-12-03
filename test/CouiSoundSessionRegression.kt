package io.github.lswlc33.zeehowebnext

import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.ParcelUuid
import org.json.JSONObject
import java.util.UUID

// All names, addresses, audio and identities below are synthetic.
private const val MAC = "02:00:00:00:00:11"
private val NOTIFY = UUID.fromString("0000b357-d6d8-c7ec-bdf0-eab1bfc6bcbc")
private class Replay {
    val context = Context()
    val seen = mutableListOf<JSONObject>()
    val session: CouiSoundSession
    val scanner: BluetoothLeScanner
    init {
        Handler.reset(); NativeStore.reset(); BluetoothDevice.reset(); InductiveKeyManager.reset(); AppLog.rows.clear()
        BluetoothManager.instance = BluetoothManager()
        scanner = BluetoothManager.instance.adapter.scanner
        val frame = NativeStore.Session(); NativeStore.active = frame
        session = CouiSoundSession(context, frame, { true }, { seen += it })
        Handler.drain(); session.scan(); Handler.drain()
    }
    fun result(broadcast: String?, cached: String?, sound: Boolean = false, address: String = MAC) {
        val services = if (sound) mutableListOf(ParcelUuid(CouiSoundSession.SERVICE)) else null
        val device = BluetoothDevice(cached, address)
        BluetoothManager.instance.adapter.devices[address] = device
        scanner.callback.onScanResult(1, ScanResult(device, -45, ScanRecord(broadcast, services)))
        Handler.drain()
    }
    fun found() = seen.last().optJSONArray("devices")!!.length()
    fun close() { session.close(); Handler.drain() }
    fun startSend(): BluetoothGatt {
        session.send(MAC, 1, byteArrayOf(1, 2, 3)); Handler.drain()
        val gatt = BluetoothDevice.latest ?: error("expected admitted connection")
        gatt.connected(); Handler.drain()
        return gatt
    }
}

fun main(args: Array<String>) {
    var passed = 0
    val failures = mutableListOf<String>()
    fun scenario(name: String, body: () -> Unit) {
        if (args.isNotEmpty() && args[0] != name) return
        try { body(); passed++; println("PASS $name") }
        catch (error: Throwable) { failures += "$name: "+error.message; println("FAIL "+failures.last()) }
    }
    scenario("sound-advertisement") {
        val r = Replay(); r.result("Synthetic speaker", null, sound = true)
        check(r.found() == 1) { "explicit B555 advertisement silently filtered to empty device list" }
        check(BluetoothDevice.connections == 0) { "scan must never auto-connect" }; r.close()
    }
    scenario("model-boundary") {
        val r = Replay(); r.result("Unrelated headphones", null)
        check(r.found() == 0); r.result("K2-synthetic", "K1-synthetic", sound = true)
        check(r.found() == 0); r.result("K1-synthetic", "K2-synthetic", sound = true)
        check(r.found() == 0); r.close()
    }
    scenario("k2-revokes-candidate") {
        val r = Replay(); r.result("K1-synthetic", null); check(r.found() == 1)
        r.result("K2-synthetic", null, sound = true)
        check(r.found() == 0) { "later K2 observation left stale sendable candidate" }; r.close()
    }
    scenario("unseen-address") {
        val r = Replay(); r.session.send(MAC, 1, byteArrayOf(1)); Handler.drain()
        check(BluetoothDevice.connections == 0) { "unscanned address connected" }; r.close()
    }
    scenario("cached-k2-before-send") {
        val r = Replay(); r.result("K1-synthetic", null)
        BluetoothManager.instance.adapter.devices[MAC] = BluetoothDevice("K2-synthetic", MAC)
        r.session.send(MAC, 1, byteArrayOf(1)); Handler.drain()
        check(BluetoothDevice.connections == 0)
        check(r.seen.last().optString("reason") == "unsupported_device"); r.close()
    }
    scenario("notify-selection") {
        val r = Replay(); r.result("K1-synthetic", null)
        val gatt = r.startSend(); val service = BluetoothGattService(CouiSoundSession.SERVICE)
        service.chars += BluetoothGattCharacteristic(CouiSoundSession.WRITE, 8)
        service.chars += BluetoothGattCharacteristic(NOTIFY, 16)
        service.chars += BluetoothGattCharacteristic(UUID.fromString("0000b358-d6d8-c7ec-bdf0-eab1bfc6bcbc"), 16)
        gatt.services += service; gatt.discovered(); Handler.drain()
        check(r.seen.last().optString("state") == "preparing") { "known B357 rejected when unrelated notification exists" }
        gatt.callback.onMtuChanged(gatt, 517, 0); Handler.drain()
        check(gatt.subscribed?.uuid == NOTIFY); check(gatt.writes == 0); r.close()
    }
    scenario("missing-notify") {
        val r = Replay(); r.result("K1-synthetic", null)
        val gatt = r.startSend(); val service = BluetoothGattService(CouiSoundSession.SERVICE)
        service.chars += BluetoothGattCharacteristic(CouiSoundSession.WRITE, 8)
        service.chars += BluetoothGattCharacteristic(UUID.fromString("0000b358-d6d8-c7ec-bdf0-eab1bfc6bcbc"), 16)
        gatt.services += service; gatt.discovered(); Handler.drain()
        check(r.seen.last().optString("reason") == "notify_unavailable") { "unrelated notification accepted instead of B357" }
        check(gatt.writes == 0); r.close()
    }
    scenario("scan-close-journal") {
        val r = Replay(); r.result("K1-synthetic", null); r.close()
        check(AppLog.rows.any { it.optJSONObject("detail")?.optString("reason") == "session_closed" }) {
            "accepted scan has no journal termination when page closes"
        }
    }
    scenario("scan-failure-journal") {
        val r = Replay(); r.scanner.callback.onScanFailed(3); Handler.drain()
        check(AppLog.rows.any { val d=it.optJSONObject("detail"); d?.optString("reason") == "scan_failed" && d.optInt("status") == 3 }) {
            "scan failure code and terminal reason absent from journal"
        }; r.close()
    }
    scenario("scan-summary") {
        val r = Replay(); r.result("Unrelated headphones", null)
        r.result("K2-synthetic", null, address = "02:00:00:00:00:12")
        r.result("K1-synthetic", null, address = "02:00:00:00:00:13")
        Handler.advance(12_000)
        check(r.seen.last().optString("reason") == "scan_complete")
        check(AppLog.rows.any { val d=it.optJSONObject("detail"); d?.optString("operation") == "refresh" && d.optInt("count") == 3 && d.optInt("expected") == 1 }) {
            "no aggregate scan callback/admission evidence"
        }
        check(!InductiveKeyManager.reserved) { "completed scan retained transport lease" }; r.close()
    }
    scenario("scan-stop-failure") {
        val r = Replay(); r.scanner.rejectStop = true; Handler.advance(12_000)
        check(r.seen.last().optString("reason") == "scan_stop_failed")
        check(r.seen.last().optString("state") == "error")
        check(!InductiveKeyManager.reserved); r.close()
    }
    scenario("stale-scan-callback") {
        val r = Replay(); val old = r.scanner.callback; Handler.advance(12_000)
        r.session.scan(); Handler.drain()
        old.onScanResult(1, ScanResult(BluetoothDevice("K1-synthetic", MAC), -40, null))
        old.onScanFailed(3); Handler.drain()
        check(r.found() == 0); check(r.seen.last().optString("state") == "scanning"); r.close()
    }
    scenario("identity-revoked") {
        val r = Replay(); r.result("K1-synthetic", null)
        NativeStore.active = NativeStore.Session("other", "other", "other", "other", "other", "other", "other", 2, 2)
        r.session.send(MAC, 1, byteArrayOf(1)); Handler.drain()
        check(BluetoothDevice.connections == 0); check(!InductiveKeyManager.reserved); r.close()
    }
    scenario("permission-revoked") {
        val r = Replay(); r.context.denied.add(android.Manifest.permission.BLUETOOTH_SCAN)
        Handler.advance(250)
        check(r.seen.last().optString("reason") == "permission_required")
        check(!InductiveKeyManager.reserved); r.close()
    }
    scenario("sound-profile-before-write") {
        val r = Replay(); r.result("Synthetic speaker", null, sound = true)
        val gatt = r.startSend(); gatt.discovered(); Handler.drain()
        check(r.seen.last().optString("reason") == "sound_service_missing")
        check(gatt.writes == 0); check(!InductiveKeyManager.reserved); r.close()
    }
    scenario("journal-privacy") {
        val r = Replay(); r.result("Private synthetic speaker", null, sound = true); r.close()
        val text = AppLog.rows.joinToString()
        check(!text.contains(MAC) && !text.contains("Private synthetic") && !text.contains(NOTIFY.toString()) &&
            !text.contains(CouiSoundSession.SERVICE.toString())) { "device details escaped metadata projection" }
    }
    check(failures.isEmpty()) { failures.joinToString("; ") }
    println("PASS $passed production sound-session scenarios; offline Android boundaries only")
}
