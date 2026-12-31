// Offline JVM execution of the production store with synthetic preferences/files only.
// Uses cached Kotlin compiler jars; no Gradle, Android SDK, network, or device tasks.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHomeWallpaperStore.kt');
assert.ok(existsSync(source), 'Production home wallpaper store is required: ' + source);
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const base = path.join(cache, group, artifact);
  if (existsSync(base)) {
    const versions = version ? [version] : readdirSync(base).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }));
    for (const candidate of versions) {
      const directory = path.join(base, candidate);
      if (!existsSync(directory)) continue;
      for (const hash of readdirSync(directory)) {
        const file = path.join(directory, hash, artifact + '-' + candidate + '.jar');
        if (existsSync(file)) return file;
      }
    }
  }
  throw Error('Missing cached dependency (offline only): ' + group + ':' + artifact + (version ? ':' + version : ''));
}
const executable = name => process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
const java = executable('java');
const javac = executable('javac');
if (process.env.JAVA_HOME) for (const executable of [java, javac]) assert.ok(existsSync(executable), 'Missing JDK executable: ' + executable);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [
  jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'),
  jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.11.0'),
].join(path.delimiter);
function run(executable, args) {
  const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 60000, maxBuffer: 4 * 1024 * 1024, windowsHide: true });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.error) throw result.error;
  if (result.status !== 0) throw Error(result.stderr || 'Process exited with status ' + result.status);
}

