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
    static byte[] config(int width, int height, int fps, int bitrate) {
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).putShort((short) width).putShort((short) height)
            .putInt(fps).putInt(2).putLong(0).putInt(bitrate).array();
    }
    public static void main(String[] args) throws Exception {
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
        System.out.println("PASS projection engine profiles, negotiated capture, rate fallback and PXC framing");
    }
}`);
  run(exe('javac'), ['-encoding', 'UTF-8', '--release', '17', '-d', classes,
    path.join(engine, 'StreamProfile.java'), path.join(engine, 'DisplayArea.java'),
    path.join(engine, 'ProjectionRateFallback.java'), path.join(engine, 'FramePacing.java'),
    path.join(vehiclelink, 'PxcWire.java'), contract]);
  run(exe('java'), ['-cp', classes, 'com.example.carwithin.ProjectionEngineContract']);
} finally {
  rmSync(temp, { recursive: true, force: true });
}
