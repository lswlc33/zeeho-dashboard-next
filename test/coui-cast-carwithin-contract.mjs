// The old cast engine (CastService/CastEncoder/CastControlChannel/...) was removed. The
// CarWithin engine is the single projection transport; this contract pins its protocol
// invariants and the host wiring that replaced the legacy page seam.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
const root = new URL('../', import.meta.url);
const read = relative => readFileSync(new URL(relative, root), 'utf8');

const projection = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionService.kt');
const host = read('app-shell/webnext/src/main/java/com/example/carwithin/LocalCarLifeHost.kt');
const stream = read('app-shell/webnext/src/main/java/com/example/carwithin/StreamProfile.java');
const connection = read('app-shell/webnext/src/main/java/com/example/carwithin/TailingConnection.java');
const session = read('app-shell/webnext/src/main/java/com/example/carwithin/MirrorSession.java');
const output = read('app-shell/webnext/src/main/java/com/example/carwithin/InstrumentOutput.kt');
const wire = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehiclelink/PxcWire.java');
const adapter = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');

// One content contract drives the engine: mirror, car link and navigation are frame sources.
assert.match(projection, /internal sealed interface ProjectionContent/);
assert.match(projection, /data class Screen\(/);
assert.match(projection, /data class CarLink\(/);
assert.match(projection, /data class Navigation\(/);
assert.match(projection, /internal suspend fun project\(content: ProjectionContent\): Boolean/);
assert.match(projection, /internal suspend fun connectVehicle\(\): Boolean/);
assert.match(projection, /internal fun runDynamicTest\(\): Boolean/);
assert.match(projection, /internal fun stopProjection\(\)/);
assert.match(projection, /session\.link\.configureHost\(host\.protocolMinor, host\.defersChannels, host\.officialDeviceInfo\)/);

// Car link hosts keep the protocol features each vendor requires.
assert.ok(host.includes('XIAOMI("小米 CarWith", "com.miui.carlink", protocolMinor = 1, defersChannels = true, officialDeviceInfo = true)'));
assert.ok(host.includes('com.miui.carlink.castfwk.usb.CarlifeAdbActivity'));
assert.ok(host.includes('OPPO("OPPO Car+", "com.oplus.ocar")'));
assert.ok(host.includes('VIVO_JOVI("vivo Jovi InCar", "com.vivo.carlauncher")'));

// Instrument classes keep their exact output geometry.
assert.match(stream, /zeeho62\(\)\{return new StreamProfile\(1024,480,25,2500000,0,Scale\.STRETCH/);
assert.match(stream, /zeehoAe5i\(\)\{return new StreamProfile\(1024,600,25,3750000,0,Scale\.FIT/);
assert.match(stream, /zeehoAe4i\(\)\{return new StreamProfile\(2048,968,25,8000000,0,Scale\.FIT/);

// The engine reports a real first frame only after a frame was written to the link.
assert.match(session, /default void frameSent\(long totalFrames\)/);
assert.match(session, /listener\.frameSent\(frames\)/);
assert.match(output, /override fun frameSent\(totalFrames: Long\)/);
assert.match(projection, /firstFrameSent = true/);

// PXC control framing and ports live in the neutral vehiclelink package now.
assert.match(wire, /PORT_DATA = 10920/);
assert.match(wire, /PORT_MEDIA = 10921/);
assert.match(wire, /PORT_CONTROL = 10922/);
assert.match(wire, /PORT_STATUS = 10930/);
assert.match(connection, /10922,10921,10920/);

// Pages never touch the engine directly: they call the one shared projection entry.
assert.match(media, /suspend fun project\(/);
assert.match(media, /suspend fun connectProjection\(/);
assert.match(adapter, /media\.project\(/);
assert.doesNotMatch(adapter, /media\.cast\(/);
assert.doesNotMatch(adapter, /media\.carLife\(/);
console.log('PASS CarWithin unified projection engine contract');
