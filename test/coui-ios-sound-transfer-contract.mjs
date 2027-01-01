import { readFileSync } from "node:fs";
import assert from "node:assert/strict";
import { cachedJar, compileKotlinOffline } from "./coui-offline-kotlin-runner.mjs";

const platform = new URL("../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/", import.meta.url);
const host = readFileSync(new URL("IosMediaHostPort.kt", platform), "utf8");
const transport = readFileSync(new URL("IosBleTransport.kt", platform), "utf8");
assert.ok(host.includes("MediaHomeAppearance(enabled, alpha,"));
assert.ok(host.includes("defaults.setBool(value.enabled, forKey = HOME_PREF"));
assert.ok(host.includes("defaults.objectForKey(alphaKey) == null"));
assert.ok(transport.includes("minOf(maxChunkBytes, maxWriteLength(withResponse = true))"));

// Run the host scan and send functions with synthetic radio callbacks, not a replacement implementation.
const methods = host.slice(host.indexOf("private var soundOwner:"), host.indexOf("private data class CarWithinNetwork"))
  .replaceAll("override suspend fun", "suspend fun").replace("12_000L", "5L").replace("20_000L", "30L").replace("delay(90L)", "yield()");
const test = compileKotlinOffline({
  mainClass: "SoundKt",
  sources: ["app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSoundFrame.kt"],
  extraClasspath: ["core", "json"].map(part => cachedJar("org.jetbrains.kotlinx", `kotlinx-serialization-${part}-jvm`)),
  generated: { "Sound.kt": `
import io.github.lswlc33.zeehowebnext.CouiSoundFrame
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

typealias AppFeatureIdentity = Int
class IosBleScannedDevice(val name: String, val id: String) {
    val peripheral get() = this
    val serviceUuids = listOf("B555")
    val rssi = -60
}
object ZeehoBleUuids { const val BLE2_SOUND_SERVICE="B555"; const val NOTIFY_CHAR="B357"; const val WRITE_CHAR="B356" }
class CharInfo(val serviceUuid: String, val uuid: String="B356", val supportsWriteWithResponse: Boolean=true)
data class Snap(val sound: JsonObject=JsonObject(emptyMap()))
const val IOS_SOUND_MAX_PAYLOAD = 65530
val id = "12345678-1234-1234-1234-123456789ABC"
val payload = ByteArray(480) { it.toByte() }
class Radio(val mode: String) {
    var writes = ByteArray(0)
    var closed = false
    var subscribed = false
    var authorized = false
    lateinit var notify: (String, ByteArray) -> Unit
    fun awaitAuthorization(): Boolean { authorized=true; return true }
    fun waitForPoweredOn() = authorized
    fun startScan(onInterrupted: () -> Unit, found: (IosBleScannedDevice) -> Unit) = true
    fun stopScan() {}
    fun scannedDevices() = listOf(IosBleScannedDevice("K1", id), IosBleScannedDevice("K2", "other"))
    fun connect(target: IosBleScannedDevice, timeoutMs: Long, onNotify: (String,ByteArray)->Unit, onDisconnect:(String?)->Unit): List<CharInfo>? {
        notify=onNotify
        return listOf(CharInfo(if(mode=="gatt") "B354" else "B555"))
    }
    fun enableNotifyAndWait(uuid: String, serviceUuid: String): Boolean {
        check(uuid=="B357" && serviceUuid=="B555"); subscribed=mode!="notify"; return subscribed
    }
    fun maxWriteLength(withResponse: Boolean)=185
    fun write(uuid: String, chunk: ByteArray, withResponse:Boolean, serviceUuid:String, maxChunkBytes:Int):Boolean {
        check(subscribed && uuid=="B356" && withResponse && serviceUuid=="B555" && chunk.size<=185)
        writes+=chunk
        val last=writes.size==payload.size+12
        val result=if(mode=="reject") 1 else 0
        if(last != (mode=="early")) notify(if(mode=="wrong") "B356" else "B357",
            byteArrayOf(-85,-51,-109,1,0,result.toByte(),(148+result).toByte(),-49))
        return !last || mode!="write"
    }
    fun disconnect() { closed=true }
}
class Host(val bleSound:Radio) {
    val repository get()=this
    fun featureIdentityCurrent(identity:Int)=true
    val mutable=MutableStateFlow(Snap())
    ${methods}
}
fun main()=runBlocking {
    for(mode in listOf("ok","gatt","notify","wrong","early","write","reject")) {
        val radio=Radio(mode)
        val host=Host(radio)
        check(host.scanSound(1))
        check(host.mutable.value.sound.getValue("devices").jsonArray.size==1)
        check(!host.sendSound(2,id,"K1",5,payload))
        check(!host.sendSound(1,"unscanned","K1",5,payload))
        check(host.sendSound(1,id,"K1",5,payload)==(mode=="ok")) { mode }
        check(radio.closed)
        if(mode=="gatt" || mode=="notify") check(radio.writes.isEmpty())
        else check(radio.writes.contentEquals(CouiSoundFrame.build(5,payload)))
    }
}
` },
});
try { test.run(); } finally { test.dispose(); }
console.log("PASS iOS sound: UUID, identity, GATT, notification, write, ACK, Android frame parity (synthetic radio)");
