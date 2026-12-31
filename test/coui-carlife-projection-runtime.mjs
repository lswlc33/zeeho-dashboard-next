import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readdirSync, existsSync, rmSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

const root = process.cwd();
const source = path.join(root, 'app-shell/webnext/src/main/java/com/example/carwithin');
const temp = mkdtempSync(path.join(tmpdir(), 'carlife-projection-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const exe = name => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', name) : name;
function run(command, args) {
    const result = spawnSync(command, args, { encoding: 'utf8', timeout: 90000 });
    assert.equal(result.status, 0, result.stderr || String(result.error));
    if (result.stdout) process.stdout.write(result.stdout);
}
function jars(dir) {
    if (!existsSync(dir)) return [];
    return readdirSync(dir, { withFileTypes: true }).flatMap(entry => entry.isDirectory()
        ? jars(path.join(dir, entry.name)) : entry.name.endsWith('.jar') ? [path.join(dir, entry.name)] : []);
}
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function dependency(group, name) {
    const found = jars(path.join(cache, group, name)).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }));
    assert.ok(found.length, `Missing cached ${name}`);
    return found[0];
}
try {
    const contract = path.join(temp, 'ProjectionContract.java');
    writeFileSync(contract, `package com.example.carwithin;
import java.nio.*;
public class ProjectionContract {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static byte[] config(int width, int height, int fps, int bitrate) {
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).putShort((short)width).putShort((short)height)
            .putInt(fps).putInt(2).putLong(0).putInt(bitrate).array();
    }
    public static void main(String[] args) {
        var high = StreamProfile.zeehoAe5i().withBitrate(6291456);
        var full = high.forZeehoCapture(config(1024,600,60,6291456),60);
        check(full.width()==1024 && full.height()==600 && full.fps()==60 && full.bitrate()==6291456);
        var original = high.forZeehoCapture(config(1024,488,60,6291456),60);
        check(original.height()==488 && original.fps()==60);
        check(high.forZeehoCapture(config(1024,488,0,2097152),60).fps()==60);
        check(high.forZeehoCapture(config(1024,488,0,2097152),30).fps()==30);
        check(high.forZeehoCapture(config(1024,488,0,2097152),25).fps()==25);
        var fallback = new ProjectionRateFallback(60);
        check(fallback.fps()==60 && fallback.downgrade(false) && fallback.fps()==30);
        check(!fallback.downgrade(false));
        var stopped = new ProjectionRateFallback(60);
        check(!stopped.downgrade(true) && stopped.fps()==60);
        check(!new ProjectionRateFallback(30).downgrade(false));
        var attempts = new java.util.ArrayList<Integer>();
        int[] notices = {0};
        new ProjectionRateFallback(60).run(() -> false, fps -> { attempts.add(fps); return fps; }, () -> notices[0]++);
        check(attempts.equals(java.util.List.of(60,30)) && notices[0]==1);
        attempts.clear();
        boolean[] cancel = {false};
        new ProjectionRateFallback(60).run(() -> cancel[0], fps -> { attempts.add(fps); cancel[0]=true; return fps; }, () -> notices[0]++);
        check(attempts.equals(java.util.List.of(60)) && notices[0]==1);
        attempts.clear();
        new ProjectionRateFallback(60).run(() -> true, fps -> { attempts.add(fps); return fps; }, () -> notices[0]++);
        check(attempts.isEmpty());
        new ProjectionRateFallback(60).run(() -> false, fps -> { attempts.add(fps); return 0; }, () -> notices[0]++);
        check(attempts.equals(java.util.List.of(60)) && notices[0]==1);
        var old = high.forZeehoCapture(config(1024,488,25,2097152),60);
        check(old.height()==488 && old.fps()==25 && old.bitrate()==2097152);
        check(high.forZeehoCapture(config(1024,600,60,6291456),20).fps()==20);
        check(StreamProfile.zeehoAe5i().forZeehoCapture(config(1024,600,60,6291456),60).bitrate()==3750000);
        check(high.forZeehoCapture(new byte[31],60)==high);
        var ae4 = StreamProfile.zeehoAe4i().forZeehoCapture(config(1024,488,25,2097152),60);
        check(ae4.width()==2048 && ae4.height()==968 && ae4.bitrate()==8000000);
        var se = StreamProfile.zeehoSePlus();
        check(se.forZeehoCapture(config(1024,488,60,6291456),60)==se);
        try { high.forZeehoCapture(config(4000,4000,60,6291456),60); throw new AssertionError(); }
        catch (IllegalArgumentException expected) {}
        System.out.println("PASS CarLife negotiated dimensions, 60 FPS, quality cap and legacy fallback");
    }
}`);
    run(exe('javac'), ['-d', classes, path.join(source, 'StreamProfile.java'), path.join(source, 'DisplayArea.java'), path.join(source, 'ProjectionRateFallback.java'), contract]);
    run(exe('java'), ['-cp', classes, 'com.example.carwithin.ProjectionContract']);
    const std = dependency('org.jetbrains.kotlin', 'kotlin-stdlib');
    const compiler = [dependency('org.jetbrains.kotlin', 'kotlin-compiler-embeddable'), std,
        dependency('org.jetbrains.kotlin', 'kotlin-script-runtime'), dependency('org.jetbrains.kotlin', 'kotlin-reflect'),
        dependency('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'), dependency('org.jetbrains', 'annotations')].join(path.delimiter);
    const keyContract = path.join(temp, 'KeysContract.kt');
    writeFileSync(keyContract, `package com.example.carwithin
fun main() {
    fun size(profile: StreamProfile, area: DisplayArea = DisplayArea.FULL) = AmapSize.forProfile(profile, area)
    val standard = size(StreamProfile.zeeho62())
    check(standard == AmapSize(1024, 480) && standard.aspectRatio > 16f / 9f)
    check(size(StreamProfile.zeehoAe5i()) == AmapSize(1024, 600))
    check(size(StreamProfile.zeehoAe4i()) == AmapSize(1024, 484))
    check(size(StreamProfile.zeehoAe3()) == AmapSize(1024, 493))
    check(size(StreamProfile.zeehoSePlus()) == AmapSize(800, 480))
    check(size(StreamProfile.zeehoAe2()) == standard)
    val margins = DisplayArea(80, 20, 30, 50)
    for (rotation in listOf(0, 90, 180, 270)) {
        val profile = StreamProfile(1024, 480, 25, 2500000, rotation, StreamProfile.Scale.FIT)
        val map = size(profile, margins)
        check(map == if (rotation % 180 == 0) AmapSize(924, 400) else AmapSize(400, 924))
        check(profile.rect(map.width, map.height, margins).contentEquals(floatArrayOf(80f, 30f, 1004f, 430f)))
    }
    val config = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putShort(1024).putShort(488).putInt(25).array()
    val negotiated = StreamProfile.zeehoAe5i().forZeehoCapture(config, 25)
    check(size(negotiated) == AmapSize(1024, 488))
    check(size(negotiated, DisplayArea(0, 0, 200, 0)) == size(negotiated))
    check(standard.fit(512, 240, ::listOf) == listOf(0f, 0f, 512f, 240f))
    check(standard.fit(1920, 1080, ::listOf) == listOf(0f, 90f, 1920f, 990f))
    check(standard.fit(2400, 960, ::listOf) == listOf(176f, 0f, 2224f, 960f))
    println("PASS AMap display size, margins, rotation, negotiation and preview/touch FIT")

    val pending = mutableListOf<Runnable>()
    val sent = mutableListOf<CarLifeKeyAction>()
    var exits = 0
    val keys = CarLifeKeys({ task, _ -> pending.add(task) }, { pending.remove(it) }, { it.defaultAction }, { sent.add(it) }, { exits++ })
    keys.handle(0x2012, 1, 0)
    check(sent.isEmpty())
    keys.handle(0x2012, 0, 10)
    check(sent == listOf(CarLifeKeyAction.BACK) && exits == 0 && pending.isEmpty())
    sent.clear()
    keys.handle(0x2012, 1, 100)
    pending.toList().forEach { it.run() }
    keys.handle(0x2012, 0, 800)
    check(exits == 1 && sent.isEmpty())
    pending.clear()
    keys.handle(0x2012, 1, 900)
    keys.reset()
    check(pending.isEmpty())
    println("PASS CarLife firmware back key short press, hold and cancellation")
}`);
    run(exe('java'), ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
        '-jvm-target', '17', '-classpath', [classes, std].join(path.delimiter), '-d', classes,
        path.join(source, 'CarLifeKeys.kt'), path.join(source, 'AmapSize.kt'), keyContract]);
    run(exe('java'), ['-cp', [classes, std].join(path.delimiter), 'com.example.carwithin.KeysContractKt']);
} finally {
    rmSync(temp, { recursive: true, force: true });
}
