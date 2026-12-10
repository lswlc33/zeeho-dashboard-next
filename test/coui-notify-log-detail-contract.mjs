// 离线执行生产 NotifyLog / AppLog。Android I/O 接口和 org.json 用本地测试替身，不联网、不读真实日志。
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { join, dirname, delimiter, isAbsolute, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { homedir, tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const sdk = process.env.ANDROID_SDK_ROOT || process.env.ANDROID_HOME || 'E:/Android/Sdk';
const android = join(sdk, 'platforms/android-37.0/android.jar');
const cache = join(process.env.GRADLE_USER_HOME || join(homedir(), '.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
const gson = process.env.NATIVE_GSON_JAR || readdirSync(cache).sort().reverse().flatMap(version =>
  readdirSync(join(cache, version)).map(hash => join(cache, version, hash, `gson-${version}.jar`))).find(existsSync);
assert.ok(gson && existsSync(gson) && existsSync(android), '需要本地 Android SDK 和 Gson，不下载依赖');

const root = dirname(dirname(fileURLToPath(import.meta.url)));
const pkg = 'io/github/lswlc33/zeehowebnext';
const source = join(root, 'app-shell/webnext/src/main/java', pkg);
const prefix = realpathSync(tmpdir());
const work = realpathSync(mkdtempSync(join(prefix, 'coui-notify-log-')));
const put = (name, text) => {
  const file = join(work, name);
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(file, text);
  return file;
};
const javaPackage = 'package io.github.lswlc33.zeehowebnext;';
const mocks = {
  ...jsonStubs,
  'android/os/Bundle.java': `package android.os; public class Bundle {
    private final java.util.Map<String,Object> values = new java.util.HashMap<>();
    public Object get(String key) { return values.get(key); }
    public void putString(String key,String value) { values.put(key,value); }
    public void putCharSequence(String key,CharSequence value) { values.put(key,value); }
  }`,
  'android/app/Notification.java': `package android.app; public class Notification {
    public static final String EXTRA_TITLE="android.title", EXTRA_TEXT="android.text", EXTRA_BIG_TEXT="android.bigText",
      EXTRA_TITLE_BIG="android.title.big", EXTRA_SUMMARY_TEXT="android.summaryText", EXTRA_SUB_TEXT="android.subText", EXTRA_TEMPLATE="android.template";
    public android.os.Bundle extras = new android.os.Bundle();
    public String getChannelId() { return "synthetic-channel"; }
  }`,
  'android/content/SharedPreferences.java': `package android.content;
    public class SharedPreferences {
      private final java.util.Map<String,Long> values = new java.util.HashMap<>();
      public synchronized long getLong(String key,long fallback) { return values.getOrDefault(key,fallback); }
      public Editor edit() { return new Editor(); }
      public class Editor {
        private final java.util.Map<String,Long> changes = new java.util.HashMap<>();
        public Editor putLong(String key,long value) { changes.put(key,value); return this; }
        public void apply() { synchronized(SharedPreferences.this) { values.putAll(changes); } }
        public boolean commit() { apply(); return true; }
      }
    }`,
  'android/content/Context.java': `package android.content;
    public class Context {
      private final java.io.File dir;
      private static final java.util.Map<String,SharedPreferences> preferences = new java.util.HashMap<>();
      public SharedPreferences getSharedPreferences(String name,int mode) {
        synchronized(preferences) { return preferences.computeIfAbsent(dir.getAbsolutePath()+"/"+name,key->new SharedPreferences()); }
      }
      public Context(java.io.File dir) { this.dir=dir; }
      public Context getApplicationContext() { return this; }
      public java.io.File getFilesDir() { return dir; }
      public String getString(int id) { return "fixture:"+id; }
      public String getString(int id, Object... args) { return getString(id)+":"+args[0]; }
    }`,
  'android/system/Os.java': `package android.system;
    public class Os { public static void rename(String from,String to) throws java.io.IOException {
      java.nio.file.Files.move(java.nio.file.Path.of(from),java.nio.file.Path.of(to),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    } }`,
  'android/util/JsonToken.java': 'package android.util; public enum JsonToken { END_DOCUMENT, OTHER }',
  'android/util/JsonReader.java': `package android.util;
    public class JsonReader implements java.io.Closeable {
      private final com.google.gson.stream.JsonReader reader;
      public JsonReader(java.io.Reader input) { reader=new com.google.gson.stream.JsonReader(input); }
      public void setLenient(boolean value) { reader.setLenient(value); }
      public void beginArray() throws java.io.IOException { reader.beginArray(); }
      public void beginObject() throws java.io.IOException { reader.beginObject(); }
      public void endArray() throws java.io.IOException { reader.endArray(); }
      public void endObject() throws java.io.IOException { reader.endObject(); }
      public boolean hasNext() throws java.io.IOException { return reader.hasNext(); }
      public String nextName() throws java.io.IOException { return reader.nextName(); }
      public void skipValue() throws java.io.IOException { reader.skipValue(); }
      public JsonToken peek() throws java.io.IOException { return reader.peek().name().equals("END_DOCUMENT") ? JsonToken.END_DOCUMENT : JsonToken.OTHER; }
      public void close() throws java.io.IOException { reader.close(); }
    }`,
  [`${pkg}/R.java`]: `${javaPackage} final class R { static final class string { static final int cn_history_monitor=1, cn_history_merged=2; } }`,
  [`${pkg}/PanelStore.java`]: `${javaPackage} final class PanelStore {
    static String get(android.content.Context c,String k) { return null; } }`,
  [`${pkg}/LocalStorageJobs.java`]: `${javaPackage} final class LocalStorageJobs {
    static void redactLegacyDiag(android.content.Context c) {} static void clearLegacyDiag(android.content.Context c) {} }`,
  [`${pkg}/NativeStore.java`]: `${javaPackage} import android.content.Context;
    final class NativeStore {
      static class Session { String accountId="synthetic-user", token="fixture-current-token", vehicleToken="fixture-vehicle-token"; }
       static Session receiptSnapshot() { return new Session(); }
      static Session snapshot(Context c) { return new Session(); }
      static AppLog.Scope journalScope(Context c,Session s,String src) { return AppLog.scope(c,s,src); }
      static void journal(AppLog.Scope s,String k,String t,String p,String l,String d) { AppLog.event(s,k,t,p,l,d); }
    }`,
};
for (const name of ['CaptureLog', 'InductiveDiagnostics']) {
  mocks[`${pkg}/${name}.java`] = `${javaPackage} final class ${name} {
    static void clearAppLogDiagnostics(android.content.Context c) {} }`;
}
mocks[`${pkg}/cast/CastService.java`] = `package io.github.lswlc33.zeehowebnext.cast;
  public final class CastService { public static void clearAppLogDiagnostics() {} }`;

function run(name, args) {
  const result = spawnSync(join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : '')),
    args, { encoding: 'utf8', timeout: 60_000 });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status, 0, name);
}
try {
  const classes = join(work, 'classes');
  const fixtures = join(work, 'fixtures');
  mkdirSync(fixtures);
  run('javac', ['-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '-encoding', 'UTF-8', '-cp', [gson, android].join(delimiter), '-d', classes,
    ...Object.entries(mocks).map(([file, contents]) => put(file, contents)),
    join(source, 'AppLog.java'), join(source, 'NotifyLog.java'), join(source, 'NotificationHistoryPolicy.java'),
    join(source, 'AppNotificationHistory.java'), join(root, 'test/CouiNotifyLogDetailContract.java')]);
  run('java', ['-Dfile.encoding=UTF-8', '-cp', [classes, gson].join(delimiter),
    'io.github.lswlc33.zeehowebnext.CouiNotifyLogDetailContract', fixtures]);
} finally {
  const owned = relative(prefix, realpathSync(work));
  assert.ok(!isAbsolute(owned) && /^coui-notify-log-[\w-]+$/.test(owned));
  rmSync(work, { recursive: true, force: true });
}