const fixtures = {
  'android/content/SharedPreferences.java': String.raw`package android.content;
import java.util.Map;
public interface SharedPreferences {
    Map<String, ?> getAll();
    String getString(String key, String fallback);
    float getFloat(String key, float fallback);
    boolean getBoolean(String key, boolean fallback);
    long getLong(String key, long fallback);
    boolean contains(String key);
    Editor edit();
    interface Editor {
        Editor putString(String key, String value);
        Editor putFloat(String key, float value);
        Editor putBoolean(String key, boolean value);
        Editor putLong(String key, long value);
        Editor remove(String key);
        Editor clear();
        void apply();
        boolean commit();
    }
}`,
  'android/content/MemoryPreferences.java': String.raw`package android.content;
import java.util.LinkedHashMap;
import java.util.Map;
public final class MemoryPreferences implements SharedPreferences {
    private final Map<String, Object> values = new LinkedHashMap<>();
    public int editCalls;
    public int applyCalls;
    public int commitCalls;
    public void seed(String key, Object value) { values.put(key, value); }
    public Map<String, ?> getAll() { return new LinkedHashMap<>(values); }
    public String getString(String key, String fallback) { return (String) values.getOrDefault(key, fallback); }
    public float getFloat(String key, float fallback) { return (Float) values.getOrDefault(key, fallback); }
    public boolean getBoolean(String key, boolean fallback) { return (Boolean) values.getOrDefault(key, fallback); }
    public long getLong(String key, long fallback) { return (Long) values.getOrDefault(key, fallback); }
    public boolean contains(String key) { return values.containsKey(key); }
    public Editor edit() { editCalls++; return new MemoryEditor(); }
    private final class MemoryEditor implements Editor {
        private final Map<String, Object> pending = new LinkedHashMap<>();
        private boolean clear;
        public Editor putString(String key, String value) { pending.put(key, value); return this; }
        public Editor putFloat(String key, float value) { pending.put(key, value); return this; }
        public Editor putBoolean(String key, boolean value) { pending.put(key, value); return this; }
        public Editor putLong(String key, long value) { pending.put(key, value); return this; }
        public Editor remove(String key) { pending.put(key, null); return this; }
        public Editor clear() { clear = true; return this; }
        private void publish() {
            if (clear) values.clear();
            for (Map.Entry<String, Object> entry : pending.entrySet()) {
                if (entry.getValue() == null) values.remove(entry.getKey());
                else values.put(entry.getKey(), entry.getValue());
            }
        }
        public void apply() { applyCalls++; publish(); }
        public boolean commit() { commitCalls++; publish(); return true; }
    }
}`,
  'android/content/Context.java': String.raw`package android.content;
import java.io.File;
public final class Context {
    public static final int MODE_PRIVATE = 0;
    private final File filesDir;
    private final MemoryPreferences preferences;
    public Context(File filesDir, MemoryPreferences preferences) { this.filesDir = filesDir; this.preferences = preferences; }
    public File getFilesDir() { return filesDir; }
    public Context getApplicationContext() { return this; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        if (!"coui_ui".equals(name) || mode != MODE_PRIVATE) throw new AssertionError("Unexpected preference file or mode");
        return preferences;
    }
}`,
  'CouiHomeWallpaperContract.kt': String.raw`package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.MemoryPreferences
import java.io.File

private var checks = 0
private var scenarios = 0
private fun verify(value: Boolean, message: String) {
    checks++
    check(value) { message }
}
private fun scenario(name: String, block: () -> Unit) {
    try { block() } catch (failure: Throwable) { throw AssertionError("Scenario failed: " + name, failure) }
    scenarios++
}
private class Fixture(root: File, name: String, seed: Map<String, Any> = emptyMap()) {
    val files = File(root, name).apply { check(mkdirs()) }
    val prefs = MemoryPreferences().apply { seed.forEach { (key, value) -> seed(key, value) } }
    val context = Context(files, prefs)
    fun image(): File = File(files, HOME_WALLPAPER_FILENAME).apply { writeBytes(byteArrayOf(67, 79, 85, 73, 1, 2, 3)) }
    fun load(): CouiHomeWallpaperSurfaceConfig {
        val before = prefs.all
        val calls = listOf(prefs.editCalls, prefs.applyCalls, prefs.commitCalls)
        val config = CouiHomeWallpaperStore.load(context)
        verify(prefs.all == before, "load must leave all stored preference values unchanged")
        verify(listOf(prefs.editCalls, prefs.applyCalls, prefs.commitCalls) == calls, "load must not edit/apply/commit preferences")
        return config
    }
    fun resolved(): File? {
        val before = prefs.all
        val calls = listOf(prefs.editCalls, prefs.applyCalls, prefs.commitCalls)
        val result = CouiHomeWallpaperStore.imageFile(context)
        verify(prefs.all == before && listOf(prefs.editCalls, prefs.applyCalls, prefs.commitCalls) == calls,
            "imageFile must be read-only")
        return result
    }
}

fun main(args: Array<String>) {
    val root = File(args.single()).apply { check(mkdirs()) }
    scenario("stable constants and config defaults") {
        verify(HOME_WALLPAPER_ENABLED_KEY == "home_wallpaper_enabled", "enabled key")
        verify(HOME_WALLPAPER_FILENAME_KEY == "home_wallpaper_filename", "filename key")
        verify(HOME_WALLPAPER_FILENAME == "home_wallpaper_image", "fixed image filename")
        verify(HOME_WALLPAPER_REVISION_KEY == "home_wallpaper_revision", "image revision key")
        verify(HOME_SURFACE_ALPHA_KEY == "home_surface_alpha", "alpha key")
        verify(HOME_SURFACE_BLUR_KEY == "home_surface_blur", "blur key")
        val config = CouiHomeWallpaperSurfaceConfig()
        verify(config.alpha == 1f && !config.blur && !config.enabled, "new config uses opaque, unblurred, disabled defaults")
    }
    scenario("fresh installation") {
        val f = Fixture(root, "fresh")
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(1f, false, false), "fresh installation defaults off")
        verify(f.resolved() == null, "fresh installation has no image")
        verify(f.prefs.all.isEmpty(), "reading fresh installation must not persist defaults")
    }
    scenario("legacy valid image enables without migration writes") {
        val f = Fixture(root, "legacy-image", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_SURFACE_ALPHA_KEY to 0.36f, HOME_SURFACE_BLUR_KEY to true))
        val image = f.image()
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(0.36f, true, true), "legacy referenced image defaults on and keeps styles")
        verify(f.resolved() == image && image.isFile, "recognized regular image resolves")
        verify(!f.prefs.contains(HOME_WALLPAPER_ENABLED_KEY), "legacy read must not write an enabled migration")
    }
    scenario("legacy stale styles without image stay disabled") {
        val f = Fixture(root, "legacy-styles", mapOf(HOME_SURFACE_ALPHA_KEY to 0.19f, HOME_SURFACE_BLUR_KEY to true))
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(0.19f, true, false), "stale alpha and blur do not imply enabled")
        verify(f.resolved() == null, "legacy style-only install has no image")
    }
    scenario("explicit off overrides a valid image") {
        val f = Fixture(root, "explicit-off", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_WALLPAPER_ENABLED_KEY to false, HOME_SURFACE_ALPHA_KEY to 0.42f, HOME_SURFACE_BLUR_KEY to true))
        val image = f.image()
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(0.42f, true, false), "explicit off overrides legacy image fallback")
        verify(f.resolved() == image, "disabled wallpaper image remains available for re-enabling")
    }
    scenario("off then on round trip retains image and all other preferences") {
        val f = Fixture(root, "round-trip", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_WALLPAPER_REVISION_KEY to 73L, "synthetic_unrelated" to "keep"))
        val image = f.image()
        val bytes = image.readBytes()
        val on = CouiHomeWallpaperSurfaceConfig(0.27f, true, true)
        CouiHomeWallpaperStore.save(f.context, on)
        verify(f.load() == on, "save persists enabled, alpha, and blur")
        verify(f.prefs.getBoolean(HOME_WALLPAPER_ENABLED_KEY, false), "enabled value is persisted explicitly")
        val off = on.copy(enabled = false)
        CouiHomeWallpaperStore.save(f.context, off)
        verify(f.load() == off && !f.prefs.getBoolean(HOME_WALLPAPER_ENABLED_KEY, true), "off persists without resetting styles")
        verify(f.resolved() == image && image.readBytes().contentEquals(bytes), "off keeps image path and bytes")
        verify(f.prefs.getString(HOME_WALLPAPER_FILENAME_KEY, null) == HOME_WALLPAPER_FILENAME, "off keeps image preference")
        verify(f.prefs.getLong(HOME_WALLPAPER_REVISION_KEY, -1) == 73L, "save keeps image revision")
        verify(f.prefs.getString("synthetic_unrelated", null) == "keep", "save keeps unrelated preference")
        CouiHomeWallpaperStore.save(f.context, f.load().copy(enabled = true))
        verify(f.load() == on, "on restores the same alpha and blur")
        verify(f.resolved() == image && image.readBytes().contentEquals(bytes), "on reuses unchanged image")
        verify(f.prefs.all == mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_WALLPAPER_REVISION_KEY to 73L, "synthetic_unrelated" to "keep",
            HOME_WALLPAPER_ENABLED_KEY to true, HOME_SURFACE_ALPHA_KEY to 0.27f, HOME_SURFACE_BLUR_KEY to true),
            "save changes only enabled, alpha, and blur")
    }
    scenario("removing filename leaves explicit enabled true") {
        val f = Fixture(root, "remove-name", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_WALLPAPER_ENABLED_KEY to true, HOME_SURFACE_ALPHA_KEY to 0.61f, HOME_SURFACE_BLUR_KEY to true))
        val image = f.image()
        CouiHomeWallpaperStore.removeImage(f.context, f.load().enabled)
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(0.61f, true, true), "explicit enabled survives missing filename")
        verify(f.resolved() == null, "an unreferenced physical image does not resolve")
        verify(image.isFile, "removing filename does not delete image bytes")
    }
    scenario("removing legacy image persists its inferred enabled state") {
        val f = Fixture(root, "remove-legacy", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_SURFACE_ALPHA_KEY to 0.61f, HOME_SURFACE_BLUR_KEY to true))
        val image = f.image()
        val legacy = f.load()
        verify(legacy.enabled && !f.prefs.contains(HOME_WALLPAPER_ENABLED_KEY), "legacy image infers enabled before removal")
        CouiHomeWallpaperStore.removeImage(f.context, legacy.enabled)
        verify(f.load() == legacy, "removal keeps the displayed enabled state across reopening")
        verify(f.resolved() == null, "removed legacy image no longer resolves")
        verify(f.prefs.getBoolean(HOME_WALLPAPER_ENABLED_KEY, false), "removal records inferred enabled explicitly")
        verify(image.isFile, "unreferenced bytes do not affect the wallpaper")
    }
    scenario("unreferenced existing image does not enable legacy install") {
        val f = Fixture(root, "unreferenced")
        f.image()
        verify(!f.load().enabled && f.resolved() == null, "physical image requires recognized filename preference")
    }
    scenario("invalid names and traversal never resolve existing files") {
        val f = Fixture(root, "invalid-name")
        f.image()
        File(f.files, "other_image").writeText("synthetic")
        val nested = File(f.files, "nested").apply { check(mkdir()) }
        File(nested, HOME_WALLPAPER_FILENAME).writeText("synthetic")
        val outside = File(root, HOME_WALLPAPER_FILENAME).apply { writeText("synthetic") }
        val invalid = listOf("", "other_image", "../" + HOME_WALLPAPER_FILENAME,
            "..\\" + HOME_WALLPAPER_FILENAME, "./" + HOME_WALLPAPER_FILENAME,
            "nested/" + HOME_WALLPAPER_FILENAME, outside.absolutePath, HOME_WALLPAPER_FILENAME + ".png")
        for (name in invalid) {
            f.prefs.edit().putString(HOME_WALLPAPER_FILENAME_KEY, name).remove(HOME_WALLPAPER_ENABLED_KEY).apply()
            verify(f.resolved() == null && !f.load().enabled, "invalid filename is not a legacy image: " + name)
            f.prefs.edit().putBoolean(HOME_WALLPAPER_ENABLED_KEY, true).apply()
            verify(f.resolved() == null && f.load().enabled, "explicit enabled remains independent of rejected filename")
        }
    }
    scenario("recognized filename whose image is missing") {
        val f = Fixture(root, "missing-image", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME,
            HOME_SURFACE_ALPHA_KEY to 0.12f, HOME_SURFACE_BLUR_KEY to true))
        verify(f.resolved() == null, "missing recognized file does not resolve")
        verify(f.load() == CouiHomeWallpaperSurfaceConfig(0.12f, true, false), "missing legacy file defaults disabled, keeping styles")
        f.prefs.edit().putBoolean(HOME_WALLPAPER_ENABLED_KEY, true).apply()
        verify(f.load().enabled && f.resolved() == null, "explicit enabled survives a missing image")
    }
    scenario("directory is not a regular image file") {
        val f = Fixture(root, "directory-image", mapOf(HOME_WALLPAPER_FILENAME_KEY to HOME_WALLPAPER_FILENAME))
        check(File(f.files, HOME_WALLPAPER_FILENAME).mkdir())
        verify(f.resolved() == null && !f.load().enabled, "directory must not activate legacy wallpaper")
    }
    scenario("load clamps alpha without writing clamped value") {
        val f = Fixture(root, "load-clamp", mapOf(HOME_WALLPAPER_ENABLED_KEY to true, HOME_SURFACE_BLUR_KEY to true))
        for ((input, expected) in listOf(-2f to 0f, 3f to 1f, 0f to 0f, 1f to 1f, 0.38f to 0.38f,
            Float.NEGATIVE_INFINITY to 0f, Float.POSITIVE_INFINITY to 1f)) {
            f.prefs.seed(HOME_SURFACE_ALPHA_KEY, input)
            verify(f.load() == CouiHomeWallpaperSurfaceConfig(expected, true, true), "load clamps alpha: " + input)
            verify(f.prefs.getFloat(HOME_SURFACE_ALPHA_KEY, -99f) == input, "load does not persist clamped alpha")
        }
    }
    scenario("save persists clamped alpha with enabled and blur") {
        val f = Fixture(root, "save-clamp")
        for ((index, values) in listOf(-2f to 0f, 3f to 1f, 0f to 0f, 1f to 1f, 0.38f to 0.38f,
            Float.NEGATIVE_INFINITY to 0f, Float.POSITIVE_INFINITY to 1f).withIndex()) {
            val (input, expected) = values
            val enabled = index % 2 == 0
            val blur = index % 2 != 0
            CouiHomeWallpaperStore.save(f.context, CouiHomeWallpaperSurfaceConfig(input, blur, enabled))
            verify(f.prefs.getFloat(HOME_SURFACE_ALPHA_KEY, -99f) == expected, "save persists clamped alpha: " + input)
            verify(f.load() == CouiHomeWallpaperSurfaceConfig(expected, blur, enabled), "save round trip includes style and enabled")
            verify(f.prefs.contains(HOME_WALLPAPER_ENABLED_KEY), "save always writes explicit enabled")
        }
    }
    println("Home wallpaper store JVM contracts: " + scenarios + " scenarios, " + checks + " checks passed (synthetic, offline)")
}
`,
};

const temp = mkdtempSync(path.join(tmpdir(), 'coui-home-wallpaper-contract-'));
try {
  const classes = path.join(temp, 'classes');
  mkdirSync(classes);
  const staged = Object.entries(fixtures).map(([name, text]) => {
    const file = path.join(temp, name);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, text);
    return file;
  });
  run(javac, ['-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '--release', '17', '-d', classes, ...staged.filter(file => file.endsWith('.java'))]);
  const classpath = [classes, std, annotations].join(path.delimiter);
  run(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', classes,
    source, ...staged.filter(file => file.endsWith('.kt'))]);
  run(java, ['-Dfile.encoding=UTF-8', '-cp', classpath, 'io.github.lswlc33.zeehowebnext.CouiHomeWallpaperContractKt', path.join(temp, 'synthetic-files')]);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
