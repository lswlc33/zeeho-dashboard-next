// 离线运行完整生产 MonitorService / UpdateChecker / DialogCoordinator，仅替换 Android 与外部边界。
// 需要本机 JDK 21 和已缓存 Gson；无 Gradle、ADB、网络、真实账号或仓库内构建输出。
// node test/run-coui-runtime-regressions.mjs [--group monitor|updates]
// COUI_RUNTIME_SOURCE_DIR 可指向旧版 Java 源码目录，用于验证回归能检出修复前的问题。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import { applyCiUpdateStubs } from './CiUpdateTestStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = process.env.COUI_RUNTIME_SOURCE_DIR || path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const group = process.argv.length === 2 ? 'all' : process.argv[2] === '--group' ? process.argv[3] : '';
assert.ok(['all', 'monitor', 'updates'].includes(group), '用法：node test/run-coui-runtime-regressions.mjs [--group monitor|updates]');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const suffix = process.platform === 'win32' ? '.exe' : '';
const java = path.join(javaHome, 'bin', 'java' + suffix), javac = path.join(javaHome, 'bin', 'javac' + suffix);
for (const executable of [java, javac]) assert.ok(existsSync(executable), '缺少本机 JDK：' + executable);
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
let gson;
for (const version of readdirSync(cache).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
  for (const hash of readdirSync(path.join(cache, version))) {
    const candidate = path.join(cache, version, hash, 'gson-' + version + '.jar');
    if (existsSync(candidate)) { gson = candidate; break; }
  }
  if (gson) break;
}
assert.ok(gson, '需要已缓存的 Gson；测试不会下载依赖');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-runtime-regressions-'));
const classes = path.join(temp, 'classes');
const sources = [];
function put(relative, text) {
  const file = path.join(temp, relative);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text);
  sources.push(file);
}
function run(executable, args) {
  const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 30_000, maxBuffer: 2 * 1024 * 1024 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.error) throw result.error;
  if (result.status !== 0) throw Error(result.stderr || '退出码 ' + result.status);
}
const stubs = {
  "org/json/JSONException.java": String.raw`package org.json; public class JSONException extends RuntimeException { public JSONException(String message){super(message);} public JSONException(Throwable cause){super(cause);} }`,
  "android/content/SharedPreferences.java": String.raw`package android.content;
import java.util.*;
public class SharedPreferences {
    private final Map<String,Object> values = new HashMap<>();
    public synchronized String getString(String key,String fallback) { return (String)values.getOrDefault(key,fallback); }
    public synchronized long getLong(String key,long fallback) { return (Long)values.getOrDefault(key,fallback); }
    public Editor edit() { return new Editor(); }
    public class Editor {
        private final Map<String,Object> changes = new HashMap<>();
        public Editor putString(String key,String value) { changes.put(key,value); return this; }
        public Editor putLong(String key,long value) { changes.put(key,value); return this; }
        public Editor remove(String key) { changes.put(key,null); return this; }
        public boolean commit() { apply(); return true; }
        public void apply() { synchronized(SharedPreferences.this) { for (var entry:changes.entrySet()) {
            if(entry.getValue()==null) values.remove(entry.getKey()); else values.put(entry.getKey(),entry.getValue());
        } } }
    }
}`,
  "android/content/Context.java": String.raw`package android.content;
import java.io.File;
import java.util.*;
public class Context {
    public static final int MODE_PRIVATE=0;
    public static final String CLIPBOARD_SERVICE="clipboard",POWER_SERVICE="power",ALARM_SERVICE="alarm";
    private static final Map<String,SharedPreferences> PREFS=new HashMap<>();
    public Context getApplicationContext() { return this; }
    public SharedPreferences getSharedPreferences(String name,int flags) { return PREFS.computeIfAbsent(name,k->new SharedPreferences()); }
    public static void clearPreferences() { PREFS.clear(); }
    public String getPackageName() { return "io.github.lswlc33.zeehocoui"; }
    public android.content.pm.PackageManager getPackageManager() { return new android.content.pm.PackageManager(); }
    public String getString(int id,Object...args) { return "fixture-string-"+id; }
    public File getCacheDir() { return new File(System.getProperty("java.io.tmpdir")); }
    public Object getSystemService(String name) {
        // 采样修复（唤醒锁 / 采样闹钟）要过这两个服务；其余仍返回剪贴板桩，
        // 让"拿错服务类型"这类问题在回归里照样暴露（强转失败由调用方兜住）。
        if (POWER_SERVICE.equals(name)) return new android.os.PowerManager();
        if (ALARM_SERVICE.equals(name)) return new android.app.AlarmManager();
        return new ClipboardManager();
    }
    public void startForegroundService(Intent intent) {}
    public void startService(Intent intent) {}
    public void stopService(Intent intent) {}
    public void startActivity(Intent intent) { throw new AssertionError("回归不得启动安装器或外部应用"); }
}`,
  "android/content/Intent.java": String.raw`package android.content;
public class Intent {
    public static final String ACTION_VIEW="view";
    public static final int FLAG_GRANT_READ_URI_PERMISSION=1,FLAG_ACTIVITY_NEW_TASK=2;
    private String action;
    public Intent(Context context,Class<?> type) {}
    public Intent(String action) { this.action=action; }
    public Intent(String action,android.net.Uri uri) { this.action=action; }
    public Intent setAction(String action) { this.action=action; return this; }
    public Intent setClassName(Context context,String className) { return this; }
    public String getAction() { return action; }
    public Intent setDataAndType(android.net.Uri uri,String mime) { return this; }
    public Intent addFlags(int flags) { return this; }
    public void setClipData(ClipData data) {}
}`,
  "android/content/DialogInterface.java": String.raw`package android.content;
public interface DialogInterface {
    int BUTTON_POSITIVE=-1, BUTTON_NEGATIVE=-2;
    void dismiss();
    interface OnClickListener { void onClick(DialogInterface dialog,int which); }
    interface OnDismissListener { void onDismiss(DialogInterface dialog); }
    interface OnCancelListener { void onCancel(DialogInterface dialog); }
}`,
  "android/content/ClipData.java": String.raw`package android.content;
public class ClipData {
    public static ClipData newPlainText(String label,String text) { return new ClipData(); }
    public static ClipData newRawUri(String label,android.net.Uri uri) { return new ClipData(); }
}`,
  "android/content/ClipboardManager.java": String.raw`package android.content; public class ClipboardManager { public void setPrimaryClip(ClipData data) {} }`,
  // 唤醒锁：采样只在车开机/充电时持有一把带租约的 PARTIAL_WAKE_LOCK。
  "android/os/PowerManager.java": String.raw`package android.os;
public class PowerManager {
    public static final int PARTIAL_WAKE_LOCK=1;
    public WakeLock newWakeLock(int level,String tag) { return new WakeLock(); }
    public static class WakeLock {
        public static int acquires,releases;
        private boolean held; private long lease;
        public void setReferenceCounted(boolean value) {}
        public void acquire(long timeout) { held=true; lease=timeout; acquires++; }
        public boolean isHeld() { return held; }
        public void release() { held=false; releases++; }
    }
}`,
  // 采样闹钟：exact 受权限影响，桩恒为可用，便于断言走的是 exact 分支。
  "android/app/AlarmManager.java": String.raw`package android.app;
public class AlarmManager {
    public static final int RTC_WAKEUP=0;
    public static int exactIdle,scheduled,cancelled; public static long lastAt;
    public void cancel(PendingIntent operation) { cancelled++; }
    public void setExactAndAllowWhileIdle(int type,long at,PendingIntent operation) { exactIdle++; scheduled++; lastAt=at; }
    public void setAndAllowWhileIdle(int type,long at,PendingIntent operation) { scheduled++; lastAt=at; }
    public boolean canScheduleExactAlarms() { return true; }
}`,
  "android/app/PendingIntent.java": String.raw`package android.app;
import android.content.*;
public class PendingIntent {
    public static final int FLAG_UPDATE_CURRENT=1,FLAG_IMMUTABLE=2;
    public static PendingIntent getBroadcast(Context context,int requestCode,Intent intent,int flags) { return new PendingIntent(); }
}`,
  "android/content/pm/PackageInfo.java": String.raw`package android.content.pm;
public class PackageInfo {
    public int versionCode=1; public String versionName="0.1.0",packageName="io.github.lswlc33.zeehocoui";
    public long getLongVersionCode() { return versionCode; }
}`,
  "android/content/pm/PackageManager.java": String.raw`package android.content.pm;
public class PackageManager {
    public PackageInfo getPackageInfo(String name,int flags) { return new PackageInfo(); }
    public PackageInfo getPackageArchiveInfo(String name,int flags) { throw new AssertionError("不读取真实 APK"); }
    public boolean canRequestPackageInstalls() { return true; }
}`,
  "android/app/Application.java": String.raw`package android.app;
import android.os.Bundle;
public class Application extends android.content.Context {
    public static final Application INSTANCE=new Application();
    public ActivityLifecycleCallbacks callback;
    public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) { this.callback=callback; }
    public interface ActivityLifecycleCallbacks {
        void onActivityResumed(Activity activity); void onActivityPaused(Activity activity); void onActivityDestroyed(Activity activity);
        void onActivityCreated(Activity activity,Bundle state); void onActivityStarted(Activity activity); void onActivityStopped(Activity activity);
        void onActivitySaveInstanceState(Activity activity,Bundle state);
    }
}`,
  "android/app/Activity.java": String.raw`package android.app;
public class Activity extends android.content.Context {
    public boolean destroyed;
    public Application getApplication() { return Application.INSTANCE; }
    public boolean isFinishing() { return false; }
    public boolean isDestroyed() { return destroyed; }
    public void runOnUiThread(Runnable work) { work.run(); }
}`,
  "android/app/Notification.java": String.raw`package android.app; public class Notification {}` ,
  "android/app/Service.java": String.raw`package android.app;
import android.content.*; import android.os.*;
public class Service extends Context {
    public static final int START_NOT_STICKY=2;
    public boolean stopped;
    public void startForeground(int id,Object notification) {}
    public void stopForeground(boolean remove) {}
    public void stopSelf() { stopped=true; }
    public void onCreate() {} public int onStartCommand(Intent intent,int flags,int startId) { return 0; }
    public void onDestroy() {} public IBinder onBind(Intent intent) { return null; }
    public void onTimeout(int startId,int type) {} public void onTimeout(int startId) {}
}`,
  "android/graphics/Typeface.java": String.raw`package android.graphics;
public class Typeface { public static final int BOLD=1; }`,
  "android/widget/Button.java": String.raw`package android.widget;
import android.graphics.Typeface;
public class Button {
    public boolean enabled=true; public int typefaceStyle;
    public void setEnabled(boolean value) { enabled=value; }
    public Typeface getTypeface() { return null; }
    public void setTypeface(Typeface current,int style) { typefaceStyle=style; }
}`,
  "android/app/AlertDialog.java": String.raw`package android.app;
import android.content.*;
public class AlertDialog implements DialogInterface {
    public static int shows; public static boolean failNextShow;
    private DialogInterface.OnDismissListener dismiss;
    protected DialogInterface.OnCancelListener cancel;
    private boolean showing;
    public boolean isShowing() { return showing; }
    private final android.widget.Button positiveButton=new android.widget.Button(), negativeButton=new android.widget.Button();
    public android.widget.Button getButton(int which) { return which==BUTTON_POSITIVE?positiveButton:negativeButton; }
    public void show() {
        if (failNextShow) { failNextShow=false; throw new IllegalStateException("fixture-window-rejected"); }
        showing=true; shows++;
    }
    public void dismiss() { if (showing) { showing=false; if(dismiss!=null) dismiss.onDismiss(this); } }
    public void setOnDismissListener(DialogInterface.OnDismissListener listener) { dismiss=listener; }
    public void setOnCancelListener(DialogInterface.OnCancelListener listener) { cancel=listener; }
    public static class Builder {
        public Builder(Activity activity) {}
        public Builder setTitle(String title) { return this; } public Builder setTitle(int title) { return this; }
        public Builder setMessage(String text) { return this; }
        public Builder setPositiveButton(int label,DialogInterface.OnClickListener listener) { return this; }
        public Builder setNegativeButton(int label,DialogInterface.OnClickListener listener) { return this; }
        public Builder setAdapter(Object adapter,DialogInterface.OnClickListener listener) { return this; }
        public Builder setSingleChoiceItems(String[] items,int selected,DialogInterface.OnClickListener listener) { return this; }
        public AlertDialog create() { return new AlertDialog(); }
    }
}`,
  "android/app/ProgressDialog.java": String.raw`package android.app;
public class ProgressDialog extends AlertDialog {
    public static final int STYLE_HORIZONTAL=1;
    public ProgressDialog(Activity activity) {}
    public void setTitle(int title) {} public void setProgressStyle(int style) {} public void setIndeterminate(boolean value) {}
    public void setCancelable(boolean value) {} public void setMax(int value) {} public void setProgress(int value) {} public void setMessage(String text) {}
}`,
  "android/os/Handler.java": String.raw`package android.os;
import java.util.*; import java.util.concurrent.ConcurrentLinkedQueue;
public class Handler {
    private record Entry(Handler owner,Runnable work,long at) {}
    private static final Queue<Entry> READY=new ConcurrentLinkedQueue<>();
    private static final List<Entry> DELAYED=new ArrayList<>();
    private static long now;
    public Handler(Looper looper) {}
    public boolean post(Runnable work) { READY.add(new Entry(this,work,now)); return true; }
    public boolean postDelayed(Runnable work,long delay) { DELAYED.add(new Entry(this,work,now+delay)); return true; }
    public void removeCallbacks(Runnable work) { READY.removeIf(e->e.owner==this&&e.work==work); DELAYED.removeIf(e->e.owner==this&&e.work==work); }
    public static boolean one() { Entry next=READY.poll(); if(next==null)return false; next.work.run(); return true; }
    public static void drain() { int count=0; while(one()) if(++count>1000)throw new AssertionError("主线程忙循环"); }
    public static void advance(long millis) {
        now+=millis;
        for(var iterator=DELAYED.iterator();iterator.hasNext();) { Entry e=iterator.next(); if(e.at<=now){READY.add(e);iterator.remove();} }
        drain();
    }
    public static int delayed() { return DELAYED.size(); }
    public static long nextDelay() { return DELAYED.stream().mapToLong(e->e.at-now).min().orElse(-1); }
    public static void clear() { READY.clear(); DELAYED.clear(); now=0; }
}`,
  "android/os/Looper.java": String.raw`package android.os;
public class Looper {
    private static final Looper MAIN=new Looper();
    public static Looper getMainLooper() { return MAIN; }
    public static Looper myLooper() { return Thread.currentThread().getName().equals("main") ? MAIN : null; }
}`,
  "android/os/SystemClock.java": String.raw`package android.os; public class SystemClock { public static long elapsedRealtime() { return System.nanoTime()/1000000; } }`,
  "android/os/IBinder.java": String.raw`package android.os; public interface IBinder {}`,
  "android/os/Build.java": String.raw`package android.os; public class Build { public static class VERSION { public static final int SDK_INT=35; } }`,
  "android/os/Bundle.java": String.raw`package android.os; public class Bundle {}`,
  "android/net/Uri.java": String.raw`package android.net; public record Uri(String value) { public static Uri parse(String value) { return new Uri(value); } }`,
  "android/provider/Settings.java": String.raw`package android.provider; public class Settings { public static final String ACTION_MANAGE_UNKNOWN_APP_SOURCES="unknown-sources"; }`,
  "android/util/Log.java": String.raw`package android.util; public class Log { public static int w(String tag,String text,Throwable error){return 0;} public static int w(String tag,String text){return 0;} }`,
  "android/widget/Toast.java": String.raw`package android.widget;
public class Toast { public static final int LENGTH_LONG=1; public static Toast makeText(android.content.Context context,String text,int duration){return new Toast();} public void show(){} }`,
  "android/R.java": String.raw`package android; public class R { public static class string { public static final int cancel=1; } }`,
  "io/github/lswlc33/zeehowebnext/Boundaries.java": String.raw`package io.github.lswlc33.zeehowebnext;
import android.app.*; import android.content.*; import android.net.Uri; import android.os.Handler;
import java.io.*; import java.net.*; import java.util.*; import java.util.concurrent.CopyOnWriteArrayList; import java.util.function.*;
class CouiMainActivity extends Activity {}
class BuildConfig { static final boolean DEBUG=true; static final String APPLICATION_ID="io.github.lswlc33.zeehocoui"; }
class NativeStore {
    static final Object LOCK=new Object(); static final String N_SERVICE="service";
    static volatile Session now=new Session("A",1); static volatile boolean background=true,configured=true,failSnapshot;
    static long backgroundRevision; static int reads;
    static final class Session {
        final String accountId,vehicleAccountId; final long epoch;
        Session(String id,long epoch) { accountId=vehicleAccountId=id; this.epoch=epoch; }
    }
    static class Status { boolean chargeKnown; int charge,lock; long updatedAt,batteryAt; }
    static boolean backgroundEnabled(Context context) { return background; }
    static long backgroundGeneration() { return backgroundRevision; }
    static boolean monitorConfigured(Context context) { return configured; }
    static boolean sameVehicle(Context context,Session session) { return session!=null&&session.epoch==now.epoch&&session.accountId.equals(now.accountId); }
    static Session snapshot(Context context) { reads++; if(failSnapshot)throw new IllegalStateException("fixture-read");return now; }
    static volatile Status sample = new Status();
    static Status status(Context context) { return sample; }
}
class AppLog {
    static class Scope { Scope withRun(String id) { return this; } }
    static class Request { void discard(String reason) {} void sent() {} }
    static Scope application(Context context,String source) { return new Scope(); }
    static Scope account(Context context,String id,String name,String source) { return new Scope(); }
    static void event(Scope scope,String a,String b,String c,String d,String e) {}
}
class NetworkHttp {
    static java.net.HttpURLConnection open(java.net.URL url,String alias) { throw new AssertionError("offline regression forbids HTTP"); }
}
class Notify {
    static final int ID_SERVICE=1;
    static volatile boolean enabled=true;
    static final List<CouiMonitorNotification.Content> readings=new CopyOnWriteArrayList<>();
    static boolean serviceOn(Context context) { return enabled; }
    static boolean updateServiceReading(Context context,CouiMonitorNotification.Content reading) { readings.add(reading); return true; }
    static void ensureChannels(Context context) {} static Notification service(Context context) { return new Notification(); }
    static void cancelService(Context context) {} static void foregroundResult(Context context,AppLog.Scope scope,int id,Notification notification,boolean submitted,String reason) {}
}
class CouiMonitorNotification {
    record Content(String id,long at) {}
    static Runnable beforePublish=()->{};
    static Content content(Context context,NativeStore.Session session,NativeStore.Status status) {
        beforePublish.run(); return new Content(session.accountId,status.updatedAt);
    }
}
class BackgroundProtection { static void runtimeChanged(Context context) {} }
class RootSupervisor { static long retryAt() { return 0; } static void coolingDown(Context context,long time) {} }
class WidgetProviders { static boolean anyBound(Context context) { return true; } }
class MonitorScheduler { static void ensure(Context context) {} }
class AutoTaskScheduler { static void ensure(Context context) {} }
class Poller {
    // Service→Poller 调用边界；canonical目标授权由真实Identity/Queue套件独立执行。
    record Invocation(BooleanSupplier active,String source,boolean accepted) {}
    static final List<Invocation> calls=new CopyOnWriteArrayList<>();
    static volatile boolean hold;
    static java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
    static void unsubscribe(BooleanSupplier consumer) {}
    static void poll(Context context,BooleanSupplier active,String source) {
        boolean accepted=active.getAsBoolean();
        if(!accepted)return;
        calls.add(new Invocation(active,source,accepted));
        if(hold) {
            entered.countDown();
            try { release.await(); } catch(InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        }
    }
}
class BatteryHistory { static void flush(Context context) {} }
class AppState { static boolean foreground=true; }
class WebCache {
    static final String K_PANEL_LINE="panel_line";
    static String panelLine(Context context) { return context.getSharedPreferences("webnext",0).getString(K_PANEL_LINE,"github"); }
}
class RemoteSources {
    static long epoch; static String manifest="";
    static long lineEpoch() { return epoch; } static void lineChanged() { epoch++; }
    static int count(String line) { return 1; } static String sourceId(String line,int index) { return line; }
    static String sourceName(String line,int index) { return line; }
    static String sourceUrl(String line,int index,String root,String relative) { return root+relative; }
    static int apkSourceCount() { return 6; }
    static String apkSourceId(int index) { String[] ids={"cf","raw","origin","ghfast","ghproxy","jsdelivr"}; return index>=0&&index<ids.length?ids[index]:""; }
    static String apkSourceName(int index) { return apkSourceId(index); }
    static int apkSourceIndex(String id) { for(int i=0;i<apkSourceCount();i++) if(apkSourceId(i).equals(id)) return i; return -1; }
    static String apkSourceUrl(String line,String sourceId,String primary,String relative) { return "https://fixture.invalid/"+sourceId+"/"+relative; }
    static boolean manifestOverrideAllowed(String line,String url) { return true; }
    static String fetchTextRace(String line,String root,String relative,int limit,Predicate<String> valid,HttpURLConnection[] connections) {
        if(manifest.isEmpty())throw new AssertionError("回归不得访问网络");return manifest;
    }
    static String fetchTextOnce(String url,int limit,int timeout,Object headers,HttpURLConnection[] connections,int index,boolean cf) {
        throw new AssertionError("回归不得访问网络");
    }
    static AppLog.Scope logScope(Context context,String source) { return new AppLog.Scope(); }
    static void event(AppLog.Scope scope,String a,String b,String c,String d,String e) {}
    static AppLog.Request startLog(AppLog.Scope scope,String a,String b,String c,Object d) { return new AppLog.Request(); }
    static void logHeaders(AppLog.Request request,int status) {} static void finishLog(AppLog.Request request,int status,String text,boolean ok,long bytes,boolean cached) {}
    static void failLog(AppLog.Request request,Exception failure) {}
    static String redirectTarget(String target,String location,boolean cf) { throw new AssertionError("不得进行下载重定向"); }
}
class UpdateProvider {
    static File prepareDirectory(Context context) { throw new AssertionError("不得准备下载目录"); }
    static Uri pin(Context context,File file,UpdateChecker.Metadata metadata) { throw new AssertionError("不得固定安装文件"); }
    static void validatePinned(Context context,File file,Uri pin) { throw new AssertionError("不得读取真实 APK"); }
    static void retainHandoff(Context context,File file) { throw new AssertionError("不得移交安装"); }
    static void cleanup(Context context,File... files) {}
}
class UpdateSourceList {
    UpdateSourceList(Activity activity,String[] names,String[] urls,boolean cf) {}
    void start(Handler handler,BooleanSupplier active) { throw new AssertionError("不得运行测速"); }
}
class StartupNotice {
    static void flushNotice(Activity activity) { if(activity instanceof CouiMainActivity) throw new AssertionError("COUI 不应弹旧须知"); }
    static void onHostResumed(Activity activity) { if(activity instanceof CouiMainActivity) throw new AssertionError("COUI 不应开启旧须知生命周期"); }
}
class Notices { static int flushes; static void flushPending(Activity activity) { flushes++; } }
`,
  "io/github/lswlc33/zeehowebnext/RuntimeRegressions.java": String.raw`package io.github.lswlc33.zeehowebnext;

import android.app.*;
import android.content.Context;
import android.os.Handler;
import android.os.PowerManager;
import java.lang.reflect.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** 仅使用合成身份、虚拟主线程时间与本机线程，不发送网络请求。 */
public final class RuntimeRegressions {
    private static int checks, cases;
    private static Activity currentHost;
    interface Checked { void run() throws Exception; }
    static void check(boolean value,String reason) { checks++; if(!value)throw new AssertionError(reason); }
    static void test(String name,Checked body) throws Exception { body.run(); cases++; System.out.println("PASS "+name); }
    static Object get(Class<?> type,Object target,String name) throws Exception {
        Field field=type.getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    static void put(Class<?> type,Object target,String name,Object value) throws Exception {
        Field field=type.getDeclaredField(name); field.setAccessible(true); field.set(target,value);
    }
    static Object update(String name) throws Exception { return get(UpdateChecker.class,null,name); }
    static void update(String name,Object value) throws Exception { put(UpdateChecker.class,null,name,value); }
    static ExecutorService background() throws Exception { return (ExecutorService)get(MonitorService.class,null,"BACKGROUND"); }
    static void backgroundIdle() throws Exception { background().submit(()->{}).get(3,TimeUnit.SECONDS); }
    static <T> T worker(Callable<T> work) throws Exception { return background().submit(work).get(3,TimeUnit.SECONDS); }
    static void stopService() throws Exception {
        MonitorService previous=(MonitorService)get(MonitorService.class,null,"activeService");
        if(previous!=null)previous.onDestroy();
        backgroundIdle(); Handler.clear(); Poller.calls.clear();
    }
    static MonitorService service() throws Exception {
        stopService();
        NativeStore.now=new NativeStore.Session("A",1);
        NativeStore.sample=new NativeStore.Status();
        Notify.enabled=true; Notify.readings.clear(); CouiMonitorNotification.beforePublish=()->{};
        NativeStore.background=true; NativeStore.configured=true; NativeStore.failSnapshot=false;
        NativeStore.backgroundRevision=0; NativeStore.reads=0;
        Poller.hold=false; Poller.entered=new CountDownLatch(1); Poller.release=new CountDownLatch(1);
        MonitorService service=new MonitorService();
        put(MonitorService.class,null,"activeService",service);
        put(MonitorService.class,null,"running",true);
        put(MonitorService.class,service,"foreground",true);
        put(MonitorService.class,service,"cancelled",false);
        put(MonitorService.class,service,"pollGeneration",1L);
        return service;
    }
    static void read(MonitorService service) throws Exception {
        long generation=(Long)get(MonitorService.class,service,"pollGeneration");
        worker(()->{
            Method method=MonitorService.class.getDeclaredMethod("readAndStart",long.class);
            method.setAccessible(true); method.invoke(service,generation); return null;
        });
    }
    static void settle(MonitorService service) throws Exception {
        // 不推进虚拟时间；只等已经提交的后台工作和主线程回调，延后重试必须由用例显式释放。
        for(int i=0;i<3;i++) {
            backgroundIdle(); Handler.drain();
            ExecutorService io=(ExecutorService)get(MonitorService.class,service,"io");
            if(io!=null&&!io.isShutdown())io.submit(()->{}).get(3,TimeUnit.SECONDS);
        }
    }
    static void expectPollingBoundary() {
        check(!Poller.calls.isEmpty(),"真实Service必须调用Poller边界");
        check(Poller.calls.stream().allMatch(call->call.source().equals("monitor-service")&&call.accepted()),
            "Service提交到Poller时后台守卫必须有效；不以UI身份断言canonical目标集合");
    }
    static void monitorTests() throws Exception {
        test("monitor/widget leaves status notification available at startup and on toggle",()->{
            MonitorService service=service();
            put(MonitorService.class,service,"foreground",false);
            service.onStartCommand(null,0,1); settle(service);
            check(MonitorService.isForeground()&&!Notify.readings.isEmpty(),"添加小组件也能启动和更新常驻通知");
            Notify.enabled=false;
            MonitorService.refreshServiceNotificationNow(service); settle(service);
            check(!MonitorService.isForeground(),"关开关撤掉前台态");
            Notify.enabled=true;
            MonitorService.refreshServiceNotificationNow(service); settle(service);
            check(MonitorService.isForeground(),"开回后小组件不阻断前台态");
        });
        test("monitor/visible reading updates once and discards a changed identity",()->{
            service();
            MonitorService.refreshServiceReadingNow(); backgroundIdle();
            MonitorService.refreshServiceReadingNow(); backgroundIdle();
            check(Notify.readings.size()==1,"相同内容不重复通知");
            NativeStore.Status fresh=new NativeStore.Status(); fresh.updatedAt=100L; NativeStore.sample=fresh;
            MonitorService.refreshServiceReadingNow(); backgroundIdle();
            check(Notify.readings.size()==2&&Notify.readings.get(1).at()==100L,"新采样原位更新");
            CouiMonitorNotification.beforePublish=()->NativeStore.now=new NativeStore.Session("B",2);
            MonitorService.refreshServiceReadingNow(); backgroundIdle();
            check(Notify.readings.size()==2,"已切身份的内容不提交");
            CouiMonitorNotification.beforePublish=()->Notify.enabled=false;
            MonitorService.refreshServiceReadingNow(); backgroundIdle();
            check(Notify.readings.size()==2,"已关闭的通知不能复活");
        });
        test("monitor/configured background starts the polling boundary",()->{
            MonitorService service=service(); read(service); settle(service);
            expectPollingBoundary(); check(MonitorService.isRunning(),"正常启动保持运行");
        });
        test("monitor/UI A-B keeps an authorized startup scheduled",()->{
            MonitorService service=service(); read(service); NativeStore.now=new NativeStore.Session("B",2); settle(service);
            expectPollingBoundary();
            check(Poller.calls.size()==1&&(Long)get(MonitorService.class,service,"pollGeneration")==2L,"只安装一次调度器并发起一次轮询，UI切换不额外重启");
            check(Handler.delayed()==1&&Handler.nextDelay()==30_000L,"只留下正常调度周期，无UI重试忙循环");
            check(MonitorService.isRunning()&&!service.stopped,"切UI不停止有效后台监控");
        });
        test("monitor/UI A-B-A keeps its independent background generation",()->{
            MonitorService service=service(); read(service);
            NativeStore.now=new NativeStore.Session("B",2); NativeStore.now=new NativeStore.Session("A",3); settle(service);
            expectPollingBoundary();
            check(Poller.calls.size()==1&&(Long)get(MonitorService.class,service,"pollGeneration")==2L,"ABA的UI epoch变化不制造额外调度器或重复请求");
            check(Handler.delayed()==1&&Handler.nextDelay()==30_000L&&!service.stopped,"只保留正常周期且监控仍运行");
        });
        test("monitor/UI switch after installation leaves the queued tick valid",()->{
            MonitorService service=service(); read(service); check(Handler.one(),"需要已排队的启动回调");
            NativeStore.now=new NativeStore.Session("B",2); settle(service); expectPollingBoundary();
        });
        test("monitor/background off stops instead of retrying",()->{
            MonitorService service=service(); read(service); NativeStore.background=false; NativeStore.backgroundRevision++;
            settle(service); check(service.stopped&&!MonitorService.isRunning(),"主动关闭必须停止");
            check(Poller.calls.isEmpty()&&Handler.delayed()==0,"关闭不得排入重读或轮询");
        });
        test("monitor/background off-on invalidates the old read",()->{
            MonitorService service=service(); read(service); NativeStore.backgroundRevision+=2; Handler.drain();
            check(Poller.calls.isEmpty()&&Handler.delayed()==1,"快速关开不能复用旧后台代次");
            Handler.advance(1000); settle(service); expectPollingBoundary();
        });
        test("monitor/last account removed stops after reread",()->{
            MonitorService service=service(); read(service); NativeStore.now=new NativeStore.Session("empty",2); NativeStore.configured=false;
            Handler.drain(); Handler.advance(1000); settle(service);
            check(service.stopped&&!MonitorService.isRunning()&&Poller.calls.isEmpty(),"无账号必须停止且不得采样旧账号");
        });
        test("monitor/continuous background changes exhaust a finite retry budget",()->{
            MonitorService service=service(); read(service);
            for(int i=0;i<3;i++) {
                NativeStore.backgroundRevision++; Handler.drain();
                if(i<2) {
                    long delay=100L*(i+1);
                    check(Handler.delayed()==1&&Handler.nextDelay()==delay,"重读只允许100ms/200ms延后，让出主线程");
                    int reads=NativeStore.reads; Handler.advance(delay-1); backgroundIdle();
                    check(NativeStore.reads==reads&&Poller.calls.isEmpty(),"未到延后期限不得重读或提交旧代次");
                    Handler.advance(1); backgroundIdle();
                }
            }
            check(service.stopped&&!MonitorService.isRunning(),"耗尽预算必须撤销空挂常驻状态");
            check(NativeStore.reads==3&&Poller.calls.isEmpty(),"总计只允许三次读取且不送出旧后台代次");
            Handler.advance(60_000); backgroundIdle(); Handler.drain();
            check(NativeStore.reads==3&&Handler.delayed()==0,"停止后不能留下重试心跳");
        });
        test("monitor/frequent UI switches keep the same scheduler without busy loops",()->{
            MonitorService service=service(); read(service); settle(service);
            Object executor=get(MonitorService.class,service,"io");
            long generation=(Long)get(MonitorService.class,service,"pollGeneration");
            for(int i=0;i<8;i++) {
                NativeStore.now=new NativeStore.Session("ui-"+i,i+2);
                int calls=Poller.calls.size(); Handler.drain(); backgroundIdle();
                check(Poller.calls.size()==calls,"单独切UI不能额外发起轮询");
                check(Handler.delayed()==1&&Handler.nextDelay()==30_000L,"切UI不产生额外重试心跳");
                Handler.advance(30_000L); settle(service); expectPollingBoundary();
                check(Poller.calls.size()==calls+1,"每个正常周期只提交一次轮询");
                check(get(MonitorService.class,service,"io")==executor&&(Long)get(MonitorService.class,service,"pollGeneration")==generation,
                    "UI切换不能重启有效后台executor或修改后台请求代次");
                check(MonitorService.isRunning()&&!service.stopped,"频繁切UI不能耗尽后台重试预算");
            }
        });
        test("monitor/new start invalidates a delayed old retry",()->{
            MonitorService service=service(); read(service); NativeStore.now=new NativeStore.Session("B",2); NativeStore.backgroundRevision++; Handler.drain();
            int reads=NativeStore.reads; put(MonitorService.class,service,"pollGeneration",2L);
            Handler.advance(1000); backgroundIdle(); Handler.drain();
            check(NativeStore.reads==reads&&!service.stopped,"旧回调不能读身份或停止新启动");
            read(service); settle(service); expectPollingBoundary();
        });
        test("monitor/destroy invalidates a delayed retry",()->{
            MonitorService service=service(); read(service); NativeStore.now=new NativeStore.Session("B",2); NativeStore.backgroundRevision++; Handler.drain();
            service.onDestroy(); int reads=NativeStore.reads;
            Handler.advance(1000); backgroundIdle(); Handler.drain();
            check(NativeStore.reads==reads&&!MonitorService.isRunning()&&Poller.calls.isEmpty(),"销毁后旧重试不能复活服务");
        });
        test("monitor/timeout cancels an active scheduler and its captured guard",()->{
            MonitorService service=service(); Poller.hold=true; read(service); Handler.drain();
            check(Poller.entered.await(3,TimeUnit.SECONDS),"Poller边界已进入真实在途请求");
            ExecutorService executor=(ExecutorService)get(MonitorService.class,service,"io");
            Poller.Invocation submitted=Poller.calls.get(0); int calls=Poller.calls.size();
            check(submitted.active().getAsBoolean(),"取消前在途请求的真实服务守卫仍有效");
            service.onTimeout(1,1); Poller.release.countDown();
            check(executor.awaitTermination(3,TimeUnit.SECONDS),"timeout中断并结束在途executor");
            check(service.stopped&&!MonitorService.isRunning()&&!submitted.active().getAsBoolean(),"timeout停止服务并立即撤销已提交请求守卫");
            check(get(MonitorService.class,service,"io")==null&&get(MonitorService.class,service,"currentPoll")==null,"timeout释放executor与在途槽");
            Handler.advance(60_000); settle(service);
            check(Poller.calls.size()==calls&&Handler.delayed()==0,"timeout后的旧tick不能继续轮询或留下心跳");
        });
        test("monitor/destroy cancels an installed scheduler and its captured guard",()->{
            MonitorService service=service(); Poller.hold=true; read(service); Handler.drain();
            check(Poller.entered.await(3,TimeUnit.SECONDS),"Poller边界已进入真实在途请求");
            ExecutorService executor=(ExecutorService)get(MonitorService.class,service,"io");
            Poller.Invocation submitted=Poller.calls.get(0); int calls=Poller.calls.size();
            check(submitted.active().getAsBoolean(),"取消前在途请求的真实服务守卫仍有效");
            service.onDestroy(); Poller.release.countDown();
            check(executor.awaitTermination(3,TimeUnit.SECONDS),"销毁中断并结束在途executor");
            check(!MonitorService.isRunning()&&!submitted.active().getAsBoolean(),"销毁立即撤销已提交请求的守卫");
            Handler.advance(60_000); backgroundIdle(); Handler.drain();
            check(Poller.calls.size()==calls&&Handler.delayed()==0,"销毁后的旧tick不能重新调度");
        });
        test("monitor/timeout invalidates a delayed retry",()->{
            MonitorService service=service(); read(service); NativeStore.backgroundRevision++; Handler.drain();
            check(Handler.delayed()==1&&Handler.nextDelay()==100L,"确实建立了等待中的代次重读");
            service.onTimeout(1); int reads=NativeStore.reads;
            Handler.advance(1000); backgroundIdle(); Handler.drain();
            check(service.stopped&&!MonitorService.isRunning()&&NativeStore.reads==reads&&Poller.calls.isEmpty(),"timeout后旧延迟回调不能读取或复活轮询");
        });
        test("monitor/late read failure cannot stop a newer start",()->{
            MonitorService service=service(); NativeStore.failSnapshot=true; read(service);
            NativeStore.failSnapshot=false; put(MonitorService.class,service,"pollGeneration",2L); Handler.drain();
            check(!service.stopped,"旧读取失败只能结束自己的代次");
            read(service); settle(service); expectPollingBoundary();
        });
        test("monitor/sampling wake covers a hot vehicle and hands the next sample to the alarm",()->{
            MonitorService service=service();
            int leases=PowerManager.WakeLock.acquires, releases=PowerManager.WakeLock.releases, alarms=AlarmManager.scheduled;
            NativeStore.sample.lock=0;                      // 整车开机：需要 60 秒一条
            read(service); settle(service);
            check(PowerManager.WakeLock.acquires>leases,"开机状态必须续租唤醒锁，否则CPU一睡过去就整段没有采样");
            check(MonitorWake.held(),"持有中的唤醒锁要能被诊断看到");
            check(AlarmManager.scheduled>alarms,"每轮都要押一条系统闹钟，进程被冻结后靠它把轮询叫回来");
            NativeStore.sample.lock=1;                      // 龙头锁：静置
            Handler.advance(30_000); settle(service);
            check(PowerManager.WakeLock.releases>releases,"静置必须立刻放锁，不能改变停车省电的既有取舍");
            check(!MonitorWake.held(),"放掉之后不得继续报告持有");
        });
        test("monitor/foreground timeout drops the wake lease but keeps the sampling alarm",()->{
            MonitorService service=service(); NativeStore.sample.lock=0; read(service); settle(service);
            check(MonitorWake.held(),"超时前确实持有着唤醒锁");
            int cancelled=AlarmManager.cancelled;
            service.onTimeout(1,1);
            check(!MonitorWake.held(),"服务被停后必须放锁，否则是实打实的后台耗电");
            check(AlarmManager.cancelled==cancelled,"超时不撤采样闹钟：这条兜底链正是靠它把服务叫回来");
        });
        test("monitor/explicit stop removes the sampling alarm",()->{
            MonitorService service=service(); read(service); settle(service);
            int cancelled=AlarmManager.cancelled;
            service.onStartCommand(new android.content.Intent("io.github.lswlc33.zeehowebnext.MONITOR_STOP"),0,2);
            check(AlarmManager.cancelled>cancelled,"用户关掉后台业务时要撤掉采样闹钟，不能继续定时空醒");
            check(service.stopped,"显式停止仍然停掉服务");
        });
        stopService();
    }

    static void resetUpdates() throws Exception {
        if(currentHost!=null) {
            UpdateChecker.onHostDestroyed(currentHost); currentHost.destroyed=true;
            Application.INSTANCE.callback.onActivityDestroyed(currentHost); currentHost=null;
        }
        RemoteSources.epoch++; UpdateChecker.lineChanged(new Context()); Handler.drain(); Handler.clear();
        Context.clearPreferences(); AlertDialog.shows=0; AlertDialog.failNextShow=false; Notices.flushes=0; RemoteSources.manifest="";
    }
    static CouiMainActivity nativeHost() {
        CouiMainActivity activity=new CouiMainActivity(); currentHost=activity;
        DialogCoordinator.bindNative(activity); Application.INSTANCE.callback.onActivityResumed(activity); Handler.drain(); return activity;
    }
    static Activity recoveryHost() throws Exception {
        Activity activity=new Activity(); currentHost=activity;
        DialogCoordinator.bindNative(activity); update("nativeManualHost",activity);
        Application.INSTANCE.callback.onActivityResumed(activity); Handler.drain(); return activity;
    }
    static UpdateChecker.Metadata metadata(long code) { return new UpdateChecker.Metadata(code,"0.1."+code,"fixture notes", "github",RemoteSources.epoch); }
    static void pending(UpdateChecker.Metadata metadata) throws Exception { update("pendingRemote",new UpdateChecker.PendingDialog(metadata)); }
    static void wake() { DialogCoordinator.wake(); Handler.drain(); }
    static void dismiss() throws Exception {
        AlertDialog dialog=(AlertDialog)update("dialogWindow"); if(dialog!=null)dialog.dismiss(); Handler.drain();
    }
    static void updateTests() throws Exception {
        test("updates/main automatic result stays inline and does not take over manual checks",()->{
            resetUpdates(); CouiMainActivity host=nativeHost(); pending(metadata(2)); wake();
            check(AlertDialog.shows==0,"COUI 主页面不能自动弹出旧版更新窗口");
            RemoteSources.manifest=new JSONObject().put("versionCode",2).put("versionName","0.1.2").toString();
            UpdateChecker.Metadata tip=worker(()->UpdateChecker.queryStartupTip(host)); wake();
            check(tip!=null&&tip.code==2&&tip.current(host),"有效的新版本应交给首页提示");
            check(AlertDialog.shows==0&&update("manual")==null&&update("nativeRemote")==null,"静默检测不得加入弹窗队列");
            RemoteSources.epoch++; UpdateChecker.composeSelectSource(host,tip,"github",false);
            check(AlertDialog.shows==0,"点击旧线路提示不得发起下载");
            for(String invalid:new String[]{"{}", new JSONObject().put("versionCode",1).put("versionName","0.1.1").toString()}) {
                RemoteSources.manifest=invalid;
                check(worker(()->UpdateChecker.queryStartupTip(host))==null,"请求失败或已经是最新时不提示");
            }
        });
        test("updates/native background result displays once without page ready",()->{
            resetUpdates(); Activity host=recoveryHost(); pending(metadata(2)); wake();
            check(AlertDialog.shows==1&&update("pendingRemote")==null,"原生后台结果必须成功显示后消费");
            check(!DialogCoordinator.available(host),"原生展示不得伪造网页 ready");
            dismiss(); for(int i=0;i<3;i++)wake();
            check(AlertDialog.shows==1&&Notices.flushes==0,"重复唤醒只显示一次，公告门禁保持关闭");
        });
        test("updates/busy window retains the background result",()->{
            resetUpdates(); Activity host=recoveryHost();
            DialogCoordinator.Ticket busy=DialogCoordinator.acquireWithoutPage(host,"fixture",ticket->{});
            check(busy!=null,"测试需先占用窗口"); pending(metadata(2)); wake();
            check(AlertDialog.shows==0&&update("pendingRemote")!=null,"忙碌时不得消费后台结果");
            DialogCoordinator.release(busy); Handler.drain();
            check(AlertDialog.shows==1&&update("pendingRemote")==null,"让出窗口后必须展示"); dismiss();
        });
        test("updates/paused window defers until resume",()->{
            resetUpdates(); Activity host=recoveryHost(); Application.INSTANCE.callback.onActivityPaused(host);
            pending(metadata(2)); wake();
            check(AlertDialog.shows==0&&update("pendingRemote")!=null,"暂停时保留结果");
            Application.INSTANCE.callback.onActivityResumed(host); Handler.drain();
            check(AlertDialog.shows==1,"恢复后展示后台结果"); dismiss();
        });
        test("updates/rejected window retains a retryable result",()->{
            resetUpdates(); recoveryHost(); pending(metadata(2)); AlertDialog.failNextShow=true; wake();
            check(AlertDialog.shows==0&&update("pendingRemote")!=null,"建窗失败不能丢失结果");
            wake(); check(AlertDialog.shows==1&&update("pendingRemote")==null,"后续唤醒可以重试"); dismiss();
        });
        test("updates/stale line and installed versions never display",()->{
            resetUpdates(); recoveryHost(); UpdateChecker.Metadata old=metadata(2); RemoteSources.epoch++; pending(old); wake();
            check(AlertDialog.shows==0&&update("pendingRemote")==null,"旧线路代次必须丢弃");
            pending(new UpdateChecker.Metadata(2,"0.1.2","notes","cf",RemoteSources.epoch)); wake();
            check(AlertDialog.shows==0&&update("pendingRemote")==null,"非当前线路必须丢弃");
            pending(metadata(1)); wake(); check(AlertDialog.shows==0&&update("pendingRemote")==null,"已安装版本不得展示");
        });
        test("updates/manual and background copies of one version coalesce",()->{
            resetUpdates(); recoveryHost(); update("nativeRemote",metadata(2)); pending(metadata(2)); wake();
            check(AlertDialog.shows==1&&update("nativeRemote")==null&&update("pendingRemote")==null,"同版手动与后台结果只能展示一次");
            dismiss(); wake(); check(AlertDialog.shows==1,"后台副本不能在手动弹窗关闭后重现");
        });
        test("updates/newer background version survives an older manual result",()->{
            resetUpdates(); recoveryHost(); update("nativeRemote",metadata(2)); pending(metadata(3)); wake();
            check(AlertDialog.shows==1&&update("pendingRemote")!=null,"不能误删后台发现的更高版本");
            dismiss(); check(AlertDialog.shows==2&&update("pendingRemote")==null,"更高版本随后仍可展示"); dismiss();
        });
        test("updates/destroy before display hands pending result to the next native host",()->{
            resetUpdates(); Activity first=recoveryHost();
            DialogCoordinator.acquireWithoutPage(first,"fixture",ticket->{}); pending(metadata(2)); wake();
            UpdateChecker.onHostDestroyed(first); first.destroyed=true; Application.INSTANCE.callback.onActivityDestroyed(first);
            currentHost=null; recoveryHost();
            check(AlertDialog.shows==1&&update("pendingRemote")==null,"未显示的后台结果不应随旧宿主丢失"); dismiss();
        });
        test("updates/web host still requires page ready",()->{
            resetUpdates(); Activity web=new Activity(); currentHost=web; DialogCoordinator.bind(web);
            Application.INSTANCE.callback.onActivityResumed(web); pending(metadata(2)); wake();
            check(AlertDialog.shows==0,"网页未 ready 时不得借原生通道弹更新");
            DialogCoordinator.markPageReady(web); Handler.drain(); check(AlertDialog.shows==1,"网页 ready 后原通道仍工作"); dismiss();
        });
        test("updates/card query and SHA-256 metadata stay intact",()->{
            resetUpdates(); CouiMainActivity host=nativeHost();
            String hash="a".repeat(64);
            RemoteSources.manifest=new JSONObject().put("versionCode",2).put("versionName","0.1.2").put("notes","line1\nline2\nline3")
                .put("packageName",BuildConfig.APPLICATION_ID).put("sha256",hash).put("size",1024).toString();
            JSONObject answer=new JSONObject(worker(()->UpdateChecker.queryNativeCard(host)));
            check(answer.optBoolean("ok")&&answer.optBoolean("hasUpdate")&&answer.optString("line").equals("github"),"现有原生卡片查询必须保留");
            UpdateChecker.Metadata parsed=(UpdateChecker.Metadata)update("latestMetadata");
            check(parsed.sha256.equals(hash)&&parsed.bytes==1024&&update("nativeManualHost")==host,"哈希、大小和原生宿主不得丢失");
            boolean rejected=false;
            try { UpdateChecker.Metadata.parse(new JSONObject(RemoteSources.manifest).put("sha256","bad").toString(),"github",RemoteSources.epoch); }
            catch(Exception expected) { rejected=true; }
            check(rejected,"坏哈希元数据仍须拒绝");
        });
        test("updates/line switch cancels old download and pending results",()->{
            resetUpdates(); CouiMainActivity host=nativeHost(); UpdateChecker.Metadata old=metadata(2); pending(old);
            Class<?> type=Class.forName(UpdateChecker.class.getName()+"$DownloadToken");
            Constructor<?> constructor=type.getDeclaredConstructor(Activity.class,UpdateChecker.Metadata.class,String.class,String.class);
            constructor.setAccessible(true); Object download=constructor.newInstance(host,old,"github","https://fixture.invalid/app.apk");
            update("activeDownload",download); update("pendingInstall",download); update("downloading",true);
            check(worker(()->UpdateChecker.setSoftwareLine(host,"cf")),"原有线路设置必须成功"); Handler.drain();
            Method current=type.getDeclaredMethod("current"); current.setAccessible(true);
            check(!(Boolean)current.invoke(download)&&!UpdateChecker.downloadInProgress(),"旧下载必须失效并释放下载状态");
            check(update("activeDownload")==null&&update("pendingInstall")==null&&update("pendingRemote")==null,"切线必须清空旧下载、安装与后台结果");
            check(AlertDialog.shows==0&&Notices.flushes==0,"切线不得展示旧结果或放开公告");
        });
        resetUpdates();
    }
    public static void main(String[] args) throws Exception {
        // 即使某个边界意外进入 JDK URL，也先失败，不允许回归触及网络。
        java.net.URL.setURLStreamHandlerFactory(protocol->new java.net.URLStreamHandler() {
            protected java.net.URLConnection openConnection(java.net.URL url) { throw new AssertionError("禁止网络："+url); }
        });
        try {
            String group=args.length==0?"all":args[0];
            if(group.equals("all")||group.equals("monitor"))monitorTests();
            if(group.equals("all")||group.equals("updates"))updateTests();
            System.out.println("COUI runtime regressions passed: "+cases+" cases, "+checks+" checks; offline production Java; Android and I/O boundaries stubbed");
        } finally { stopService(); }
    }
}
`,

};

