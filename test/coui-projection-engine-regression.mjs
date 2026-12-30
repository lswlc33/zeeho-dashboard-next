// Unified projection engine offline regression.
// Compiles and runs the pure production parts of the CarWithin engine (no Android runtime,
// no socket, no network): the instrument profile table, the negotiated capture geometry,
// the rate fallback and the PXC control framing. It is not a real vehicle acceptance test.
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, rmSync, existsSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

const root = path.resolve(import.meta.dirname, '..');
const engine = path.join(root, 'app-shell/webnext/src/main/java/com/example/carwithin');
const vehiclelink = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehiclelink');
const javaHome = process.env.JAVA_HOME || (process.platform === 'win32' ? 'E:/Java/jdk-21.0.12.1+1' : '/usr/lib/jvm/default-java');
const exe = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const run = (cmd, args) => {
  const r = spawnSync(cmd, args, { encoding: 'utf8', timeout: 120_000, windowsHide: true });
  assert.equal(r.status, 0, r.stderr || String(r.error));
  if (r.stdout) process.stdout.write(r.stdout);
};

// The old cast engine is gone; the CarWithin engine is the only projection transport.
const removed = ['cast/CastService.java', 'cast/CastEncoder.java', 'cast/CastWire.java', 'cast/CastTiers.java', 'cast/ZeehoCastShell.java', 'cast/ZeehoCastBridge.java'];
for (const file of removed) assert.ok(!existsSync(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext', file)), `legacy engine must stay removed: ${file}`);
assert.ok(existsSync(path.join(engine, 'ProjectionService.kt')), 'engine owner exists');

const temp = mkdtempSync(path.join(tmpdir(), 'coui-projection-engine-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
try {
  const contract = path.join(temp, 'ProjectionEngineContract.java');
  writeFileSync(contract, `package com.example.carwithin;
import java.nio.*;
public class ProjectionEngineContract {
    static void check(boolean v) { if (!v) throw new AssertionError(); }
    static boolean near(float a, float b) { return Math.abs(a - b) < 0.01f; }
    static byte[] config(int width, int height, int fps, int bitrate) {
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).putShort((short) width).putShort((short) height)
            .putInt(fps).putInt(2).putLong(0).putInt(bitrate).array();
    }
    public static void main(String[] args) throws Exception {
        // Synthetic paired SSIDs must preserve the full HUName and the paired MAC.
        var saved = new Target("ZEEHO-1A2B3C", "02:00:00:00:00:01");
        check(saved.equals(Target.pairedWifi("DIRECT-X1-ZEEHO-1A2B3C", saved.mac(), null)));
        check(saved.equals(Target.pairedWifi(saved.name(), saved.mac(), null)));
        check(saved.equals(Target.pairedWifi("custom", saved.mac(), saved)));
        check(Target.pairedWifi("custom", "02:00:00:00:00:02", saved) == null);
        check(Target.pairedWifi("unrelated-ZEEHO-1A2B3C", saved.mac(), null) == null);
        // Instrument class table fixes the output geometry.
        check(StreamProfile.zeeho62().width() == 1024 && StreamProfile.zeeho62().height() == 480 && StreamProfile.zeeho62().fps() == 25);
        check(StreamProfile.zeehoAe5i().width() == 1024 && StreamProfile.zeehoAe5i().height() == 600);
        check(StreamProfile.zeehoAe4i().width() == 2048 && StreamProfile.zeehoAe4i().height() == 968);
        check(StreamProfile.zeehoAe3().width() == 1600 && StreamProfile.zeehoAe3().height() == 770);
        check(StreamProfile.zeehoSePlus().width() == 800 && StreamProfile.zeehoSePlus().height() == 480);
        check(StreamProfile.zeehoAe2().width() == 1024 && StreamProfile.zeehoAe2().height() == 480);
        // Negotiated capture: the receiver reports the actual dimensions and fps.
        var high = StreamProfile.zeehoAe5i().withBitrate(6291456);
        var full = high.forZeehoCapture(config(1024, 600, 60, 6291456), 60);
        check(full.width() == 1024 && full.height() == 600 && full.fps() == 60 && full.bitrate() == 6291456);
        check(high.forZeehoCapture(config(1024, 488, 60, 6291456), 60).height() == 488);
        // The rate fallback steps down once and stops.
        var fallback = new ProjectionRateFallback(60);
        check(fallback.fps() == 60 && fallback.downgrade(false) && fallback.fps() == 30 && !fallback.downgrade(false));
        check(!new ProjectionRateFallback(30).downgrade(false));
        // PXC control framing is shared by the connection layer and the engine.
        var frame = new io.github.lswlc33.zeehowebnext.vehiclelink.PxcWire.ControlFrame(io.github.lswlc33.zeehowebnext.vehiclelink.PxcWire.STATUS_PROBE_REQUEST, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var bytes = frame.toBytes();
        check(bytes.length == 16 + 2);
        check(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt() == io.github.lswlc33.zeehowebnext.vehiclelink.PxcWire.STATUS_PROBE_REQUEST);
        // Phone mirroring keeps the captured aspect: zeeho62 remains STRETCH for its normal
        // sources, while the explicit FIT placement centers a portrait phone frame.
        var z62 = StreamProfile.zeeho62();
        var stretched = z62.rect(1080, 2400);
        check(stretched[0] == 0f && stretched[1] == 0f && stretched[2] == 1024f && stretched[3] == 480f);
        check(java.util.Arrays.equals(stretched, z62.rect(1080, 2400, DisplayArea.FULL, StreamProfile.Scale.STRETCH)));
        var portrait = z62.rect(1080, 2400, DisplayArea.FULL, StreamProfile.Scale.FIT);
        check(near(portrait[0], 404f) && near(portrait[1], 0f) && near(portrait[2], 620f) && near(portrait[3], 480f));
        var inset = z62.rect(1080, 2400, new DisplayArea(100, 100, 40, 40), StreamProfile.Scale.FIT);
        check(near(inset[0], 422f) && near(inset[1], 40f) && near(inset[2], 602f) && near(inset[3], 440f));
        var fitDefault = new StreamProfile(1024, 480, 25, 2500000, 0, StreamProfile.Scale.FIT)
            .rect(1080, 2400, new DisplayArea(100, 100, 40, 40));
        check(java.util.Arrays.equals(inset, fitDefault));
        var landscape = z62.rect(800, 400, DisplayArea.FULL, StreamProfile.Scale.FIT);
        check(near(landscape[0], 32f) && near(landscape[1], 0f) && near(landscape[2], 992f) && near(landscape[3], 480f));
        // Phone mirroring captures at the current display orientation within the profile edge budget.
        var portraitCapture = FramePacing.captureSize(z62, 1080, 2400);
        check(portraitCapture[0] == 461 && portraitCapture[1] == 1024);
        var landscapeCapture = FramePacing.captureSize(z62, 2400, 1080);
        check(landscapeCapture[0] == 1024 && landscapeCapture[1] == 461);
        var smallCapture = FramePacing.captureSize(z62, 300, 700);
        check(smallCapture[0] == 300 && smallCapture[1] == 700);
        var landscapeFit = z62.rect(1024, 461, DisplayArea.FULL, StreamProfile.Scale.FIT);
        check(near(landscapeFit[0], 0f) && near(landscapeFit[1], 9.5f) && near(landscapeFit[2], 1024f) && near(landscapeFit[3], 470.5f));
        // Screen-capture copy accepts only full, tightly packed frames at the session size.
        byte[] copiedFrame = new byte[4 * 2 * 4];
        byte[] planeBytes = new byte[2 * 20];
        for (int capRow = 0; capRow < 2; capRow++) {
            for (int capCol = 0; capCol < 16; capCol++) planeBytes[capRow * 20 + capCol] = (byte) (capRow * 16 + capCol + 1);
            for (int pad = 16; pad < 20; pad++) planeBytes[capRow * 20 + pad] = (byte) 0x7f;
        }
        check(LocalScreenFrame.copy(ByteBuffer.wrap(planeBytes), 4, 20, 4, 2, 0, 0, 4, 2, 4, 2, copiedFrame));
        for (int capRow = 0; capRow < 2; capRow++) for (int capCol = 0; capCol < 16; capCol++)
            check(copiedFrame[capRow * 16 + capCol] == (byte) (capRow * 16 + capCol + 1));
        byte[] untouched = new byte[copiedFrame.length];
        java.util.Arrays.fill(untouched, (byte) 9);
        byte[] rejected = untouched.clone();
        // Old-orientation frame, crop, pixel stride, row stride and short buffer are all rejected without writes.
        check(!LocalScreenFrame.copy(ByteBuffer.wrap(planeBytes), 4, 20, 2, 4, 0, 0, 2, 4, 4, 2, rejected));
        check(!LocalScreenFrame.copy(ByteBuffer.wrap(planeBytes), 4, 20, 4, 2, 1, 0, 4, 2, 4, 2, rejected));
        check(!LocalScreenFrame.copy(ByteBuffer.wrap(planeBytes), 3, 20, 4, 2, 0, 0, 4, 2, 4, 2, rejected));
        check(!LocalScreenFrame.copy(ByteBuffer.wrap(planeBytes), 4, 12, 4, 2, 0, 0, 4, 2, 4, 2, rejected));
        check(!LocalScreenFrame.copy(ByteBuffer.wrap(new byte[16]), 4, 20, 4, 2, 0, 0, 4, 2, 4, 2, rejected));
        check(java.util.Arrays.equals(rejected, untouched));
        System.out.println("PASS projection engine profiles, negotiated capture, frame copy, rate fallback and PXC framing");
    }
}`);
  run(exe('javac'), ['-encoding', 'UTF-8', '--release', '17', '-d', classes,
    path.join(engine, 'StreamProfile.java'), path.join(engine, 'DisplayArea.java'),
    path.join(engine, 'ProjectionRateFallback.java'), path.join(engine, 'FramePacing.java'),
    path.join(engine, 'LocalScreenFrame.java'),
    path.join(engine, 'Target.java'), path.join(engine, 'DeviceCatalog.java'),
    path.join(vehiclelink, 'PxcWire.java'), contract]);
  run(exe('java'), ['-cp', classes, 'com.example.carwithin.ProjectionEngineContract']);
} finally {
  rmSync(temp, { recursive: true, force: true });
}