applyCiUpdateStubs(stubs);

try {
  mkdirSync(classes);
  for (const [name, text] of Object.entries(jsonStubs)) put(name, text);
  for (const [name, text] of Object.entries(stubs)) put(name, text);
  const updateSource = readFileSync(path.join(source, 'UpdateChecker.java'), 'utf8');
  const stringIds = [...new Set([...updateSource.matchAll(/R\.string\.([A-Za-z0-9_]+)/g)].map(match => match[1]))];
  put('io/github/lswlc33/zeehowebnext/R.java', 'package io.github.lswlc33.zeehowebnext; final class R { static final class string { ' +
    stringIds.map((name, index) => 'static final int ' + name + '=' + (index + 10) + ';').join(' ') + ' } }');
  const production = ['MonitorService.java', 'MonitorWake.java', 'MonitorAlarm.java', 'UpdateChecker.java', 'DialogCoordinator.java']
    .map(name => path.join(source, name));
  for (const file of production) assert.ok(existsSync(file), '缺少生产源码：' + file);
  run(javac, ['-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '-encoding', 'UTF-8', '-classpath', gson, '-d', classes, ...production, ...sources]);
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', [classes, gson].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.RuntimeRegressions', group]);
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-runtime-regressions-'));
  rmSync(resolved, { recursive: true, force: true });
}
