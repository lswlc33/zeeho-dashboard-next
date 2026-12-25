// Android 生命周期离线回归：完整生产 cast 类，Android/Socket 仅作可计数边界桩。
// 不创建真实 socket、不联网；不是系统 MediaProjection / Wi-Fi Direct 实机验收。
import assert from 'node:assert/strict';
import { encoderBoundaries } from './coui-cast-parity/encoder-boundary.mjs';
import { readFileSync, readdirSync, mkdirSync, mkdtempSync, writeFileSync, rmSync, existsSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import { join, dirname, basename, delimiter, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = fileURLToPath(new URL('../', import.meta.url));
const pkg = 'io.github.lswlc33.zeehowebnext.cast';
const projectionHost = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt', import.meta.url), 'utf8');
assert.match(projectionHost, /media\.cast\(/, 'Unified host keeps CastService behind the shared projection boundary');
assert.match(projectionHost, /identityCurrent/, 'Unified host keeps identity freshness checks');
const castLink = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastP2pLink.java', import.meta.url), 'utf8');
assert.match(castLink, /isTargetWifiConnected\(Context context, CastProfile target, Network network\)/, 'Specifier callback validates its own Network');
const sourceOverride = process.env.COUI_CAST_SOURCE_DIR || (process.argv[2] === '--source-dir' ? process.argv[3] : '');
const dir = sourceOverride ? resolve(sourceOverride) : join(root, 'app-shell/webnext/src/main/java', pkg.replaceAll('.', '/'));

// 只定位本机已有依赖；不执行 Gradle、不下载、不读账号或配对材料。
function nativeReviewEnvironment() {
  const executable = name => {
    const override = process.env['NATIVE_' + name.toUpperCase()];
    if (override) { assert.ok(existsSync(override), 'Missing executable: ' + override); return override; }
    const base = process.env.JAVA_HOME || (process.platform === 'win32' ? 'E:/Java/jdk-21.0.12.1+1' : '/usr/lib/jvm/default-java');
    const file = join(base, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
    assert.ok(existsSync(file), 'Missing local JDK: ' + file); return file;
  };
  let androidJar = process.env.NATIVE_ANDROID_JAR || '';
  if (!androidJar) {
    const properties = join(root, 'app-shell/local.properties');
    const sdkProperty = existsSync(properties) ? readFileSync(properties, 'utf8').match(/^sdk\.dir=(.+)$/m)?.[1]?.trim().replaceAll('\\:', ':').replaceAll('\\\\', '\\') : '';
    const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || sdkProperty || join(homedir(), 'AppData/Local/Android/Sdk');
    const platforms = join(sdk, 'platforms');
    const platform = readdirSync(platforms).filter(name => /^android-\d+(?:[-.]\d+)?$/.test(name)).sort((a,b) => b.localeCompare(a,'en',{numeric:true})).find(name => existsSync(join(platforms,name,'android.jar')));
    assert.ok(platform, 'Missing cached Android SDK'); androidJar = join(platforms,platform,'android.jar');
  }
  let gson = process.env.NATIVE_GSON_JAR || process.env.GSON_JAR || '';
  if (!gson) {
    const cache = join(process.env.GRADLE_USER_HOME || join(homedir(),'.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
    for (const version of readdirSync(cache).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
      for (const hash of readdirSync(join(cache,version))) {
        const file = join(cache,version,hash,'gson-' + version + '.jar');
        if (existsSync(file)) { gson = file; break; }
      }
      if (gson) break;
    }
  }
  assert.ok(existsSync(androidJar) && gson && existsSync(gson), 'Missing local Android SDK / Gson; dependencies are never downloaded');
  return { java: executable('java'), javac: executable('javac'), androidJar, gson };
}
function nativeReviewJsonSources() { return { ...jsonMocks }; }

const jsonMocks = {
  'org/json/JSONObject.java': String.raw`package org.json;
import com.google.gson.*;
import java.util.*;
public class JSONObject {
    public static final Object NULL=new Object() { public String toString() { return "null"; } public boolean equals(Object other) { return other==null||other==this; } public int hashCode() { return 0; } };
    final JsonObject value;
    public JSONObject() { value=new JsonObject(); } public JSONObject(String text) { value=JsonParser.parseString(text).getAsJsonObject(); }
    JSONObject(JsonObject value) { this.value=value; }
    static JsonElement element(Object value) {
        if(value==null||value==NULL) return JsonNull.INSTANCE;
        if(value instanceof JSONObject) return ((JSONObject)value).value;
        if(value instanceof JSONArray) return ((JSONArray)value).value;
        if(value instanceof Number) { if(!Double.isFinite(((Number)value).doubleValue())) throw new IllegalArgumentException("non-finite JSON number"); return new JsonPrimitive((Number)value); }
        if(value instanceof Boolean) return new JsonPrimitive((Boolean)value);
        if(value instanceof String) return new JsonPrimitive((String)value);
        throw new IllegalArgumentException("Unmocked JSON type: "+value.getClass());
    }
    static Object object(JsonElement value) {
        if(value==null) return null; if(value.isJsonNull()) return NULL;
        if(value.isJsonObject()) return new JSONObject(value.getAsJsonObject()); if(value.isJsonArray()) return new JSONArray(value.getAsJsonArray());
        JsonPrimitive primitive=value.getAsJsonPrimitive();
        if(primitive.isBoolean()) return primitive.getAsBoolean();
        // 不统一强转 double：整数 UID 与毫秒时钟必须保留原始数字表示。
        if(primitive.isNumber()) return primitive.getAsNumber(); return primitive.getAsString();
    }
    public JSONObject put(String key,Object value) { if(key==null) throw new IllegalArgumentException("null key"); if(value==null) this.value.remove(key); else this.value.add(key,element(value)); return this; }
    public Object opt(String key) { return object(value.get(key)); } public Object remove(String key) { return object(value.remove(key)); }
    public boolean has(String key) { return value.has(key); } public boolean isNull(String key) { return !has(key)||value.get(key).isJsonNull(); }
    public int length() { return value.size(); } public Iterator<String> keys() { return value.keySet().iterator(); }
    public String optString(String key,String fallback) { Object v=opt(key); return v==null?fallback:String.valueOf(v); } public String optString(String key) { return optString(key,""); }
    public double optDouble(String key,double fallback) { Object v=opt(key); try { return v instanceof Number?((Number)v).doubleValue():Double.parseDouble(String.valueOf(v)); } catch(Exception ignored) { return fallback; } }
    public double optDouble(String key) { return optDouble(key,Double.NaN); }
    public int optInt(String key,int fallback) { Object v=opt(key); try { return v instanceof Number?((Number)v).intValue():(int)Double.parseDouble(String.valueOf(v)); } catch(Exception ignored) { return fallback; } }
    public int optInt(String key) { return optInt(key,0); }
    public long optLong(String key,long fallback) { Object v=opt(key); try { return v instanceof Number?((Number)v).longValue():(long)Double.parseDouble(String.valueOf(v)); } catch(Exception ignored) { return fallback; } }
    public long optLong(String key) { return optLong(key,0); }
    public boolean optBoolean(String key,boolean fallback) { Object v=opt(key); if(v instanceof Boolean) return (Boolean)v; if("true".equalsIgnoreCase(String.valueOf(v))) return true; if("false".equalsIgnoreCase(String.valueOf(v))) return false; return fallback; }
    public boolean optBoolean(String key) { return optBoolean(key,false); }
    public JSONObject optJSONObject(String key) { Object v=opt(key); return v instanceof JSONObject?(JSONObject)v:null; }
    public JSONArray optJSONArray(String key) { Object v=opt(key); return v instanceof JSONArray?(JSONArray)v:null; }
    public static String quote(String text) { return new JsonPrimitive(text).toString(); }
    public String getString(String key) { if(!has(key)) throw new IllegalArgumentException(key); return optString(key); }
    public String toString() { return value.toString(); }
}
`,
  'org/json/JSONArray.java': String.raw`package org.json;
import com.google.gson.*;
import java.util.*;
public class JSONArray {
    final JsonArray value; public JSONArray() { value=new JsonArray(); } public JSONArray(String text) { value=JsonParser.parseString(text).getAsJsonArray(); }
    JSONArray(JsonArray value) { this.value=value; } public JSONArray(Collection<?> values) { this(); for(Object value:values) put(value); }
    public JSONArray put(Object value) { this.value.add(JSONObject.element(value)); return this; } public int length() { return value.size(); }
    public Object opt(int index) { return index<0||index>=length()?null:JSONObject.object(value.get(index)); }
    public JSONObject optJSONObject(int index) { Object v=opt(index); return v instanceof JSONObject?(JSONObject)v:null; }
    public JSONArray optJSONArray(int index) { Object v=opt(index); return v instanceof JSONArray?(JSONArray)v:null; }
    public Object remove(int index) { return index<0||index>=length()?null:JSONObject.object(value.remove(index)); }
    public String toString() { return value.toString(); }
}
`,
};

// 邻接业务回归只观察 AppLog 调用，不启动账本线程、不写磁盘、不模拟脱敏。
// 真实持久化、清空代际、导出与脱敏由 app-log-native-smoke 的完整生产 AppLog 验证。
const appLogTestBoundary = String.raw`package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class AppLog {
    private static final String SESSION = "offline-app-log-spy";
    private static final long GENERATION = 1;
    public static final List<Event> events = new CopyOnWriteArrayList<>();
    public static final List<Request> requests = new CopyOnWriteArrayList<>();
    public static final List<RequestCall> requestCalls = new CopyOnWriteArrayList<>();
    public static final List<Scope> scopes = new CopyOnWriteArrayList<>();

    private AppLog() { }
    public static void reset() { events.clear(); requests.clear(); requestCalls.clear(); scopes.clear(); }
    public static void initialize(Context context) { }
    public static String sessionJson(Context context) {
        return "{\"sessionId\":\"" + SESSION + "\",\"generation\":" + GENERATION + "}";
    }
    public static Scope application(Context context, String source) { return account(context, "", "", source); }
    public static Scope scope(Context context, NativeStore.Session session, String source) {
        String id = session == null ? "" : session.accountId;
        return account(context, id, id, source);
    }
    public static Scope account(Context context, String id, String label, String source) {
        Scope scope = new Scope(safeText(label), safeText(id), safeText(source), "", SESSION, GENERATION);
        scopes.add(scope);
        return scope;
    }
    public static boolean current(Scope scope) {
        return scope != null && scope.generation == GENERATION && SESSION.equals(scope.sessionId);
    }

    public static final class Scope {
        public final String account, accountId, source, runId, sessionId;
        public final long generation;
        private Scope(String account, String accountId, String source, String runId, String sessionId, long generation) {
            this.account = account; this.accountId = accountId; this.source = source; this.runId = runId;
            this.sessionId = sessionId; this.generation = generation;
        }
        public Scope withRun(String run) {
            return new Scope(account, accountId, source, safeText(run), sessionId, generation);
        }
    }

    public static final class Event {
        public final Scope scope;
        public final String category, title, phase, level, detail;
        private Event(Scope scope, String category, String title, String phase, String level, String detail) {
            this.scope = scope; this.category = category; this.title = title; this.phase = phase;
            this.level = level; this.detail = detail;
        }
    }
    public static void event(Scope scope, String category, String title, String phase, String level, String detail) {
        events.add(new Event(scope, category, title, phase, level, detail));
    }
    public static void event(Context context, String category, String title, String phase, String level, String detail) {
        event(application(context, "application"), category, title, phase, level, detail);
    }

    public static Request startMetadataRequest(Scope scope, String api, String method) {
        return startRequest(scope, api, method, "", null);
    }
    public static Request startRequest(Scope scope, String api, String method, String url, Object body) {
        Request request = new Request(scope, api, method, url, body);
        requests.add(request);
        requestCalls.add(new RequestCall(request, "start", 0, ""));
        return request;
    }
    public static final class RequestCall {
        public final Request request;
        public final String phase, reason;
        public final int status;
        private RequestCall(Request request, String phase, int status, String reason) {
            this.request = request; this.phase = phase; this.status = status; this.reason = reason;
        }
    }
    public static final class Request {
        public final Scope scope;
        public final String api, method, url;
        public final Object body;
        public volatile int http;
        public volatile String code = "", message = "", discardReason = "";
        public volatile String headerSnapshot = "";
        public volatile boolean ok, already, finished;
        public volatile Object response;
        public volatile Throwable failure;
        private Request(Scope scope, String api, String method, String url, Object body) {
            this.scope = scope; this.api = api; this.method = method; this.url = url; this.body = body;
        }
        public void executing() {}
        public void sent() {}
        public synchronized void headers(int status) {
            http = status;
            requestCalls.add(new RequestCall(this, "headers", status, ""));
        }
        /** 请求头快照只做记录，不参与任何业务判定；名字与值原样留给断言。 */
        public synchronized void requestHeaders(java.util.Map<String, String> headers) {
            this.headerSnapshot = headers == null ? "" : new java.util.LinkedHashMap<>(headers).toString();
        }
        public void finishApiResponse(int status, String code, String message, boolean ok, boolean already, Object response, long bytes, boolean truncated, String credential) {
            finish(status, code, message, ok, already, response);
        }
        public synchronized void finish(int status, String code, String message, boolean ok, boolean already, Object response) {
            http = status; this.code = code; this.message = message; this.ok = ok; this.already = already;
            this.response = response; finished = true;
            requestCalls.add(new RequestCall(this, "finish", status, ""));
        }
        public synchronized void failed(Throwable failure) {
            this.failure = failure; finished = true;
            requestCalls.add(new RequestCall(this, "failed", http, failure == null ? "" : failure.getClass().getSimpleName()));
        }
        public synchronized void discard(String reason) {
            discardReason = reason;
            requestCalls.add(new RequestCall(this, "discard", http, reason));
        }
    }

    // 故意是 identity：这里的通过不能证明生产凭据脱敏，也不能拿替身结果当持久化日志。
    public static String sanitize(String text) { return text == null ? "" : text; }
    public static String safeText(String text) { return sanitize(text); }
}
`;

// 只用于不测账号路由的独立日志/UI 套件；账号/取消闸门回归必须继续编译真实 NativeStore。
const appLogNativeStoreBoundary = String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.Context;
final class NativeStore {
    static final class Session { final String accountId = "offline-account"; }
    static Session snapshot(Context context) { return new Session(); }
    static AppLog.Scope journalScope(Context context, Session session, String source) {
        return AppLog.scope(context, session, source);
    }
    static AppLog.Scope accountScope(Context context, String id, String label, String source) {
        return AppLog.account(context, id, label, source);
    }
    static AppLog.Scope ownerScope(Context context, Session session, String source) {
        return journalScope(context, session, source);
    }
    static AppLog.Scope withRun(AppLog.Scope scope, String run) { return scope == null ? null : scope.withRun(run); }
    static void journal(AppLog.Scope scope, String category, String title, String phase, String level, String detail) {
        if (scope != null) AppLog.event(scope, category, title, phase, level, detail);
    }
}
`;


const env = nativeReviewEnvironment({ sdk: true, gson: true });
assert.ok(env.java && env.javac && env.androidJar && env.gson, '需要已存在JDK/SDK/Gson，不下载');
const temp = mkdtempSync(join(tmpdir(), 'coui-cast-parity-'));
const put = (path, text) => { const file = join(temp, 'src', path); mkdirSync(dirname(file), { recursive: true }); writeFileSync(file, text); return file; };
const run = (tool, args) => { const result = spawnSync(tool, args, { encoding: 'utf8', timeout: 60000, windowsHide: true, maxBuffer: 8 * 1024 * 1024 }); assert.equal(result.status, 0, result.stdout + result.stderr); return result.stdout; };
const mocks = {
'io/github/lswlc33/zeehowebnext/R.java': `package io.github.lswlc33.zeehowebnext; public class R {public static class string {public static int cast_stop=1;} }`,
'android/content/SharedPreferences.java': `package android.content; import java.util.*; public interface SharedPreferences {Map<String,?> getAll();String getString(String k,String d);Set<String> getStringSet(String k,Set<String>d);int getInt(String k,int d);long getLong(String k,long d);float getFloat(String k,float d);boolean getBoolean(String k,boolean d);boolean contains(String k);Editor edit();void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l);void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l);interface OnSharedPreferenceChangeListener{} interface Editor {Editor putString(String k,String v);Editor putStringSet(String k,Set<String>v);Editor putInt(String k,int v);Editor putLong(String k,long v);Editor putFloat(String k,float v);Editor putBoolean(String k,boolean v);Editor remove(String k);Editor clear();boolean commit();void apply();} }`,
'android/os/IBinder.java': `package android.os; public interface IBinder {}`,
'android/os/Parcelable.java': `package android.os; public interface Parcelable {}`,
'android/content/ComponentName.java': `package android.content; public class ComponentName {}`,
'android/webkit/ValueCallback.java': `package android.webkit; public interface ValueCallback<T> {void onReceiveValue(T value);}`,
 'android/net/nsd/NsdServiceInfo.java': `package android.net.nsd; import android.net.Network; import java.net.InetAddress; import java.util.List; public class NsdServiceInfo {
       private final Network network; private final InetAddress host; private final int port;
       public NsdServiceInfo(Network network, InetAddress host, int port){this.network=network;this.host=host;this.port=port;}
       public Network getNetwork(){return network;}public InetAddress getHost(){return host;}
       public List<InetAddress> getHostAddresses(){return List.of(host);}public int getPort(){return port;}
 }`,
 'android/net/nsd/NsdManager.java': `package android.net.nsd; import android.net.Network; import java.util.concurrent.Executor; public class NsdManager {
       public static final int PROTOCOL_DNS_SD=1;public NsdServiceInfo[] fixtures;public Network network;
       public String type;public int starts,stops,resolves;
       private final java.util.ArrayDeque<Runnable> replies=new java.util.ArrayDeque<>();
       public void discoverServices(String name,int protocol,Network selected,Executor executor,DiscoveryListener listener) {
         starts++;network=selected;type=name;
         for(NsdServiceInfo service:fixtures) listener.onServiceFound(service);
         while(!replies.isEmpty()) replies.removeFirst().run();
         listener.onDiscoveryStopped(name);
       }
       public void stopServiceDiscovery(DiscoveryListener listener){stops++;}
       public void resolveService(NsdServiceInfo service,Executor executor,ResolveListener listener){resolves++;replies.addLast(()->listener.onServiceResolved(service));}
       public void stopServiceResolution(ResolveListener listener){}
       public interface ResolveListener{void onResolveFailed(NsdServiceInfo s,int code);void onServiceResolved(NsdServiceInfo s);}
       public interface DiscoveryListener{void onDiscoveryStarted(String type);void onDiscoveryStopped(String type);
         void onStartDiscoveryFailed(String type,int code);void onStopDiscoveryFailed(String type,int code);
         void onServiceFound(NsdServiceInfo service);void onServiceLost(NsdServiceInfo service);}
 }`,
'android/net/NetworkInfo.java': `package android.net; public class NetworkInfo implements android.os.Parcelable {public boolean connected=true;public boolean isConnected(){return connected;} }`,
'android/net/Network.java': `package android.net; public class Network {public NetworkCapabilities caps=new NetworkCapabilities();public LinkProperties properties=new LinkProperties();public javax.net.SocketFactory factory;public javax.net.SocketFactory getSocketFactory(){if(factory!=null)return factory;throw new AssertionError("No real network allowed");} }`,
'android/net/NetworkCapabilities.java': `package android.net; public class NetworkCapabilities {public static final int TRANSPORT_WIFI=1,TRANSPORT_VPN=4;public boolean wifi=true,vpn;public Object info;public boolean hasTransport(int t){return t==TRANSPORT_WIFI?wifi:t==TRANSPORT_VPN&&vpn;}public Object getTransportInfo(){return info;} }`,
'android/net/RouteInfo.java': `package android.net; public class RouteInfo {public java.net.InetAddress gateway;public boolean defaultRoute=true;public boolean isDefaultRoute(){return defaultRoute;}public java.net.InetAddress getGateway(){return gateway;} }`,
'android/net/LinkProperties.java': `package android.net; public class LinkProperties {public String iface="p2p-fixture";public String getInterfaceName(){return iface;}public java.util.List<RouteInfo> routes=new java.util.ArrayList<>();public java.util.List<LinkAddress> addresses=new java.util.ArrayList<>();public java.util.List<RouteInfo> getRoutes(){return routes;}public java.util.List<LinkAddress> getLinkAddresses(){return addresses;} }`,
'android/net/LinkAddress.java': `package android.net; public class LinkAddress {public java.net.InetAddress address;public int prefix=24;public java.net.InetAddress getAddress(){return address;}public int getPrefixLength(){return prefix;} }`,
'org/json/JSONException.java': `package org.json; public class JSONException extends RuntimeException {public JSONException(String s){super(s);} }`,
'android/os/Build.java': `package android.os; public class Build { public static String HARDWARE="offline",BOARD="offline",DEVICE="offline",PRODUCT="offline",BRAND="offline",MODEL="offline",FINGERPRINT="offline"; public static class VERSION { public static int SDK_INT=35; public static String RELEASE="offline"; } public static class VERSION_CODES { public static final int M=23,N=24,O=26,Q=29; } }`,
'android/os/Looper.java': `package android.os; public class Looper { static final Looper MAIN=new Looper(); public static Looper getMainLooper(){return MAIN;} public static Looper myLooper(){return MAIN;} }`,
'android/os/Handler.java': `package android.os; import java.util.*; public class Handler { public static final List<Runnable> delayed=new ArrayList<>(); public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;} public boolean postDelayed(Runnable r,long ms){delayed.add(r);return true;} public void removeCallbacks(Runnable r){delayed.remove(r);} }`,
'android/os/Bundle.java': `package android.os; public class Bundle { public void putInt(String k,int v){} }`,
'android/util/Log.java': `package android.util; public class Log { public static int i(String t,String m){return 0;} public static int w(String t,String m){return 0;} public static int e(String t,String m){return 0;} }`,
'android/util/Base64.java': `package android.util; public class Base64 { public static final int NO_WRAP=2; public static String encodeToString(byte[] b,int f){return java.util.Base64.getEncoder().encodeToString(b);} }`,
'android/Manifest.java': `package android; public class Manifest { public static class permission { public static final String ACCESS_FINE_LOCATION="location",ACCESS_COARSE_LOCATION="coarse-location",POST_NOTIFICATIONS="notifications"; } }`,
'android/R.java': `package android; public class R { public static class drawable { public static final int ic_menu_camera=1,ic_menu_close_clear_cancel=2; } }`,
'android/content/Context.java': `package android.content; import java.util.*; public class Context { public static final String NSD_SERVICE="servicediscovery",MEDIA_PROJECTION_SERVICE="projection",NOTIFICATION_SERVICE="notification",WIFI_SERVICE="wifi",WIFI_P2P_SERVICE="p2p",CONNECTIVITY_SERVICE="connectivity",LOCATION_SERVICE="location"; public static final int MODE_PRIVATE=0,RECEIVER_NOT_EXPORTED=4; public static int fgsStarts; public static Intent delivered; public static boolean denyStart; public final Map<String,Object> services=new HashMap<>(); public final Map<String,SharedPreferences> stores=new HashMap<>(); public Context getApplicationContext(){return this;} public Object getSystemService(String key){return services.get(key);} public String getString(int id){return "offline-stop";} public String getPackageName(){return "offline.cast";} public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();} public final Set<String> deniedPermissions=new HashSet<>(); public int checkSelfPermission(String p){return deniedPermissions.contains(p)?-1:0;} public SharedPreferences getSharedPreferences(String n,int m){return stores.computeIfAbsent(n,k->new MemoryPreferences());} public ComponentName startForegroundService(Intent i){fgsStarts++;delivered=i;if(denyStart)throw new SecurityException();return null;} public ComponentName startService(Intent i){return startForegroundService(i);} public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){return null;} public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,int flags){return null;} public void unregisterReceiver(BroadcastReceiver r){} }`,
'android/content/MemoryPreferences.java': `package android.content; import java.util.*; public class MemoryPreferences implements SharedPreferences { public static boolean commitOk=true; Map<String,Object> values=new HashMap<>(); public Map<String,?> getAll(){return values;} public String getString(String k,String d){return (String)values.getOrDefault(k,d);} public Set<String> getStringSet(String k,Set<String>d){return d;} public int getInt(String k,int d){return d;} public long getLong(String k,long d){return d;} public float getFloat(String k,float d){return d;} public boolean getBoolean(String k,boolean d){return d;} public boolean contains(String k){return values.containsKey(k);} public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){} public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){} public Editor edit(){return new E();} class E implements Editor { Map<String,Object> next=new HashMap<>(values); public Editor putString(String k,String v){next.put(k,v);return this;} public Editor putStringSet(String k,Set<String>v){return this;} public Editor putInt(String k,int v){return this;} public Editor putLong(String k,long v){return this;} public Editor putFloat(String k,float v){return this;} public Editor putBoolean(String k,boolean v){return this;} public Editor remove(String k){next.remove(k);return this;} public Editor clear(){next.clear();return this;} public boolean commit(){if(commitOk)values=next;return commitOk;} public void apply(){values=next;} } }`,
'android/content/Intent.java': `package android.content; import java.util.*; public class Intent { String action; Map<String,Object> extra=new HashMap<>(); public Intent(){} public Intent(Context c,Class<?> t){} public Intent setAction(String a){action=a;return this;} public String getAction(){return action;} public Intent putExtra(String k,String v){extra.put(k,v);return this;} public Intent putExtra(String k,int v){extra.put(k,v);return this;} public Intent putExtra(String k,android.os.Parcelable v){extra.put(k,v);return this;} public Intent putExtra(String k,Intent v){extra.put(k,v);return this;} public Intent putExtra(String k,long v){extra.put(k,v);return this;} public long getLongExtra(String k,long d){return (Long)extra.getOrDefault(k,d);} public int getIntExtra(String k,int d){return (Integer)extra.getOrDefault(k,d);} public String getStringExtra(String k){return (String)extra.get(k);} @SuppressWarnings("unchecked") public <T> T getParcelableExtra(String k){return (T)extra.get(k);} }`,
'android/content/IntentFilter.java': `package android.content; public class IntentFilter {public void addAction(String s){} }`,
'android/content/BroadcastReceiver.java': `package android.content; public abstract class BroadcastReceiver {public abstract void onReceive(Context c,Intent i);} `,
'android/content/pm/PackageManager.java': `package android.content.pm; public class PackageManager { public static final int PERMISSION_GRANTED=0; public static final String FEATURE_WIFI_DIRECT="p2p"; public static boolean wifiDirect=true; public boolean hasSystemFeature(String f){return !FEATURE_WIFI_DIRECT.equals(f)||wifiDirect;} public android.content.Intent getLaunchIntentForPackage(String p){return null;} public PackageInfo getPackageInfo(String p,int f)throws NameNotFoundException{return new PackageInfo();} public static class NameNotFoundException extends Exception{} }`,
'android/content/pm/PackageInfo.java': `package android.content.pm; public class PackageInfo {public int versionCode=1;} `,
'android/app/Activity.java': `package android.app; public class Activity extends android.content.Context { public static final int RESULT_OK=-1; public int requests,permissionRequests,permissionCode; public String[] requestedPermissions; public void startActivityForResult(android.content.Intent i,int code){requests++;} public void requestPermissions(String[] p,int code){permissionRequests++;requestedPermissions=p.clone();permissionCode=code;} }`,
'android/app/Service.java': `package android.app; import android.content.*; public class Service extends Context { public static final int START_NOT_STICKY=2,STOP_FOREGROUND_REMOVE=1; public int stopped,foreground,removed; public boolean denyForeground; public Notification last; public void onCreate(){} public void onDestroy(){} public android.os.IBinder onBind(Intent i){return null;} public int onStartCommand(Intent i,int flags,int id){return 2;} public void stopSelf(){stopped++;} public void startForeground(int id,Notification n){if(denyForeground)throw new SecurityException();foreground++;last=n;} public void startForeground(int id,Notification n,int type){startForeground(id,n);} public void stopForeground(int f){removed++;} public void stopForeground(boolean f){removed++;} }`,
'android/app/Notification.java': `package android.app; public class Notification { public android.app.PendingIntent stop; public static class Builder { Notification n=new Notification(); public Builder(android.content.Context c){} public Builder(android.content.Context c,String ch){} public Builder setContentTitle(String s){return this;} public Builder setContentText(String s){return this;} public Builder setSmallIcon(int i){return this;} public Builder setOngoing(boolean b){return this;} public Builder setShowWhen(boolean b){return this;} public Builder setContentIntent(PendingIntent p){return this;} public Builder addAction(int i,CharSequence s,PendingIntent p){n.stop=p;return this;} public Notification build(){return n;} } }`,
'android/app/PendingIntent.java': `package android.app; public class PendingIntent { public static final int FLAG_UPDATE_CURRENT=1,FLAG_IMMUTABLE=2; public android.content.Intent intent; public static PendingIntent getActivity(android.content.Context c,int r,android.content.Intent i,int f){return getService(c,r,i,f);} public static PendingIntent getService(android.content.Context c,int r,android.content.Intent i,int f){PendingIntent p=new PendingIntent();p.intent=i;return p;} }`,
'android/app/NotificationManager.java': `package android.app; public class NotificationManager { public static final int IMPORTANCE_NONE=0,IMPORTANCE_LOW=2; public boolean enabled=true;private final java.util.Map<String,NotificationChannel> channels=new java.util.HashMap<>();public NotificationChannel getNotificationChannel(String id){return channels.get(id);} public boolean areNotificationsEnabled(){return enabled;} public void createNotificationChannel(NotificationChannel c){channels.putIfAbsent(c.getId(),c);} public void notify(int id,Notification n){} }`,
'android/app/NotificationChannel.java': `package android.app; public class NotificationChannel {private final String id;private int importance;public NotificationChannel(String id,String name,int importance){this.id=id;this.importance=importance;}public String getId(){return id;}public int getImportance(){return importance;}public void setImportance(int value){importance=value;} public void setDescription(String s){} public void setShowBadge(boolean b){} }`,
'android/view/Surface.java': `package android.view; public class Surface {public boolean released; public void release(){released=true;} }`,
'android/hardware/display/DisplayManager.java': `package android.hardware.display; public class DisplayManager {public static final int VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR=16;} `,
'android/hardware/display/VirtualDisplay.java': `package android.hardware.display; public class VirtualDisplay {public int resized,released; public android.view.Surface surface; public void resize(int w,int h,int dpi){resized++;} public void setSurface(android.view.Surface s){surface=s;} public void release(){released++;} }`,
'android/media/projection/MediaProjection.java': `package android.media.projection; import android.hardware.display.VirtualDisplay; public class MediaProjection { public int creates,stops,registers; public boolean rejectDisplay,rejectRegister; public Callback callback; public VirtualDisplay display; public static abstract class Callback { public void onStop(){} } public void registerCallback(Callback c,android.os.Handler h){if(rejectRegister)throw new SecurityException();registers++;callback=c;} public void unregisterCallback(Callback c){if(callback==c)callback=null;} public VirtualDisplay createVirtualDisplay(String n,int w,int h,int dpi,int flags,android.view.Surface s,VirtualDisplay.Callback c,android.os.Handler handler){if(++creates>1||callback==null||rejectDisplay)throw new SecurityException();display=new VirtualDisplay();display.surface=s;return display;} public void stop(){stops++;if(callback!=null)callback.onStop();} }`.replace('VirtualDisplay.Callback c','Object c'),
'android/media/projection/MediaProjectionConfig.java': `package android.media.projection; public final class MediaProjectionConfig { private MediaProjectionConfig(){} public static MediaProjectionConfig createConfigForDefaultDisplay(){return new MediaProjectionConfig();} }`,
'android/media/projection/MediaProjectionManager.java': `package android.media.projection; public class MediaProjectionManager {public MediaProjection next=new MediaProjection(); public boolean reject; public boolean fullDisplay;public android.content.Intent createScreenCaptureIntent(){return new android.content.Intent();} public android.content.Intent createScreenCaptureIntent(MediaProjectionConfig config){fullDisplay=config!=null;return new android.content.Intent();} public MediaProjection getMediaProjection(int code,android.content.Intent data){if(reject)throw new SecurityException();return next;} }`,
'android/media/MediaFormat.java': `package android.media; import java.util.*; public class MediaFormat { public static final String KEY_COLOR_FORMAT="color",KEY_BIT_RATE="rate",KEY_FRAME_RATE="fps",KEY_I_FRAME_INTERVAL="interval",KEY_PROFILE="profile",KEY_LEVEL="level",KEY_BITRATE_MODE="mode",KEY_PRIORITY="priority",KEY_WIDTH="width",KEY_HEIGHT="height"; Map<String,Object> values=new HashMap<>(); public static MediaFormat createVideoFormat(String m,int w,int h){return new MediaFormat();} public void setInteger(String k,int v){values.put(k,v);} public void setFloat(String k,float v){values.put(k,v);} public boolean containsKey(String k){return values.containsKey(k);} public int getInteger(String k){return (Integer)values.get(k);} public void setByteBuffer(String k,java.nio.ByteBuffer v){values.put(k,v);} public java.nio.ByteBuffer getByteBuffer(String k){return (java.nio.ByteBuffer)values.get(k);} }`,
'android/media/MediaCodecList.java': `package android.media; public class MediaCodecList {public static final int REGULAR_CODECS=0; public MediaCodecList(int n){} public String findEncoderForFormat(MediaFormat f){return "offline-avc";} public MediaCodecInfo[] getCodecInfos(){return new MediaCodecInfo[0];} }`,
'android/media/MediaCodecInfo.java': `package android.media; public class MediaCodecInfo {public boolean isEncoder(){return true;} public String[] getSupportedTypes(){return new String[]{"video/avc"};} public String getName(){return "offline";} public boolean isHardwareAccelerated(){return true;} public static class CodecProfileLevel {public static final int AVCProfileBaseline=1;} }`,
'android/media/MediaCodec.java': `package android.media; public class MediaCodec { public static final int CONFIGURE_FLAG_ENCODE=1,INFO_OUTPUT_FORMAT_CHANGED=-2,INFO_TRY_AGAIN_LATER=-1,BUFFER_FLAG_CODEC_CONFIG=2,BUFFER_FLAG_KEY_FRAME=1; public static int created; public static MediaCodec createByCodecName(String n)throws java.io.IOException{created++;return new MediaCodec();} public void configure(MediaFormat f,android.view.Surface s,Object crypto,int flags){} public void reset(){} public android.view.Surface createInputSurface(){return new android.view.Surface();} public void start(){} public void stop(){} public void release(){} public int dequeueOutputBuffer(BufferInfo i,long t){try{Thread.sleep(2);}catch(InterruptedException e){}return -1;} public java.nio.ByteBuffer getOutputBuffer(int i){return null;} public void releaseOutputBuffer(int i,boolean r){} public MediaFormat getOutputFormat(){return new MediaFormat();} public void setParameters(android.os.Bundle b){} public static class BufferInfo {public int flags,size,offset;public long presentationTimeUs;} }`,
'android/net/Uri.java': `package android.net; public class Uri {java.net.URI uri; public static Uri parse(String s){Uri u=new Uri();u.uri=java.net.URI.create(s);return u;} public String getScheme(){return uri.getScheme();} public String getHost(){return uri.getHost();} public int getPort(){return uri.getPort();} public String getPath(){return uri.getPath();} }`,
'android/location/LocationManager.java': `package android.location; public class LocationManager {public static final String GPS_PROVIDER="gps",NETWORK_PROVIDER="network";public boolean enabled=true;public boolean isLocationEnabled(){return enabled;}public boolean isProviderEnabled(String provider){return enabled;} }`,
'android/net/wifi/WifiManager.java': `package android.net.wifi; public class WifiManager {public static final String UNKNOWN_SSID="<unknown ssid>";public WifiInfo info;public int infoReads;public boolean isWifiEnabled(){return true;}public WifiInfo getConnectionInfo(){infoReads++;return info;} }`,
'android/net/wifi/WifiInfo.java': `package android.net.wifi; public class WifiInfo {public String ssid;public int ipAddress;public String getSSID(){return ssid;}public int getIpAddress(){return ipAddress;} }`,
'android/net/wifi/WpsInfo.java': `package android.net.wifi; public class WpsInfo {public static final int PBC=0;public int setup;} `,
'android/net/wifi/p2p/WifiP2pConfig.java': `package android.net.wifi.p2p; public class WifiP2pConfig {public String deviceAddress;public android.net.wifi.WpsInfo wps=new android.net.wifi.WpsInfo();public int groupOwnerIntent;} `,
'android/net/wifi/p2p/WifiP2pDevice.java': `package android.net.wifi.p2p; public class WifiP2pDevice {public String deviceAddress;} `,
'android/net/wifi/p2p/WifiP2pDeviceList.java': `package android.net.wifi.p2p; public class WifiP2pDeviceList {public java.util.List<WifiP2pDevice> peers=new java.util.ArrayList<>();public java.util.Collection<WifiP2pDevice> getDeviceList(){return peers;} }`,
 'android/net/wifi/p2p/WifiP2pInfo.java': `package android.net.wifi.p2p; public class WifiP2pInfo {public boolean groupFormed,isGroupOwner;public java.net.InetAddress groupOwnerAddress;} `,
 'android/net/wifi/p2p/WifiP2pGroup.java': `package android.net.wifi.p2p; public class WifiP2pGroup {public WifiP2pDevice owner=new WifiP2pDevice();public boolean groupOwner;public String getInterface(){return "p2p-fixture";}public WifiP2pDevice getOwner(){return owner;}public boolean isGroupOwner(){return groupOwner;} }`,
 'android/net/wifi/p2p/WifiP2pManager.java': `package android.net.wifi.p2p; public class WifiP2pManager {public static final String WIFI_P2P_STATE_CHANGED_ACTION="state",WIFI_P2P_CONNECTION_CHANGED_ACTION="connection",WIFI_P2P_PEERS_CHANGED_ACTION="peers",WIFI_P2P_DISCOVERY_CHANGED_ACTION="discovery",EXTRA_WIFI_STATE="state",EXTRA_NETWORK_INFO="net",EXTRA_DISCOVERY_STATE="discovery";public static final int WIFI_P2P_STATE_DISABLED=1,WIFI_P2P_STATE_ENABLED=2,WIFI_P2P_DISCOVERY_STOPPED=1,WIFI_P2P_DISCOVERY_STARTED=2; public int connects,removes,discoveries,infos;public WifiP2pGroup group;public boolean holdGroup;public GroupInfoListener groupCallback;public WifiP2pDeviceList list=new WifiP2pDeviceList();public Channel initialize(android.content.Context c,android.os.Looper l,ChannelListener cb){return new Channel();}public void removeGroup(Channel c,ActionListener l){removes++;l.onSuccess();}public void discoverPeers(Channel c,ActionListener l){discoveries++;l.onSuccess();}public void connect(Channel c,WifiP2pConfig config,ActionListener l){connects++;l.onSuccess();}public void requestPeers(Channel c,PeerListListener l){l.onPeersAvailable(list);}public void requestGroupInfo(Channel c,GroupInfoListener l){groupCallback=l;if(!holdGroup)l.onGroupInfoAvailable(group);}public void requestConnectionInfo(Channel c,ConnectionInfoListener l){infos++;}public static class Channel{}public interface ChannelListener {void onChannelDisconnected();}public interface ActionListener {void onSuccess();void onFailure(int reason);}public interface PeerListListener {void onPeersAvailable(WifiP2pDeviceList peers);}public interface ConnectionInfoListener {void onConnectionInfoAvailable(WifiP2pInfo info);}public interface GroupInfoListener {void onGroupInfoAvailable(WifiP2pGroup group);} }`,
'android/net/ConnectivityManager.java': `package android.net; public class ConnectivityManager {public Network[] networks=new Network[0];public boolean denied;public Network[] getAllNetworks(){if(denied)throw new SecurityException();return networks;}public NetworkCapabilities getNetworkCapabilities(Network n){return n.caps;}public LinkProperties getLinkProperties(Network n){return n.properties;} }`,
'android/webkit/WebView.java': `package android.webkit; public class WebView {public final java.util.List<String> scripts=new java.util.ArrayList<>();public android.content.Context getContext(){return new android.content.Context();}public void addJavascriptInterface(Object o,String n){}public void evaluateJavascript(String js,ValueCallback<String> c){scripts.add(js);} }`,
};
Object.assign(mocks, encoderBoundaries);
const boundary = String.raw`package io.github.lswlc33.zeehowebnext.cast;
import java.net.*; import java.io.*; import java.util.concurrent.*;
class OfflineSocket extends Socket {
    static volatile CountDownLatch readStarted=new CountDownLatch(1), release=new CountDownLatch(1);
    static volatile int connects; static boolean acceptStatus=true; volatile boolean closed; SocketAddress bound; InetAddress peer;
    public void bind(SocketAddress address){bound=address;}
    public InetAddress getInetAddress(){try{return peer==null?InetAddress.getByName("192.0.2.1"):peer;}catch(Exception error){throw new AssertionError(error);}}
    public void connect(SocketAddress a,int timeout){if(OfflineServerSocket.binds<3)throw new AssertionError("all three listeners must bind before probe connect");connects++;}
    public void setSoTimeout(int t){} public void setTcpNoDelay(boolean b){}
    public OutputStream getOutputStream(){return new ByteArrayOutputStream();}
    public InputStream getInputStream(){return new ByteArrayInputStream(reply()) {boolean waiting;
        public synchronized int read(byte[] b,int off,int len) {if(!waiting){waiting=true;if(OfflineServerSocket.binds<3)throw new AssertionError("all listeners must precede announcement");readStarted.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(Exception e){throw new AssertionError(e);}}return super.read(b,off,len);} };}
    static byte[] reply(){try{return CastWire.ControlFrame.json(CastWire.STATUS_PROBE_RESPONSE,"{\"status\":"+acceptStatus+"}").toBytes();}catch(Exception e){throw new AssertionError(e);}}
    public void close(){closed=true;} public boolean isClosed(){return closed;}
}
class OfflineServerSocket extends ServerSocket {
    static volatile int binds; volatile boolean closed; int port;
    static final java.util.Map<Integer,java.util.concurrent.BlockingQueue<Socket>> queues=new ConcurrentHashMap<>();
    static void offer(int port,Socket socket){queues.computeIfAbsent(port,key->new LinkedBlockingQueue<>()).add(socket);}
    OfflineServerSocket() throws IOException {super();}
    public void bind(SocketAddress a){port=((InetSocketAddress)a).getPort();queues.computeIfAbsent(port,key->new LinkedBlockingQueue<>());binds++;} public void setReuseAddress(boolean b){} public void setSoTimeout(int t){}
    public Socket accept() throws IOException {if(closed)throw new SocketException("closed");try{Socket socket=queues.get(port).poll(4,TimeUnit.MILLISECONDS);if(socket!=null)return socket;}catch(InterruptedException ignored){}throw new SocketTimeoutException();}
    public void close(){closed=true;} public boolean isClosed(){return closed;}
}

class OfflineInterfaceAddress {
    final InetAddress address; final short prefix;
    OfflineInterfaceAddress(String address,int prefix)throws Exception{this.address=InetAddress.getByName(address);this.prefix=(short)prefix;}
    InetAddress getAddress(){return address;} short getNetworkPrefixLength(){return prefix;}
}
class OfflineNetworkInterface {
    static final java.util.List<OfflineNetworkInterface> interfaces=new java.util.ArrayList<>();
    final String name; final java.util.List<OfflineInterfaceAddress> addresses=new java.util.ArrayList<>();
    OfflineNetworkInterface(String name,String address,int prefix)throws Exception{this.name=name;addresses.add(new OfflineInterfaceAddress(address,prefix));}
    static java.util.Enumeration<OfflineNetworkInterface> getNetworkInterfaces(){return java.util.Collections.enumeration(interfaces);}
    boolean isUp(){return true;} boolean isLoopback(){return false;} String getName(){return name;}
    java.util.List<OfflineInterfaceAddress> getInterfaceAddresses(){return addresses;}
}

class BoundFactory extends javax.net.SocketFactory {
    int creates;
    public Socket createSocket(){creates++;return new OfflineSocket();}
    public Socket createSocket(String h,int p){throw new AssertionError("unused overload");}
    public Socket createSocket(InetAddress h,int p){throw new AssertionError("unused overload");}
    public Socket createSocket(String h,int p,InetAddress l,int lp){throw new AssertionError("unused overload");}
    public Socket createSocket(InetAddress h,int p,InetAddress l,int lp){throw new AssertionError("unused overload");}
}
`;
const cases = String.raw`package io.github.lswlc33.zeehowebnext.cast;
import io.github.lswlc33.zeehowebnext.AppLog;
import android.app.*;import android.content.*;import android.media.projection.*;import android.os.*;import android.net.wifi.p2p.*;import org.json.*;import java.io.*;import java.net.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;
public class CastLifecycleCase {
 static int checks,observerChecks;static void check(boolean b,String label){checks++;if(!b)throw new AssertionError(label);}
 static void observerCheck(boolean b,String label){observerChecks++;if(!b)throw new AssertionError(label);}
 static long observed(String category,String phase){return AppLog.events.stream().filter(e->category.equals(e.category)&&phase.equals(e.phase)).count();}
 static AppLog.Event lastObserved(String category,String phase){return AppLog.events.stream().filter(e->category.equals(e.category)&&phase.equals(e.phase)).reduce((first,last)->last).orElseThrow(()->new AssertionError("missing observer "+category+"/"+phase));}
 static Object field(Object o,String n)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static void set(Object o,String n,Object v)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
 static Object call(Object o,String n,Class<?>[] types,Object...args)throws Exception{var m=o.getClass().getDeclaredMethod(n,types);m.setAccessible(true);return m.invoke(o,args);}
 static CastProfile profile()throws Exception{return CastProfile.parse("v=1&action=9&modelid=MOCK&ssid=MOCK-network&pwd=mock-pass&mac=AA:BB:CC:DD:EE:FF").profile;}
 static Context context(){Context c=new Context();c.services.put(Context.WIFI_SERVICE,new android.net.wifi.WifiManager());c.services.put(Context.WIFI_P2P_SERVICE,new WifiP2pManager());try {android.net.Network network=new android.net.Network();network.factory=new BoundFactory();android.net.LinkAddress source=new android.net.LinkAddress();source.address=InetAddress.getByName("192.0.2.2");network.properties.addresses.add(source);android.net.ConnectivityManager cm=new android.net.ConnectivityManager();cm.networks=new android.net.Network[]{network};c.services.put(Context.CONNECTIVITY_SERVICE,cm);}catch(Exception e){throw new AssertionError(e);}return c;}
 static CastService service(MediaProjectionManager manager){CastService s=new CastService();s.services.put(Context.WIFI_SERVICE,new android.net.wifi.WifiManager());s.services.put(Context.WIFI_P2P_SERVICE,new WifiP2pManager());s.services.put(Context.MEDIA_PROJECTION_SERVICE,manager);s.services.put(Context.NOTIFICATION_SERVICE,new NotificationManager());s.onCreate();return s;}
 static Intent consent(){Context c=new Context();CastService.deliverProjectionResult(c,-1,new Intent());return Context.delivered;}
 static class Callback implements CastP2pLink.Callback {int errors,ready,wifiReady;String error,detail;public void onError(String c,String d){errors++;error=c;detail=d;}public void onPhase(String p,String r){if(CastP2pLink.PHASE_WIFI_READY.equals(p))wifiReady++;}public void onProbed(String h,long e){}public void onListenersReady(){ready++;}public void onSocket(int p,Socket s){}public void onLog(String e,JSONObject d){} }
 static void waitFor(java.util.function.BooleanSupplier ready)throws Exception{long end=System.currentTimeMillis()+2000;while(!ready.getAsBoolean()&&System.currentTimeMillis()<end)Thread.sleep(5);check(ready.getAsBoolean(),"worker completed");}
 public static void main(String[] args)throws Exception {
   byte[] annex={0,0,0,1,0x65,42};
   check(CastEncoder.toAnnexB(annex)==annex,"AnnexB preserved without copying");
   byte[] shortStart={0,0,1,0x41,42};
   check(CastEncoder.toAnnexB(shortStart)==shortStart,"three-byte AnnexB preserved");
   byte[] ambiguous=new byte[262];ambiguous[2]=1;ambiguous[3]=2;ambiguous[4]=0x65;
   check(CastEncoder.toAnnexB(ambiguous)[3]==1,"AVCC 258-byte NAL not mistaken for three-byte AnnexB");
   byte[] avcc={0,0,0,2,0x67,42,0,0,0,2,0x68,43,0,0,0,2,0x65,44};
   byte[] converted=CastEncoder.toAnnexB(avcc);
   check(CastEncoder.hasSpsPps(converted)&&CastEncoder.containsNalType(converted,5),"AVCC SPS/PPS/IDR converted together");
   check(avcc[3]==2&&converted[3]==1,"AVCC source not modified");
   check(CastEncoder.toAnnexB(new byte[0]).length==0,"missing optional CSD accepted");
   for(byte[] bad:new byte[][]{{0,0,0,3,0x65},{0,0,0,0},{-1,-1,-1,-1},{0,0,0,2,0x41,42,0},{0,0,1},{0,0,0,1},{0,0,1,0,0,1,0x41},{0,0,0,1,0x41,42,0,0,1},{0,0,0,1,0x41,42,0,0,0,1}}){
     try{CastEncoder.toAnnexB(bad);throw new AssertionError("invalid AVC accepted");}catch(IllegalArgumentException expected){check(true,"malformed AVC rejected");}
   }
   AppLog.reset();CastService.clearAppLogDiagnostics();
   Activity a=new Activity();a.services.put(Context.MEDIA_PROJECTION_SERVICE,new MediaProjectionManager());ZeehoCastBridge b=new ZeehoCastBridge(a,null);b.setDocumentTrusted(true);
   check(new JSONObject(b.requestProjection()).optBoolean("ok"),"request consent actual bridge");
   AppLog.Scope cancelledScope=lastObserved("action","requested").scope;
   b.onProjectionResult(ZeehoCastBridge.REQUEST_PROJECTION,0,null);check(Context.fgsStarts==0,"cancel must not start FGS");check(a.requests==1,"cancel must not re-request consent");
   observerCheck(observed("action","cancelled")==1&&lastObserved("action","cancelled").scope==cancelledScope,"cancelled projection result keeps requested scope");
   b.requestProjection();b.stop();b.onProjectionResult(ZeehoCastBridge.REQUEST_PROJECTION,-1,new Intent());check(Context.fgsStarts==0,"late accepted consent after stop ignored");
   observerCheck(observed("action","stale")==1&&observed("action","accepted")==0,"late accepted permission reports stale, never accepted");
   check(new JSONObject(b.pair(profile().toJson().toString())).optBoolean("ok"),"pair actual private persistence");String saved=b.getStatus();check(!saved.contains("mock-pass")&&saved.contains("savedProfile"),"restore summary never returns password");
   b.setDocumentTrusted(false);check(!new JSONObject(b.getStatus()).optBoolean("ok"),"untrusted document cannot recover profile");b.setDocumentTrusted(true);
   // 2026-10-31 周审修复：forget 的删除改为 apply()（主线程不做同步落盘），apply 没有
   // 同步失败语义——夹具的 apply 即使 commitOk=false 也立即生效（与真机一致：内存已删）。
   // 所以「commitOk=false」不再能让 forget 回失败；新契约是无论刷盘是否延迟都返回成功，
   // 且进程内立刻读不到旧材料。
   MemoryPreferences.commitOk=false;check(new JSONObject(b.forgetProfile()).optBoolean("ok")&&!a.getSharedPreferences(ZeehoCastBridge.PREFS_NAME,0).contains(ZeehoCastBridge.KEY_LAST_PROFILE),"forget apply succeeds and deletes in-memory profile even when disk flush is deferred");MemoryPreferences.commitOk=true;check(new JSONObject(b.forgetProfile()).optBoolean("ok"),"forget accepted");check(!a.getSharedPreferences(ZeehoCastBridge.PREFS_NAME,0).contains(ZeehoCastBridge.KEY_LAST_PROFILE),"forget deletes native stored profile");
   check(!ZeehoCastShell.sameOrigin(android.net.Uri.parse("https://panel.test:444"),android.net.Uri.parse("https://panel.test")),"camera different port rejected");check(ZeehoCastShell.sameOrigin(android.net.Uri.parse("https://panel.test:443"),android.net.Uri.parse("https://panel.test")),"camera default port equivalent");
   Intent queued=consent();CastService.stopSession(a);CastService late=service(new MediaProjectionManager());late.onStartCommand(queued,0,1);check(late.foreground==0&&late.stopped>0,"delivered consent cancelled before service creation cannot start capture");late.onDestroy();
   MediaProjectionManager manager=new MediaProjectionManager();CastService s=service(manager);s.onStartCommand(new Intent().setAction(CastService.ACTION_PROJECTION_RESULT),0,1);check(s.foreground==0&&s.stopped>0&&s.removed>0,"invalid consent stops before FGS");s.onDestroy();
    check(CastService.deliverProjectionResultWithReceipt(a,0,null)==0L&&!CastService.isProjectionReady(0L),"denied consent has no ready receipt");
    manager=new MediaProjectionManager();s=service(manager);
    long firstReceipt=CastService.deliverProjectionResultWithReceipt(a,-1,new Intent());Intent firstDelivery=Context.delivered;
    check(firstReceipt!=0L&&!CastService.isProjectionReady(firstReceipt),"accepted delivery is not ready before service consumption");
    s.onStartCommand(firstDelivery,0,1);check(CastService.isProjectionReady(firstReceipt),"consumed consent makes its exact receipt ready");
    long secondReceipt=CastService.deliverProjectionResultWithReceipt(a,-1,new Intent());Intent secondDelivery=Context.delivered;
    check(secondReceipt!=firstReceipt&&CastService.isProjectionReady()&&!CastService.isProjectionReady(secondReceipt),"old ready projection cannot satisfy newly delivered consent");
    manager.next=new android.media.projection.MediaProjection();s.onStartCommand(secondDelivery,0,2);
    check(!CastService.isProjectionReady(firstReceipt)&&CastService.isProjectionReady(secondReceipt),"replacement readiness belongs only to the new consent receipt");
    CastService.stopSession(a);check(!CastService.isProjectionReady(secondReceipt),"stop invalidates the consumed ready receipt");s.onDestroy();
    long cancelledReceipt=CastService.deliverProjectionResultWithReceipt(a,-1,new Intent());Intent cancelledDelivery=Context.delivered;CastService.stopSession(a);
    manager=new MediaProjectionManager();s=service(manager);s.onStartCommand(cancelledDelivery,0,1);
    check(!CastService.isProjectionReady(cancelledReceipt)&&manager.next.registers==0,"cancelled queued receipt cannot become ready after late delivery");s.onDestroy();
   manager=new MediaProjectionManager();manager.reject=true;s=service(manager);s.onStartCommand(consent(),0,1);check(s.stopped>0&&s.removed>0&&Handler.delayed.isEmpty(),"getProjection failure fully ends service/timeouts");s.onDestroy();
   manager=new MediaProjectionManager();s=service(manager);s.denyForeground=true;s.onStartCommand(consent(),0,1);check(s.stopped>0&&s.removed>0&&manager.next.registers==0,"FGS security rejection ends service before projection");s.onDestroy();
   manager=new MediaProjectionManager();s=service(manager);s.onStartCommand(consent(),0,1);b.pair(profile().toJson().toString());check(new JSONObject(b.start("{}")).optBoolean("ok")&&CastService.isSessionActive(),"bridge starts restored native profile through real service action");check(!new JSONObject(b.start("{}")).optBoolean("ok")&&CastService.isSessionActive(),"duplicate bridge start rejects without stopping active session");b.stop();s.onDestroy();
   manager=new MediaProjectionManager();s=service(manager);s.onStartCommand(consent(),0,1);s.onStartCommand(new Intent().setAction(CastService.ACTION_START).putExtra(CastService.EXTRA_OPTIONS,"bad-json"),0,2);check(s.stopped>0&&!CastService.isProjectionReady()&&Handler.delayed.isEmpty(),"invalid production start cleans pending projection/timeouts");s.onDestroy();
   manager=new MediaProjectionManager();manager.next.rejectRegister=true;s=service(manager);s.onStartCommand(consent(),0,1);check(s.stopped>0&&manager.next.stops==1,"callback registration failure releases projection and ends service");s.onDestroy();
   manager=new MediaProjectionManager();manager.next.rejectDisplay=true;s=service(manager);s.onStartCommand(consent(),0,1);set(s,"sessionActive",true);set(s,"sessionId",1L);((AtomicLong)field(s,"sessionSerial")).set(1);check(!s.onStartCasting()&&manager.next.creates==1&&manager.next.stops==1&&!CastService.isProjectionReady(),"createVD rejection ends authorization, cannot reuse old token");s.onDestroy();
   manager=new MediaProjectionManager();s=service(manager);s.onStartCommand(consent(),0,1);check(manager.next.registers==1&&s.last.stop!=null,"projection callback and notification stop action installed");check(CastService.ACTION_STOP.equals(s.last.stop.intent.getAction()),"notification stop reaches service action");
   set(s,"sessionActive",true);set(s,"sessionId",1L);((AtomicLong)field(s,"sessionSerial")).set(1);
   CastWire.MediaFrame ws = CastWire.MediaFrame.read(new ByteArrayInputStream(java.util.HexFormat.of().parseHex(
           "10002000000000000004e8013c000000020000000200000000000000000060000001000000000000")));
   CastWire.CaptureConfig high = CastWire.CaptureConfig.parse(ws.body);
   check(s.currentPlan().fps == 30 && s.currentPlan().bitrate == 2621440, "without negotiation use ordinary performance");
   for (int[] partial : new int[][]{{60, 2097152}, {30, 6291456}, {0, 2097152}}) {
     CastTiers.Plan ordinary = s.onConfigure(new CastWire.CaptureConfig(1024, 488, partial[0], 2, partial[1], false));
     check(ordinary.fps == 30 && ordinary.bitrate == 2621440, "partial or legacy config cannot enable enhanced performance");
   }
   check(!new CastWire.CaptureConfig(1024, 488, 60, 1, 6291456, false).supportsEnhancedPerformance(),
       "a non-AVC config cannot enable enhanced performance");
   CastProfile wsProfile = profile();
   s.getSharedPreferences(CastService.PREFS_LEARNED, 0).edit().putString(wsProfile.p2pMac, CastTiers.BALANCED).apply();
   s.getSharedPreferences(CastService.PREFS_LEARNED, 0).edit().putString(wsProfile.p2pMac + ":60fps", CastTiers.BALANCED).apply();
   set(s, "profile", wsProfile); set(s, "automaticTier", true); set(s, "tier", CastTiers.BALANCED);
   CastTiers.Plan enhanced = s.onConfigure(high);
   check(enhanced.fps == 60 && enhanced.bitrate == 6291456 && enhanced.levelId == 1024,
       "firmware request enables 60fps/6Mbps/level 3.2 despite old learned tier");
   check(s.onConfigure(new CastWire.CaptureConfig(1024, 488, 0, 2, 2097152, false)).fps == 20,
       "legacy configuration restores the legacy learned tier");
   set(s, "automaticTier", false);
   CastTiers.Plan safe = s.onConfigure(high);
   check(safe.fps == 20 && safe.bitrate == 1572864, "enhanced firmware respects a manually selected low tier");
   CastTiers.Caps limits = new CastTiers.Caps();
   limits.maxFps = 30; limits.maxBitrate = 2000000;
   CastTiers.Plan capped = CastTiers.plan(high, CastTiers.PERFORMANCE, CastTiers.CHIPSET_GENERIC, limits);
   check(capped.fps == 30 && capped.bitrate == 2000000 && capped.levelId == 512,
       "enhanced plan respects caps and computes AVC level after FPS capping");
   set(s, "tier", CastTiers.PERFORMANCE);
   s.onConfigure(high);
   android.media.MediaCodec.maximumFps=30;
   check(s.onStartCasting() && s.currentPlan().fps==30 && manager.next.creates==1,
       "60 FPS initialization failure retries at 30 FPS using the single projection display");
   android.media.MediaCodec.maximumFps=60;
   set(s, "plan", enhanced);
   call(s,"handleEncoderFailure",new Class[]{String.class,String.class},CastErrors.ENCODER_UNAVAILABLE,"fixture runtime failure");
   check(s.currentPlan().fps==30 && manager.next.creates==1 && manager.next.stops==0,
       "60 FPS runtime failure downgrades once and retains projection authorization");
   s.onStartCommand(new Intent().setAction(CastService.ACTION_STOP),0,2);
   int stoppedCodecs=android.media.MediaCodec.created;
   call(s,"handleEncoderFailure",new Class[]{String.class,String.class},CastErrors.ENCODER_UNAVAILABLE,"late failure");
   check(android.media.MediaCodec.created==stoppedCodecs,"late encoder failure after stop cannot restart capture");
   s.onDestroy();
   manager=new MediaProjectionManager();s=service(manager);s.onStartCommand(consent(),0,1);
   set(s,"sessionActive",true);set(s,"sessionId",1L);((AtomicLong)field(s,"sessionSerial")).set(1);
   set(s, "tier", CastTiers.PERFORMANCE);
   set(s,"frameFormat","extended");CastFramePuller configuredPuller=new CastFramePuller(s,new AtomicLong(1));set(s,"framePuller",configuredPuller);
   s.onConfigure(new CastWire.CaptureConfig(1024,600,30,2,2097152,true));
   check(s.onStartCasting(),"service actual encoder/VD start");
   CastMediaChannel repeatedConfig=new CastMediaChannel(s,new AtomicLong(1));ByteArrayOutputStream ack=new ByteArrayOutputStream();
   call(repeatedConfig,"dispatch",new Class[]{CastWire.MediaFrame.class,OutputStream.class},new CastWire.MediaFrame(16,91,CastWire.CaptureConfig.build(800,480,20,2,2097152,false)),ack);
   CastWire.MediaFrame parsedAck=CastWire.MediaFrame.read(new ByteArrayInputStream(ack.toByteArray()));
   check(parsedAck.serial==91&&parsedAck.body[8]==1&&configuredPuller.isExtended()&&s.currentPlan().extended,"reverse duplicate16 ACK/data/plan preserve effective extended negotiation");
   ack.reset();call(repeatedConfig,"dispatch",new Class[]{CastWire.MediaFrame.class,OutputStream.class},new CastWire.MediaFrame(16,92,CastWire.CaptureConfig.build(1024,600,30,2,2097152,true)),ack);
   parsedAck=CastWire.MediaFrame.read(new ByteArrayInputStream(ack.toByteArray()));check(parsedAck.serial==92&&parsedAck.body[8]==1&&configuredPuller.isExtended(),"same-format repeated16 ACK remains consistent");
   int codecs=android.media.MediaCodec.created;check(s.onStartCasting()&&android.media.MediaCodec.created==codecs&&manager.next.creates==1,"duplicate112 cannot create encoder/VD");
   CastP2pLink link=new CastP2pLink(context(),new Callback(),(AtomicLong)field(s,"sessionSerial"));link.start(profile(),1);set(s,"p2p",link);set(s,"castingStartedAt",System.currentTimeMillis()-1000);set(s,"sentFramesTotal",2L);call(s,"handleMediaEnded",new Class[]{String.class},"early-drop");check(manager.next.stops==0&&manager.next.creates==1&&field(s,"virtualDisplay")!=null,"downgrade stops encoder only and retains sole VD/Projection");check(s.onStartCasting()&&manager.next.creates==1&&manager.next.display.resized==1,"downgrade restart resizes same VD not old token reuse");s.onStartCommand(new Intent().setAction(CastService.ACTION_STOP),0,2);check(manager.next.stops==1&&manager.next.display.released==1&&Handler.delayed.isEmpty(),"stop owns VD/Projection release and cancels all timeouts");s.onDestroy();
   AtomicLong serial=new AtomicLong(1);Context c=context();WifiP2pManager wifi=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);wifi.group=new android.net.wifi.p2p.WifiP2pGroup();wifi.group.owner.deviceAddress="aa:bb:cc:dd:ee:ff";
   link=new CastP2pLink(c,new Callback(),serial);link.start(profile(),1);check(wifi.removes==0&&wifi.discoveries==0&&wifi.infos==1,"existing target vehicle group reused without disconnect or rediscovery");link.stop();
   c=context();wifi=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);wifi.group=new android.net.wifi.p2p.WifiP2pGroup();wifi.group.owner.deviceAddress="11:22:33:44:55:66";
   link=new CastP2pLink(c,new Callback(),serial);link.start(profile(),1);check(wifi.removes==1&&wifi.discoveries==1&&wifi.infos==0,"unrelated P2P group not reused as target vehicle");link.stop();
   c=context();wifi=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);wifi.group=new android.net.wifi.p2p.WifiP2pGroup();wifi.group.owner.deviceAddress="AA:BB:CC:DD:EE:FF";wifi.group.groupOwner=true;
   link=new CastP2pLink(c,new Callback(),serial);link.start(profile(),1);check(wifi.removes==1&&wifi.discoveries==1&&wifi.infos==0,"phone-owned group cannot stand in for vehicle GO");link.stop();
   c=context();wifi=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);wifi.holdGroup=true;link=new CastP2pLink(c,new Callback(),serial);link.start(profile(),1);link.stop();int removed=wifi.removes;wifi.groupCallback.onGroupInfoAvailable(null);
   check(wifi.removes==removed&&wifi.discoveries==0&&wifi.infos==0,"late group callback after stop cannot reconnect");
   c=context();Callback cb=new Callback();link=new CastP2pLink(c,cb,serial);link.start(profile(),1);wifi=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);WifiP2pDevice device=new WifiP2pDevice();device.deviceAddress="AA:BB:CC:DD:EE:FF";wifi.list.peers.add(device);call(link,"requestPeers",new Class[]{});check(wifi.connects==1,"production anonymous callback reaches outer connect without recursion");
   set(link,"goInterface","p2p-fixture");call(link,"probe",new Class[]{String.class},"192.0.2.1");check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS),"probe reached offline blocked read");link.stop();OfflineSocket.release.countDown();Thread.sleep(50);check(OfflineServerSocket.binds==3&&cb.ready==0&&cb.errors==0,"stopped probe cannot reopen prebound listeners or report late failure");check(((OfflineSocket)fieldSocket()).closed,"stop actively closes probe socket");
   OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);OfflineSocket.connects=0;OfflineServerSocket.binds=0;cb=new Callback();link=new CastP2pLink(context(),cb,serial);link.start(profile(),1);set(link,"goInterface","p2p-fixture");call(link,"probe",new Class[]{String.class},"192.0.2.1");OfflineSocket.readStarted.await(2,TimeUnit.SECONDS);call(link,"probe",new Class[]{String.class},"192.0.2.1");check(OfflineSocket.connects==1,"duplicate group callback only one probe");OfflineSocket.release.countDown();final Callback latest=cb;waitFor(()->latest.ready==1);call(link,"openListeners",new Class[]{String.class},"192.0.2.1");check(OfflineServerSocket.binds==3&&cb.ready==1,"duplicate open guard only three listeners");link.closeListeners();Thread.sleep(30);check(cb.errors==0,"intentional listener close not port error");link.stop();
   byte[] frame=new CastWire.MediaFrame(16,7,new byte[30]).toBytes();
   // InputStream 的 checked timeout 用独立桩，header前 idle允许继续，body中途必须终止。
   class Timed extends InputStream {int pos,reads;public int read(){return -1;}public int read(byte[] out,int off,int len)throws IOException{if(++reads==2)throw new SocketTimeoutException();int n=Math.min(len,frame.length-pos);System.arraycopy(frame,pos,out,off,n);pos+=n;return n;}}
   try{CastWire.MediaFrame.read(new Timed());throw new AssertionError("body timeout allowed continue");}catch(SocketTimeoutException wrong){throw new AssertionError("body timeout must not be idle timeout");}catch(IOException expected){check(true,"body timeout terminal protocol error");}
   try{CastWire.MediaFrame.read(new InputStream(){public int read()throws IOException{throw new SocketTimeoutException();}public int read(byte[]b,int o,int l)throws IOException{throw new SocketTimeoutException();}});throw new AssertionError();}catch(SocketTimeoutException expected){check(true,"preheader idle timeout remains retryable");}
   p2pCompatibilityCases();
   CastParityCases.run();
   CastProtocolRegression.run();
   int functionalChecks=checks;
   wifiPermissionCases();int permissionChecks=checks-functionalChecks;
   wifiCases();stagedWifiCases();verifiedP2pCases();confirmedP2pCases();announcementPorts();discoveryCases();initialP2pCallbackCases();int wifiChecks=checks-functionalChecks-permissionChecks;
   // 只补真实 cast epoch/聚合/调用观察，不冒充真实 AppLog 磁盘或文字脱敏验收。
   castObserverEvidence();
   check(functionalChecks>=54,"original cast cases and focused compatibility cases execute");
   System.out.println("PASS full production cast lifecycle Android/Socket MOCK ("+functionalChecks+" original functional assertions + "+permissionChecks+" SSID permission assertions + "+wifiChecks+" connected Wi-Fi assertions + "+(checks-functionalChecks-permissionChecks-wifiChecks+observerChecks)+" focused observer checks); NOT device/vehicle acceptance");
 }
 static void p2pCompatibilityCases()throws Exception {
   CastControlChannel control=new CastControlChannel(context(),new CastControlChannel.Listener(){public void onStartSignal(){}public void onClientInfoAnswered(boolean ok){}public void onSerialChecked(String sn,String clientSet){}public void onFrame(String direction,int type,int bytes){}public void onControlClosed(String reason){}},new AtomicLong(1));
   ByteArrayOutputStream replies=new ByteArrayOutputStream();
   call(control,"dispatch",new Class[]{CastWire.ControlFrame.class,OutputStream.class},new CastWire.ControlFrame(CastWire.MSG_PING,0x87654321,new byte[0]),replies);
   check(CastWire.ControlFrame.read(new ByteArrayInputStream(replies.toByteArray())).code==0x87654321,"nonzero control identifier echoed bit-for-bit");
   replies.reset();call(control,"dispatch",new Class[]{CastWire.ControlFrame.class,OutputStream.class},new CastWire.ControlFrame(CastWire.MSG_SERIAL_CHECK,37,"{\"sn\":\"mock-sn\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8)),replies);
   ByteArrayInputStream serialReplies=new ByteArrayInputStream(replies.toByteArray());
   check(CastWire.ControlFrame.read(serialReplies).code==37&&CastWire.ControlFrame.read(serialReplies).code==37,"both serial check responses retain identifier");
   InetAddress target=InetAddress.getByName("192.168.9.1");
   check(CastP2pLink.sameSubnet(InetAddress.getByName("192.168.8.2"),target,23),"actual /23 route spans third octet");
   check(!CastP2pLink.sameSubnet(InetAddress.getByName("192.168.8.2"),target,24),"different /24 is not eligible");
   check(!CastP2pLink.sameSubnet(target,target,24)&&!CastP2pLink.sameSubnet(target,target,0),"self and default route not usable");
   Context c=context();AtomicLong serial=new AtomicLong(1);Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,serial);
   OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);link.start(profile(),1);
   set(link,"goInterface","p2p-fixture");call(link,"probe",new Class[]{String.class},"192.0.2.1");check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS),"compatibility probe reached read after binding");
   Runnable deadline=(Runnable)field(link,"timeoutTask");OfflineSocket.release.countDown();waitFor(()->cb.ready==1);
   check(field(link,"timeoutTask")==deadline,"listening alone does not cancel reverse connection deadline");
   call(link,"deliverSocket",new Class[]{int.class,Socket.class},CastWire.PORT_DATA,new OfflineSocket());
   check(field(link,"timeoutTask")!=null,"one channel cannot count as complete handshake");
   call(link,"deliverSocket",new Class[]{int.class,Socket.class},CastWire.PORT_MEDIA,new OfflineSocket());
   call(link,"deliverSocket",new Class[]{int.class,Socket.class},CastWire.PORT_CONTROL,new OfflineSocket());
   check(field(link,"timeoutTask")!=null,"all connected ports without video still keep handshake deadline");
   link.markStreaming();check(field(link,"timeoutTask")==null,"confirmed channels plus actual video cancel handshake deadline");link.stop();
   Callback expired=new Callback();link=new CastP2pLink(context(),expired,serial);link.start(profile(),1);set(link,"goAddress","192.0.2.1");
   ((Runnable)field(link,"timeoutTask")).run();check(expired.errors==1&&!link.isRunning(),"known gateway without channels times out instead of waiting forever");
 }
 static android.net.Network wifi(Context context,String ssid)throws Exception {
   android.net.Network n=new android.net.Network();android.net.wifi.WifiInfo info=new android.net.wifi.WifiInfo();info.ssid=ssid;info.ipAddress=0x022ba8c0;n.caps.info=info;n.factory=new BoundFactory();
   android.net.LinkAddress local=new android.net.LinkAddress();local.address=InetAddress.getByName("192.168.43.2");n.properties.addresses.add(local);
   android.net.wifi.WifiManager manager=(android.net.wifi.WifiManager)context.getSystemService(Context.WIFI_SERVICE);if(manager==null){manager=new android.net.wifi.WifiManager();context.services.put(Context.WIFI_SERVICE,manager);}manager.info=info;
   android.net.RouteInfo route=new android.net.RouteInfo();route.gateway=InetAddress.getByName("192.168.43.1");n.properties.routes.add(route);
   android.net.ConnectivityManager cm=new android.net.ConnectivityManager();cm.networks=new android.net.Network[]{n};context.services.put(Context.CONNECTIVITY_SERVICE,cm);return n;
 }
 static void wifiPermissionCases()throws Exception {
   int originalSdk=Build.VERSION.SDK_INT;boolean originalWifiDirect=android.content.pm.PackageManager.wifiDirect;
   try {
     for(int sdk:new int[]{26,31,33,34,35}) {
       Build.VERSION.SDK_INT=sdk;Activity activity=new Activity();
       MediaProjectionManager projectionManager=new MediaProjectionManager();
       check(ZeehoCastShell.screenCaptureIntent(projectionManager)!=null&&projectionManager.fullDisplay==(sdk>=34),"system default-display request gated by API level "+sdk);
       activity.deniedPermissions.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
       activity.deniedPermissions.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
       check(!ZeehoCastShell.hasPermissions(activity),"nearby-only permission never implies precise SSID permission on API "+sdk);
       ZeehoCastShell.requestPermissions(activity);
       java.util.List<String> requested=java.util.Arrays.asList(activity.requestedPermissions);
       check(activity.permissionRequests==1&&activity.permissionCode==ZeehoCastShell.REQUEST_CAST_PERMISSIONS&&requested.contains(android.Manifest.permission.ACCESS_FINE_LOCATION),"cast shell actually requests missing location on API "+sdk);
       check(requested.contains(android.Manifest.permission.ACCESS_COARSE_LOCATION)==(sdk>=31),"Android 12+ precise-location dialog includes coarse location on API "+sdk);
       check(!requested.contains("android.permission.NEARBY_WIFI_DEVICES")&&!requested.contains(android.Manifest.permission.POST_NOTIFICATIONS),"granted nearby and notification permissions are not requested again");
       activity.deniedPermissions.remove(android.Manifest.permission.ACCESS_COARSE_LOCATION);
       check(!ZeehoCastShell.hasPermissions(activity),"approximate location cannot authorize SSID on API "+sdk);
       ZeehoCastShell.requestPermissions(activity);
       requested=java.util.Arrays.asList(activity.requestedPermissions);
       check(requested.contains(android.Manifest.permission.ACCESS_FINE_LOCATION)&&(sdk<31||requested.contains(android.Manifest.permission.ACCESS_COARSE_LOCATION)),"precise-location upgrade re-requests fine with coarse on API "+sdk);
       activity.deniedPermissions.remove(android.Manifest.permission.ACCESS_FINE_LOCATION);
       check(ZeehoCastShell.hasPermissions(activity),"precise location grant completes cast permission flow on API "+sdk);
       int requests=activity.permissionRequests;ZeehoCastShell.requestPermissions(activity);
       check(activity.permissionRequests==requests,"fully granted cast permissions are not requested again");
       if(sdk>=33) {
         activity.deniedPermissions.add("android.permission.NEARBY_WIFI_DEVICES");activity.deniedPermissions.add(android.Manifest.permission.POST_NOTIFICATIONS);
         ZeehoCastShell.requestPermissions(activity);requested=java.util.Arrays.asList(activity.requestedPermissions);
         check(requested.size()==2&&requested.contains("android.permission.NEARBY_WIFI_DEVICES")&&requested.contains(android.Manifest.permission.POST_NOTIFICATIONS),"adding SSID permission preserves independent nearby and notification requests on API "+sdk);
       }
     }
     Build.VERSION.SDK_INT=35;android.content.pm.PackageManager.wifiDirect=false;
     Context c=context();android.net.Network n=wifi(c,"\"MOCK-network\"");
     android.net.wifi.WifiManager manager=(android.net.wifi.WifiManager)c.services.get(Context.WIFI_SERVICE);
     android.net.wifi.WifiInfo redacted=new android.net.wifi.WifiInfo();redacted.ssid=android.net.wifi.WifiManager.UNKNOWN_SSID;n.caps.info=redacted;
     c.deniedPermissions.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
     check(CastP2pLink.connectedWifiRoute(c,profile())==null&&manager.infoReads==0,"missing precise location cannot read or match saved SSID even if nearby was granted");
     Callback denied=new Callback();CastP2pLink deniedLink=new CastP2pLink(c,denied,new AtomicLong(1));int connects=OfflineSocket.connects;
     deniedLink.start(profile(),1);check(denied.errors==1&&CastErrors.WIFI_PERMISSION_DENIED.equals(denied.error)&&denied.ready==0&&OfflineSocket.connects==connects,"denied SSID permission reports actionable permission error before probe or ready");deniedLink.stop();
     android.content.pm.PackageManager.wifiDirect=true;denied=new Callback();deniedLink=new CastP2pLink(c,denied,new AtomicLong(1));deniedLink.start(profile(),1);
     check(denied.errors==1&&CastErrors.WIFI_PERMISSION_DENIED.equals(denied.error)&&((WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE)).connects==0,"available P2P cannot bypass denied saved-SSID permission");deniedLink.stop();android.content.pm.PackageManager.wifiDirect=false;
     c.deniedPermissions.clear();
     check(CastP2pLink.connectedWifiRoute(c,profile()).network==n,"granted location resolves exact saved SSID despite redacted synchronous capabilities");
     manager.info.ssid=android.net.wifi.WifiManager.UNKNOWN_SSID;
     check(CastP2pLink.connectedWifiRoute(c,profile())==null,"location services redaction never stands in for exact saved SSID");
     CastProfile sentinel=CastProfile.parse("v=1&action=9&modelid=MOCK&ssid=%3Cunknown%20ssid%3E&pwd=mock-pass&mac=AA:BB:CC:DD:EE:FF").profile;
     check(sentinel!=null&&CastP2pLink.connectedWifiRoute(c,sentinel)==null,"raw Android unknown-SSID marker cannot match even a saved profile with identical text");
     manager.info.ssid="\"<unknown ssid>\"";
     check(CastP2pLink.connectedWifiRoute(c,sentinel).network==n,"actual quoted SSID with sentinel text still matches exactly");manager.info.ssid=android.net.wifi.WifiManager.UNKNOWN_SSID;
     android.location.LocationManager location=new android.location.LocationManager();location.enabled=false;c.services.put(Context.LOCATION_SERVICE,location);
     for(int sdk:new int[]{26,35}) {
       Build.VERSION.SDK_INT=sdk;Callback disabled=new Callback();CastP2pLink disabledLink=new CastP2pLink(c,disabled,new AtomicLong(1));disabledLink.start(profile(),1);
       check(disabled.errors==1&&CastErrors.SSID_UNKNOWN.equals(disabled.error)&&disabled.detail.contains("location services")&&disabled.ready==0&&OfflineSocket.connects==connects,"hidden saved SSID with confirmed location-services OFF reports permission recovery, not unsupported, on API "+sdk);disabledLink.stop();
     }
     Build.VERSION.SDK_INT=35;int reads=manager.infoReads;
     check(CastP2pLink.connectedWifiRoute(c,null).network==n&&manager.infoReads==reads,"location-disabled diagnostic does not require or read SSID for an unpaired route");
     manager.info.ssid="\"different-network\"";Callback mismatch=new Callback();CastP2pLink mismatchLink=new CastP2pLink(c,mismatch,new AtomicLong(1));mismatchLink.start(profile(),1);
     check(mismatch.errors==1&&CastErrors.WIFI_DIRECT_UNSUPPORTED.equals(mismatch.error)&&OfflineSocket.connects==connects,"location services OFF does not replace a real mismatched-SSID rejection");mismatchLink.stop();
     manager.info.ssid=android.net.wifi.WifiManager.UNKNOWN_SSID;location.enabled=true;Callback hidden=new Callback();CastP2pLink hiddenLink=new CastP2pLink(c,hidden,new AtomicLong(1));hiddenLink.start(profile(),1);
     check(hidden.errors==1&&CastErrors.WIFI_DIRECT_UNSUPPORTED.equals(hidden.error)&&OfflineSocket.connects==connects,"hidden SSID alone is not misdiagnosed as disabled location services");hiddenLink.stop();
     manager.info.ssid="\"mock-network\"";
     check(CastP2pLink.connectedWifiRoute(c,profile())==null,"SSID match stays exact and case-sensitive after granting permission");
     manager.info.ssid="\"MOCK-network\"";manager.info.ipAddress=0;
     check(CastP2pLink.connectedWifiRoute(c,profile())==null,"missing current Wi-Fi IP cannot associate saved SSID to a candidate route");manager.info.ipAddress=0x022ba8c0;
     android.net.Network other=new android.net.Network();other.factory=new BoundFactory();other.properties.routes.addAll(n.properties.routes);
     android.net.LinkAddress otherLocal=new android.net.LinkAddress();otherLocal.address=InetAddress.getByName("192.168.43.3");other.properties.addresses.add(otherLocal);
     android.net.ConnectivityManager cm=(android.net.ConnectivityManager)c.services.get(Context.CONNECTIVITY_SERVICE);cm.networks=new android.net.Network[]{other,n};
     check(CastP2pLink.connectedWifiRoute(c,profile()).network==n,"saved SSID selects its actual network address, not another simultaneous Wi-Fi route");
     otherLocal.address=InetAddress.getByName("192.168.43.2");
     check(CastP2pLink.connectedWifiRoute(c,profile())==null,"ambiguous simultaneous Wi-Fi local address fails closed");otherLocal.address=InetAddress.getByName("192.168.43.3");
     OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);OfflineServerSocket.binds=0;
     Callback accepted=new Callback();CastP2pLink link=new CastP2pLink(c,accepted,new AtomicLong(1));link.start(profile(),1);
     check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS)&&((BoundFactory)n.factory).creates==1&&((BoundFactory)other.factory).creates==0&&accepted.ready==0,"permission-granted saved SSID uses matching Network socket and waits for 10930 response");
     OfflineSocket.release.countDown();waitFor(()->accepted.ready==1);link.stop();
     check(accepted.errors==0,"valid vehicle response completes permission-granted saved-profile route");
   } finally {Build.VERSION.SDK_INT=originalSdk;android.content.pm.PackageManager.wifiDirect=originalWifiDirect;}
 }
 static void initialP2pCallbackCases()throws Exception {
   // Topology updates and same-instance restarts must retire startup callbacks too.
   for(int mode=0;mode<3;mode++) for(int topology=0;topology<3;topology++) for(int staleKind=0;staleKind<3;staleKind++) {
     Context c=context();WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);manager.holdGroup=true;
     Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,new AtomicLong(1));
     if(mode==0)link.start(profile(),1);else if(mode==1)link.connectWifi(profile(),1);else link.startOnConnectedWifi(profile(),1);
     WifiP2pManager.GroupInfoListener initial=manager.groupCallback;
     if(topology==2) {
       link.stop();
       if(mode==0)link.start(profile(),1);else if(mode==1)link.connectWifi(profile(),1);else link.startOnConnectedWifi(profile(),1);
     } else {
       manager.info=new WifiP2pInfo();manager.info.groupFormed=false;
       android.net.NetworkInfo changed=new android.net.NetworkInfo();changed.connected=topology==1;
       call(link,"handleBroadcast",new Class[]{Intent.class},new Intent().setAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION).putExtra(WifiP2pManager.EXTRA_NETWORK_INFO,changed));
     }
     int removes=manager.removes,discoveries=manager.discoveries,infos=manager.infos,connects=OfflineSocket.connects,binds=OfflineServerSocket.binds;
     WifiP2pGroup stale=null;if(staleKind!=0){stale=new WifiP2pGroup();stale.owner.deviceAddress=staleKind==1?"02:00:00:00:00:02":profile().p2pMac;}
     initial.onGroupInfoAvailable(stale);
     check(link.isRunning()&&cb.errors==0&&cb.ready==0&&cb.wifiReady==0&&link.getGoAddress()==null&&Boolean.FALSE.equals(field(link,"targetGroupConfirmed"))
         &&manager.removes==removes&&manager.discoveries==discoveries&&manager.infos==infos&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,
         "stale initial group cannot alter the new topology/session: "+mode+"/"+topology+"/"+staleKind);
     link.stop();
   }
   for(boolean failure:new boolean[]{false,true}) {
     Context c=context();WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);manager.holdRemove=true;
     Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,new AtomicLong(1));link.start(profile(),1);
     WifiP2pManager.ActionListener removal=manager.removeCallback;
     manager.info=new WifiP2pInfo();manager.info.groupFormed=false;
     android.net.NetworkInfo disconnected=new android.net.NetworkInfo();disconnected.connected=false;
     call(link,"handleBroadcast",new Class[]{Intent.class},new Intent().setAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION).putExtra(WifiP2pManager.EXTRA_NETWORK_INFO,disconnected));
     if(failure)removal.onFailure(0);else removal.onSuccess();
     check(link.isRunning()&&cb.errors==0&&manager.discoveries==1,"normal initial removal completion still discovers after its own disconnect: "+failure);
     link.stop();
   }
 }
 static void verifiedP2pCases()throws Exception {
   // All addresses and identities below are synthetic offline fixtures.
   for(int mode=0;mode<3;mode++) {
     Context c=context();WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);
     manager.group=new WifiP2pGroup();manager.group.owner.deviceAddress=profile().p2pMac;
     Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,new AtomicLong(1));
     if(mode==0)link.start(profile(),1);else if(mode==1)link.connectWifi(profile(),1);else link.startOnConnectedWifi(profile(),1);
     int connects=OfflineSocket.connects,binds=OfflineServerSocket.binds;
     manager.info=new WifiP2pInfo();manager.info.groupFormed=true;manager.info.groupOwnerAddress=InetAddress.getByName("192.0.2.1");
     manager.group.owner.deviceAddress="02:00:00:00:00:02";
     call(link,"requestConnectionInfo",new Class[]{});
     check(link.getGoAddress()==null&&cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"every P2P mode rejects a foreign owner before sockets: "+mode);
     manager.group.owner.deviceAddress=profile().p2pMac;
     for(String address:new String[]{null,"::1","::","ff02::1","0.0.0.0","127.0.0.1","224.0.0.1","255.255.255.255"}) {
       manager.info.groupOwnerAddress=address==null?null:InetAddress.getByName(address);
       call(link,"requestConnectionInfo",new Class[]{});
       check(link.getGoAddress()==null&&cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"unusable P2P address never becomes fallback/probe: "+mode+"/"+address);
     }
     manager.info.groupOwnerAddress=InetAddress.getByName("192.0.2.1");manager.holdGroup=true;
     call(link,"requestConnectionInfo",new Class[]{});WifiP2pManager.GroupInfoListener staleGroup=manager.groupCallback;
     manager.info.groupFormed=false;call(link,"requestConnectionInfo",new Class[]{});
     staleGroup.onGroupInfoAvailable(manager.group);
     check(link.getGoAddress()==null&&cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"a newer unformed connection invalidates pending group confirmation: "+mode);
     manager.info.groupFormed=true;manager.holdInfo=true;
     call(link,"requestConnectionInfo",new Class[]{});WifiP2pManager.ConnectionInfoListener staleInfo=manager.infoCallback;
     manager.holdInfo=false;manager.info.groupFormed=false;call(link,"requestConnectionInfo",new Class[]{});
     WifiP2pInfo oldInfo=new WifiP2pInfo();oldInfo.groupFormed=true;oldInfo.groupOwnerAddress=InetAddress.getByName("192.0.2.1");staleInfo.onConnectionInfoAvailable(oldInfo);
     check(link.getGoAddress()==null&&manager.groupCallback==staleGroup&&OfflineSocket.connects==connects,"a newer connection request invalidates a delayed connection result: "+mode);
     manager.info.groupFormed=true;manager.holdGroup=true;
     call(link,"requestConnectionInfo",new Class[]{});WifiP2pManager.GroupInfoListener disconnectedGroup=manager.groupCallback;
     android.net.NetworkInfo disconnected=new android.net.NetworkInfo();disconnected.connected=false;
     call(link,"handleBroadcast",new Class[]{Intent.class},new Intent().setAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION).putExtra(WifiP2pManager.EXTRA_NETWORK_INFO,disconnected));
     disconnectedGroup.onGroupInfoAvailable(manager.group);
     check(link.getGoAddress()==null&&cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"disconnect broadcast invalidates pending group verification: "+mode);
     link.stop();staleGroup.onGroupInfoAvailable(manager.group);
     check(cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects,"stopped P2P verification cannot start sockets: "+mode);
   }
 }
 static void confirmedP2pCases()throws Exception {
   for(boolean foreign:new boolean[]{true,false})
   for(int mode=0;mode<3;mode++) {
     Context c=context();WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);
     android.net.ConnectivityManager cm=(android.net.ConnectivityManager)c.services.get(Context.CONNECTIVITY_SERVICE);
     android.net.Network groupNetwork=cm.networks[0], unrelated=new android.net.Network();
     unrelated.properties.iface="wlan-fixture";unrelated.properties.addresses.addAll(groupNetwork.properties.addresses);
     unrelated.factory=new BoundFactory();cm.networks=new android.net.Network[]{unrelated,groupNetwork};
     manager.group=new WifiP2pGroup();manager.group.owner.deviceAddress=profile().p2pMac;
     manager.info=new WifiP2pInfo();manager.info.groupFormed=true;manager.info.groupOwnerAddress=InetAddress.getByName("192.0.2.1");
     Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,new AtomicLong(1));
     int connects=OfflineSocket.connects,binds=OfflineServerSocket.binds;
     OfflineSocket.acceptStatus=true;OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);
     if(mode==0)link.start(profile(),1);else if(mode==1)link.connectWifi(profile(),1);else link.startOnConnectedWifi(profile(),1);
     if(mode==1) {
       check(cb.wifiReady==1&&cb.ready==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"verified preconnection emits only Wi-Fi readiness");
     } else {
       check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS)&&cb.ready==0&&OfflineServerSocket.binds==binds+3,"verified target opens all listeners before status confirmation: "+mode);
       call(link,"requestConnectionInfo",new Class[]{});
       check(OfflineSocket.connects==connects+1&&OfflineServerSocket.binds==binds+3,"duplicate target callbacks cannot duplicate sockets: "+mode);
       OfflineSocket.release.countDown();waitFor(()->cb.ready==1);
       check(cb.wifiReady==0&&cb.errors==0,"ordinary/existing P2P readiness still requires a valid status response: "+mode);
       check(((BoundFactory)unrelated.factory).creates==0&&((BoundFactory)groupNetwork.factory).creates==1,"cast uses the selected P2P interface even with another network on the same subnet");
     }
     call(link,"requestConnectionInfo",new Class[]{});
     check(link.isTargetP2pConnected()&&"192.0.2.1".equals(link.getGoAddress())&&cb.ready+cb.wifiReady==1,"valid target is ready exactly once: "+mode);
     WifiP2pManager.GroupInfoListener previous=manager.groupCallback;int removes=manager.removes;
     if(foreign) {manager.group.owner.deviceAddress="02:00:00:00:00:02";call(link,"requestConnectionInfo",new Class[]{});} else {
       android.net.NetworkInfo disconnected=new android.net.NetworkInfo();disconnected.connected=false;
       call(link,"handleBroadcast",new Class[]{Intent.class},new Intent().setAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION).putExtra(WifiP2pManager.EXTRA_NETWORK_INFO,disconnected));
     }
     check(!link.isRunning()&&CastErrors.VEHICLE_DISCONNECTED.equals(cb.error)&&manager.removes==removes,"losing a verified target never tears down the new foreign group: "+mode);
     manager.group.owner.deviceAddress=profile().p2pMac;manager.info=null;
     link.connectWifi(profile(),1);previous.onGroupInfoAvailable(manager.group);
     check(link.isRunning()&&link.getGoAddress()==null&&cb.ready+cb.wifiReady==1,"prior-session group callbacks cannot confirm a restarted link: "+mode);link.stop();
   }
   for(int mode=0;mode<3;mode++) {
     Context c=context();WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);
     manager.group=new WifiP2pGroup();manager.group.owner.deviceAddress=profile().p2pMac;
     manager.info=new WifiP2pInfo();manager.info.groupFormed=true;manager.info.isGroupOwner=true;manager.info.groupOwnerAddress=InetAddress.getByName("192.0.2.1");
     Callback cb=new Callback();CastP2pLink link=new CastP2pLink(c,cb,new AtomicLong(1));int connects=OfflineSocket.connects,binds=OfflineServerSocket.binds;
     if(mode==0)link.start(profile(),1);else if(mode==1)link.connectWifi(profile(),1);else link.startOnConnectedWifi(profile(),1);
     check(!link.isRunning()&&CastErrors.P2P_CONNECT_FAILED.equals(cb.error)&&cb.ready==0&&cb.wifiReady==0&&OfflineSocket.connects==connects&&OfflineServerSocket.binds==binds,"phone-as-GO is rejected in every P2P entry: "+mode);
   }
 }
 static void discoveryCases()throws Exception {
   Context c=context();
   android.net.Network selected=new android.net.Network(), other=new android.net.Network();
   InetAddress target=InetAddress.getByName("192.0.2.1"), unrelated=InetAddress.getByName("192.0.2.9");
   android.net.nsd.NsdManager nsd=new android.net.nsd.NsdManager();
   nsd.fixtures=new android.net.nsd.NsdServiceInfo[]{
     new android.net.nsd.NsdServiceInfo(other,target,10932),
     new android.net.nsd.NsdServiceInfo(selected,unrelated,10933),
     new android.net.nsd.NsdServiceInfo(selected,target,1807),
     new android.net.nsd.NsdServiceInfo(selected,target,10935)
   };
   c.services.put(Context.NSD_SERVICE,nsd);
   int port=EasyConnDiscovery.findPort(c, selected, target.getHostAddress(), ()->true);
   check(port==10935 && nsd.network==selected && "_EasyConn._tcp".equals(nsd.type),
       "matching announcement on selected instrument Network wins");
   check(nsd.resolves==3 && nsd.stops==1,"ignores foreign Network and cleans up discovery");
   check(EasyConnDiscovery.findPort(c, selected, target.getHostAddress(), ()->false)==0 && nsd.starts==1,
       "cancelled session never starts discovery");
   check(EasyConnDiscovery.findPort(c, null, target.getHostAddress(), ()->true)==0 && nsd.starts==1,
       "no Android Network keeps existing port selection");
   java.util.List<Integer> attempts=new java.util.ArrayList<>();
   try(Socket accepted=CastStatusSocket.connect(target.getHostAddress(),3000,true,port,()->new Socket(){
     @Override public void connect(SocketAddress endpoint,int timeout)throws IOException{
       int candidate=((InetSocketAddress)endpoint).getPort();
       if(candidate!=10939) throw new ConnectException("Synthetic ECONNREFUSED");
     }
   }, (candidate,socket,error,ms)->attempts.add(candidate))) {
     check(attempts.equals(java.util.List.of(10935,10930,10931,10932,10933,10934,10936,10937,10938,10939)),
         "advertised port goes first, and a refused port is not attempted twice");
   }
 }
 static void announcementPorts()throws Exception {
   for (boolean recovers : new boolean[]{true,false}) {
     java.util.List<Socket> tried=new java.util.ArrayList<>();
     try (Socket accepted=CastStatusSocket.connect("192.0.2.1",3000,true,0,()->new Socket(){
       @Override public void connect(SocketAddress target,int timeout)throws IOException {
         check(((InetSocketAddress)target).getPort()==10930,"retry the same announcement port");
         tried.add(this);
         if(tried.size()==1)throw new SocketTimeoutException();
         if(!recovers)throw new NoRouteToHostException();
       }
     },(port,socket,error,ms)->{})) {
       check(recovers,"persistent route failure cannot succeed");
     } catch(NoRouteToHostException error) {check(!recovers,"route retry");}
     check(tried.size()==2 && tried.stream().allMatch(Socket::isClosed),"one bounded retry with new bound socket");
   }
   for (boolean zeeho : new boolean[]{true, false}) {
     java.util.List<Integer> ports=new java.util.ArrayList<>();
     java.util.List<String> diagnoses=new java.util.ArrayList<>();
     java.util.List<Socket> rejected=new java.util.ArrayList<>();
     try (Socket accepted=CastStatusSocket.connect("192.0.2.1",3000,zeeho,0,()->new Socket(){
       @Override public void connect(SocketAddress target,int timeout)throws IOException{
         int port=((InetSocketAddress)target).getPort();
         ports.add(port);
         if(port<10932){rejected.add(this);throw new ConnectException("Synthetic ECONNREFUSED context");}
       }
     }, (port,socket,error,ms)->diagnoses.add(port+":"+io.github.lswlc33.zeehowebnext.InstrumentSocketDiagnostics.errorCode(error)))) {
       check(zeeho&&ports.equals(java.util.List.of(10930,10931,10932)),"Zeeho follows the firmware's alternative status port");
     } catch(ConnectException refusal) {
       check(!zeeho&&ports.equals(java.util.List.of(10930)),"other instruments keep their single status port");
     }
     check(diagnoses.equals(zeeho ? java.util.List.of("10930:ECONNREFUSED","10931:ECONNREFUSED","10932:ok")
         : java.util.List.of("10930:ECONNREFUSED")), "diagnostics identify actual ports and omit exception text");
     check(rejected.stream().allMatch(Socket::isClosed),"all refused sockets close before retry");
   }
 }
 static void stagedWifiCases()throws Exception {
   AtomicLong serial=new AtomicLong(1);Context c=context();Callback cb=new Callback();
   WifiP2pManager manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);
   int probeBefore=OfflineSocket.connects, listenBefore=OfflineServerSocket.binds;
   CastP2pLink link=new CastP2pLink(c,cb,serial);link.connectWifi(profile(),1);
   check(manager.discoveries==1&&manager.removes==0&&cb.wifiReady==0,"stage one discovers without removing another group or assuming readiness");
   WifiP2pDevice target=new WifiP2pDevice();target.deviceAddress=profile().p2pMac;manager.list.peers.add(target);
   call(link,"requestPeers",new Class[]{});call(link,"requestPeers",new Class[]{});
   check(manager.connects==1&&cb.wifiReady==0,"automatic connect acceptance is not Wi-Fi readiness");
   manager.group=new android.net.wifi.p2p.WifiP2pGroup();manager.group.owner.deviceAddress="11:22:33:44:55:66";
   manager.info=new android.net.wifi.p2p.WifiP2pInfo();manager.info.groupFormed=true;manager.info.groupOwnerAddress=InetAddress.getByName("192.0.2.1");
   call(link,"requestConnectionInfo",new Class[]{});
   check(cb.wifiReady==0&&!link.isTargetP2pConnected(),"foreign group cannot complete step one");
   manager.group.owner=target;call(link,"requestConnectionInfo",new Class[]{});call(link,"requestConnectionInfo",new Class[]{});
   check(cb.wifiReady==1&&link.isTargetP2pConnected()&&OfflineSocket.connects==probeBefore&&OfflineServerSocket.binds==listenBefore,
       "verified auto group arms authorization without opening any cast sockets");
   link.detachConnectedWifi();check(!link.isRunning()&&manager.removes==0,"handoff leaves group connected for the service");

   c=context();manager=(WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE);wifi(c,"\"foreign-network\"");
   cb=new Callback();link=new CastP2pLink(c,cb,serial);link.startOnConnectedWifi(profile(),1);
   check(cb.errors==1&&manager.discoveries==0&&manager.removes==0&&OfflineSocket.connects==probeBefore,
       "step three cannot reconnect or probe an unrelated Wi-Fi route");

   JSONObject opts=new JSONObject().put("profile",profile().toJson()).put("requireConnectedTarget",true);
   MediaProjectionManager projection=new MediaProjectionManager();CastService service=service(projection);
   service.onStartCommand(consent(),0,1);
   check(!CastService.startSession(service,opts.toString(),()->false)&&!CastService.isProjectionReady(),
       "stale vehicle owner is rejected before transport starts");
   service.onDestroy();

   projection=new MediaProjectionManager();service=service(projection);
   service.onStartCommand(consent(),0,1);
   manager=(WifiP2pManager)service.services.get(Context.WIFI_P2P_SERVICE);manager.holdGroup=true;
   java.util.concurrent.atomic.AtomicBoolean current=new java.util.concurrent.atomic.AtomicBoolean(true);
   check(CastService.startSession(service,opts.toString(),current::get),"captured owner can start the connection check");
   current.set(false);
   Runnable guard=(Runnable)field(service,"ownerCheck");guard.run();
   check(!CastService.isSessionActive()&&!CastService.isProjectionReady()&&projection.next.stops==1&&manager.removes==0,
       "changing owner ends the active session and revokes projection without touching a foreign group");
   service.onDestroy();
 }
 static void wifiCases()throws Exception {
   Context c=context();android.net.Network n=wifi(c,"\"custom-vehicle-name\"");
   boolean originalWifiDirect=android.content.pm.PackageManager.wifiDirect;
   android.content.pm.PackageManager.wifiDirect=false;
   try {
     check(CastP2pLink.environmentError(c)==null,"connected Wi-Fi route is eligible without Wi-Fi Direct support");
     Activity routeActivity=new Activity();routeActivity.services.putAll(c.services);
     ZeehoCastBridge routeBridge=new ZeehoCastBridge(routeActivity,null);routeBridge.setDocumentTrusted(true);
     JSONObject routeAvailability=new JSONObject(routeBridge.available());
     check(routeAvailability.optBoolean("available")&&"".equals(routeAvailability.optString("reason")),"bridge reports connected-route availability without P2P");
     Context noRoute=context();
     check(CastErrors.WIFI_DIRECT_UNSUPPORTED.equals(CastP2pLink.environmentError(noRoute)),"no connected route and no P2P remains unsupported");
     Callback mismatchCallback=new Callback();CastP2pLink mismatch=new CastP2pLink(c,mismatchCallback,new AtomicLong(1));
     mismatch.start(profile(),33);
     check(mismatchCallback.errors==1&&mismatchCallback.ready==0&&!mismatch.isRunning()
         &&((WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE)).connects==0,"saved profile with another SSID cannot bypass P2P requirements");
     OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);OfflineSocket.connects=0;OfflineServerSocket.binds=0;
     ((android.net.wifi.WifiInfo)n.caps.info).ssid="\"MOCK-network\"";
     AtomicLong directSerial=new AtomicLong(33);Callback directCallback=new Callback();
     CastP2pLink direct=new CastP2pLink(c,directCallback,directSerial);direct.start(profile(),33);
     check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS)&&OfflineServerSocket.binds==3,"matching connected vehicle route reaches 10930 without Wi-Fi Direct");
     OfflineSocket.release.countDown();waitFor(()->directCallback.ready==1);direct.stop();
     check(directCallback.errors==0&&directCallback.ready==1,"no-P2P route becomes ready only after valid vehicle probe");
     ((android.net.wifi.WifiInfo)n.caps.info).ssid="\"custom-vehicle-name\"";
     routeBridge.release();
   } finally { android.content.pm.PackageManager.wifiDirect=originalWifiDirect; }
   check(CastP2pLink.connectedWifiRoute(c,null).network==n,"custom SSID without internet is eligible, no hardcoded ZEEHO prefix");
   check(CastP2pLink.connectedWifiRoute(c,profile())==null,"saved target cannot silently select unrelated SSID");
   ((android.net.wifi.WifiInfo)n.caps.info).ssid="\"MOCK-network\"";
   check(CastP2pLink.connectedWifiRoute(c,profile()).network==n,"exact saved SSID accepts connected route");
   n.caps.wifi=false;check(CastP2pLink.connectedWifiRoute(c,null)==null,"cellular cannot enable direct Wi-Fi casting");n.caps.wifi=true;
   n.caps.vpn=true;check(CastP2pLink.connectedWifiRoute(c,null)==null,"VPN cannot stand in for connected Wi-Fi");n.caps.vpn=false;
   android.net.ConnectivityManager cm=(android.net.ConnectivityManager)c.services.get(Context.CONNECTIVITY_SERVICE);cm.denied=true;
   check(CastP2pLink.connectedWifiRoute(c,null)==null,"permission failure never claims a connected route");cm.denied=false;
   Context alreadyConnected=new Context(){@Override public int checkSelfPermission(String p){return -1;}};alreadyConnected.services.putAll(c.services);
   AtomicLong serial=new AtomicLong(1);Callback cb=new Callback();CastP2pLink link=new CastP2pLink(alreadyConnected,cb,serial);
   OfflineSocket.readStarted=new CountDownLatch(1);OfflineSocket.release=new CountDownLatch(1);OfflineServerSocket.binds=0;((BoundFactory)n.factory).creates=0;link.start(null,1);
   check(OfflineSocket.readStarted.await(2,TimeUnit.SECONDS)&&((BoundFactory)n.factory).creates==1,"unpaired casting binds probe to actual Wi-Fi without extra nearby permission or cellular route");
   check(cb.ready==0&&OfflineServerSocket.binds==3&&((WifiP2pManager)c.services.get(Context.WIFI_P2P_SERVICE)).removes==0,"all listeners prebound without claiming ready or disconnecting Wi-Fi before protocol response");
   OfflineSocket.release.countDown();waitFor(()->cb.ready==1);check(OfflineServerSocket.binds==3,"valid vehicle response opens all three ports without QR credentials");link.stop();
   OfflineSocket.acceptStatus=false;OfflineSocket.release=new CountDownLatch(0);Callback rejected=new Callback();link=new CastP2pLink(c,rejected,serial);int binds=OfflineServerSocket.binds;link.start(null,1);waitFor(()->rejected.errors==1);
   check(rejected.ready==0&&OfflineServerSocket.binds==binds+3&&!link.isRunning(),"ordinary Wi-Fi with invalid vehicle response closes prebound ports and cannot enter ready");link.stop();OfflineSocket.acceptStatus=true;
   Callback disconnected=new Callback();link=new CastP2pLink(context(),disconnected,serial);link.start(null,1);check(disconnected.errors==1&&!link.isRunning(),"no Wi-Fi and no pairing material fails without fake profile");
   Activity a=new Activity();wifi(a,"\"custom-vehicle-name\"");ZeehoCastBridge bridge=new ZeehoCastBridge(a,null);bridge.setDocumentTrusted(true);
   check(new JSONObject(bridge.getStatus()).optBoolean("wifiConnected")&&!bridge.getStatus().contains("custom-vehicle-name"),"bridge exposes availability only, not Wi-Fi identity or credentials");
   check(CastErrors.PROJECTION_PERMISSION_REQUIRED.equals(new JSONObject(bridge.start("{}")).optString("error")),"already-connected unpaired start still requires screen consent");
   check(CastErrors.QR_INVALID.equals(new JSONObject(bridge.start("{\"profile\":{}}")).optString("error")),"explicit invalid profile is never bypassed by Wi-Fi route");
   CastService service=service(new MediaProjectionManager());wifi(service,"\"custom-vehicle-name\"");service.onStartCommand(consent(),0,1);
   check(new JSONObject(bridge.start("{}")).optBoolean("ok")&&CastService.isSessionActive()&&field(service,"profile")==null,"bridge and production service accept real connected-only session after consent");
   bridge.stop();service.onDestroy();bridge.release();
 }
 static void castObserverEvidence()throws Exception {
   AppLog.reset();CastService.clearAppLogDiagnostics();
   Activity activity=new Activity();activity.services.put(Context.MEDIA_PROJECTION_SERVICE,new MediaProjectionManager());
   android.webkit.WebView projectionView=new android.webkit.WebView();
   ZeehoCastBridge bridge=new ZeehoCastBridge(activity,projectionView);bridge.setDocumentTrusted(true);
   check(new JSONObject(bridge.requestProjection()).optBoolean("ok"),"fresh observer permission requested");
   AppLog.Scope requested=lastObserved("action","requested").scope;int starts=Context.fgsStarts;
   check(bridge.onProjectionResult(ZeehoCastBridge.REQUEST_PROJECTION,-1,new Intent()),"fresh accepted projection callback consumed");
   check(projectionView.scripts.stream().anyMatch(js->js.contains("projectionPending")&&js.contains("false")),"accepted native permission explicitly clears pending before service delivery");
   AppLog.Event accepted=lastObserved("action","accepted");
   check(accepted.scope==requested&&requested.accountId.isEmpty()&&"cast".equals(requested.source)&&!requested.runId.isEmpty(),"accepted permission remains application-scoped on captured run");
   check(Context.fgsStarts==starts+1,"accepted permission starts exactly one foreground service delivery");
   CastService service=service(new MediaProjectionManager());service.onStartCommand(Context.delivered,0,1);
   service.onStartCommand(new Intent().setAction(CastService.ACTION_START).putExtra(CastService.EXTRA_OPTIONS,new JSONObject().put("profile",profile().toJson()).toString()),0,2);
   check(CastService.isSessionActive(),"observer fixture starts real cast session");
   AppLog.Scope oldScope=(AppLog.Scope)field(service,"journalScope");long oldEpoch=(Long)field(service,"journalEpoch");
   CastP2pLink link=(CastP2pLink)field(service,"p2p");CastP2pLink.Callback oldCallback=(CastP2pLink.Callback)field(link,"callback");
   int before=AppLog.events.size();
   for(int i=0;i<8;i++){bridge.getStatus();bridge.getDiagnostics("20");CastService.statusSnapshot();}
   check(AppLog.events.size()==before,"status/diagnostics reads do not generate observer traffic");
   set(service,"castingStartedAt",0L);set(service,"lastJournalProgressAt",0L);
   long firstSent=observed("background","first-frame-sent"), empty=observed("background","first-empty-pull"), drop=observed("background","first-frame-drop");
   service.onEmptyPull();service.onEmptyPull();service.onFramesDropped(2);service.onFramesDropped(1);
   long progress=observed("background","frames-progress");
   for(int i=0;i<200;i++)service.onFrameSent(120,i%10==0);
   check(observed("background","first-frame-sent")==firstSent+1 && observed("background","first-empty-pull")==empty+1 && observed("background","first-frame-drop")==drop+1,"first send, empty pull and drop are logged once");
   check(observed("background","frames-progress")==progress+1,"two hundred frame callbacks aggregate to one progress observation");
   before=AppLog.events.size();for(int i=0;i<100;i++){CastService.record(oldScope,oldEpoch,"frame",new JSONObject());CastService.record(oldScope,oldEpoch,"encoder-key-frame",new JSONObject());}
   check(AppLog.events.size()==before,"raw frames and key frames do not each mirror into AppLog");
   set(service,"lastJournalProgressAt",System.currentTimeMillis()-60_001L);service.onFrameSent(120,false);
   AppLog.Event aggregate=lastObserved("background","frames-progress");JSONObject data=new JSONObject(aggregate.detail);
   check(observed("background","frames-progress")==progress+2&&aggregate.scope==oldScope&&data.optLong("sentFrames")==201&&data.optLong("sentBytes")==24_120&&data.optLong("keyframes")==20,"one-minute progress keeps actual totals and frozen run scope");
   NotificationManager notifications=(NotificationManager)service.services.get(Context.NOTIFICATION_SERVICE);
   notifications.enabled=false;before=AppLog.events.size();call(service,"updateNotification",new Class[]{});
   check(AppLog.events.size()==before+2&&"blocked".equals(lastObserved("notification","blocked").phase),"disabled app notification records attempt and blocked result");
   notifications.enabled=true;var channelField=CastService.class.getDeclaredField("CHANNEL_ID");channelField.setAccessible(true);String channelId=(String)channelField.get(null);
   notifications.getNotificationChannel(channelId).setImportance(NotificationManager.IMPORTANCE_NONE);long blocked=observed("notification","blocked");call(service,"updateNotification",new Class[]{});
   check(observed("notification","blocked")==blocked+1,"retained system channel importance supplies blocked reason");
   notifications.getNotificationChannel(channelId).setImportance(NotificationManager.IMPORTANCE_LOW);
   int stops=service.stopped;long epoch=CastService.appLogDiagnosticsEpoch();CastService.clearAppLogDiagnostics();before=AppLog.events.size();
   check(CastService.appLogDiagnosticsEpoch()==epoch+1&&CastService.diagnostics(200).length()==0&&CastService.isSessionActive()&&service.stopped==stops,"active clear resets diagnostic ring only, not cast session");
   oldCallback.onLog("late-link",new JSONObject().put("fixture",true));CastService.record(oldScope,oldEpoch,"late-direct",new JSONObject());
   set(service,"lastJournalProgressAt",0L);service.onFrameSent(120,false);
   check(AppLog.events.size()==before&&CastService.diagnostics(200).length()==0&&CastService.statusSnapshot().optJSONObject("stats").optLong("sentFrames")==202,"old captured callback/progress cannot resurrect diagnostics while business frame count advances");
   service.onStartCommand(new Intent().setAction(CastService.ACTION_STOP),0,3);service.onDestroy();
   CastService fresh=service(new MediaProjectionManager());fresh.onStartCommand(consent(),0,1);
   fresh.onStartCommand(new Intent().setAction(CastService.ACTION_START).putExtra(CastService.EXTRA_OPTIONS,new JSONObject().put("profile",profile().toJson()).toString()),0,2);
   AppLog.Scope freshScope=(AppLog.Scope)field(fresh,"journalScope");long freshEpoch=(Long)field(fresh,"journalEpoch");
   check(CastService.isSessionActive()&&freshScope!=oldScope&&!freshScope.runId.equals(oldScope.runId)&&freshEpoch==CastService.appLogDiagnosticsEpoch(),"new real session captures fresh diagnostic run after clear");
   CastService.record(freshScope,freshEpoch,"session-request",new JSONObject().put("fixture",true));
   check(lastObserved("background","session-request").scope==freshScope&&CastService.diagnostics(200).length()>0,"fresh session continues real diagnostic ring and observer calls");
   String[] privateValues={"192.0.2.123","12:34:56:78:9a:bc","fixture-wifi-private","fixture-vin-private","/private/fixture-media.jpg","fixture-token-private","fixture-response-private"};
   JSONObject privatePayload=new JSONObject().put("host",privateValues[0]).put("deviceAddress",privateValues[1])
     .put("ssid",privateValues[2]).put("vin",privateValues[3]).put("fileName",privateValues[4])
     .put("token",privateValues[5]).put("body",new JSONObject().put("value",privateValues[6]))
     .put(privateValues[4],123).put("reason",privateValues[0]).put("elapsedMs",31).put("peerCount",2)
     .put("bytes",4096).put("httpStatus",503).put("retryCount",2).put("transport","wifi_direct_tcp");
   CastService.record(freshScope,freshEpoch,"status-probe",privatePayload);
   JSONObject safe=new JSONObject(lastObserved("background","status-probe").detail);
   check(safe.optLong("elapsedMs")==31&&safe.optInt("peerCount")==2&&safe.optInt("bytes")==4096&&safe.optInt("httpStatus")==503&&safe.optInt("retryCount")==2,"safe CAST metrics survive privacy filtering");
   check("wifi_direct_tcp".equals(safe.optString("transport"))&&"redacted".equals(safe.optString("reason")),"CAST transport is fixed and arbitrary reasons are redacted");
   CastService.record(freshScope,freshEpoch,privateValues[0],privatePayload);
   String exported=lastObserved("background","diagnostic").phase+lastObserved("background","diagnostic").detail+CastService.diagnostics(20).toString();
   for(String value:privateValues)check(!exported.contains(value),"CAST export/ring excludes private field value");
   CastService.record(freshScope,freshEpoch,"session-error",new JSONObject().put("code",CastErrors.P2P_TIMEOUT));
   check(new JSONObject(lastObserved("background","session-error").detail).optBoolean("timeout"),"fixed CAST timeout remains diagnosable");
   fresh.onStartCommand(new Intent().setAction(CastService.ACTION_STOP),0,3);fresh.onDestroy();bridge.release();
 }
 static Object fieldSocket(){return OfflineSocket.last;}
}
`;
try {
  // 第一层：完整生产源码对真实 SDK 签名编译，避免桩掩盖 Android 方法签名变化。
  const production = readdirSync(dir).filter(name => name.endsWith('.java')).map(name => join(dir, name));
  // 2026-11-06：投屏桥 + 双击判定的域名白名单抽到了父包 PanelSites（两个面板域名互相 301），
  // cast 包里的类会引用它。这里把父包那个文件一起编译，否则报"找不到符号 PanelSites"。
  const panelSites = join(dir, '..', 'PanelSites.java');
  if (existsSync(panelSites)) production.push(panelSites);
  const instrumentDiagnostics = join(dir, '..', 'InstrumentSocketDiagnostics.java');
  if (existsSync(instrumentDiagnostics)) production.push(instrumentDiagnostics);
  const resource = put('sdk/io/github/lswlc33/zeehowebnext/R.java', mocks['io/github/lswlc33/zeehowebnext/R.java']);
  const observer = put('observer/io/github/lswlc33/zeehowebnext/AppLog.java', appLogTestBoundary);
  const notificationHistory = put('observer/io/github/lswlc33/zeehowebnext/AppNotificationHistory.java', `package io.github.lswlc33.zeehowebnext;
    public final class AppNotificationHistory {
      public static void record(android.content.Context context, AppLog.Scope scope, String kind, String tag, int id,
          android.app.Notification notification, boolean success, String reason) { }
    }`);
  const observerStore = put('observer/io/github/lswlc33/zeehowebnext/NativeStore.java', appLogNativeStoreBoundary);
  run(env.javac, ['-J-Duser.language=en', '-J-Duser.country=US', '-encoding', 'UTF-8', '-cp', env.androidJar, '-d', join(temp, 'sdk'), resource, observer, observerStore, notificationHistory, ...production]);
  console.log("PASS full production cast SDK signature compilation");
  if (!process.argv.includes("--sdk-only")) {
  const sources = [observer, observerStore, notificationHistory];
  for (const [path, source] of Object.entries(nativeReviewJsonSources())) sources.push(put(path, source));
  for (const [path, source] of Object.entries(mocks)) {
    const extended = path.endsWith('/WifiP2pManager.java') ? source
      .replace('public boolean holdGroup;', 'public boolean holdGroup;public boolean holdRemove;public ActionListener removeCallback;public boolean holdInfo;public ConnectionInfoListener infoCallback;public WifiP2pInfo info;public void cancelConnect(Channel c,ActionListener l){if(l!=null)l.onSuccess();}')
      .replace('removes++;l.onSuccess();', 'removes++;removeCallback=l;if(!holdRemove)l.onSuccess();')
      .replace('infos++;}', 'infos++;infoCallback=l;if(!holdInfo&&info!=null)l.onConnectionInfoAvailable(info);}') : source;
    sources.push(put(path, extended));
  }
  for (const file of production) {
    let text = readFileSync(file, 'utf8');
    if (file.endsWith('CastP2pLink.java')) text = text.replaceAll('new Socket()', 'new OfflineSocket()').replaceAll('new ServerSocket()', 'new OfflineServerSocket()')
      .replace('import java.net.NetworkInterface;', '').replace('import java.net.InterfaceAddress;', '')
      .replace(/\bNetworkInterface\b/g, 'OfflineNetworkInterface').replace(/\bInterfaceAddress\b/g, 'OfflineInterfaceAddress');
    sources.push(put(`${pkg.replaceAll('.', '/')}/${file.split(/[\\/]/).at(-1)}`, text));
  }
  sources.push(put(`${pkg.replaceAll('.', '/')}/OfflineSockets.java`, boundary.replace('static volatile int connects;', 'static volatile int connects; static OfflineSocket last; OfflineSocket(){last=this;}')));
  sources.push(put(`${pkg.replaceAll('.', '/')}/CastLifecycleCase.java`, cases));
  sources.push(join(root, 'test/coui-cast-parity/CastParityCases.java'));
  sources.push(join(root, 'test/coui-cast-parity/CastProtocolRegression.java'));
  // 桩签名也用 SDK 验证编译；运行只用 mocks + Gson，不把 android.jar 当可运行Android。
  run(env.javac, ['-encoding', 'UTF-8', '-cp', [env.gson, env.androidJar].join(delimiter), '-d', join(temp, 'classes'), ...sources]);
  console.log(run(env.java, ['-Dfile.encoding=UTF-8', '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8', '-cp', [join(temp, 'classes'), env.gson].join(delimiter), `${pkg}.CastLifecycleCase`]));
  }
} finally {
  const resolved = resolve(temp);
  assert.equal(dirname(resolved), resolve(tmpdir()), 'Temporary cleanup must stay inside OS temp');
  assert.ok(basename(resolved).startsWith('coui-cast-parity-'), 'Unexpected temporary directory');
  rmSync(resolved, { recursive: true, force: true });
}
console.log('LIMIT: real cast diagnostic epochs/aggregation and observer calls with Android/Socket mocks; AppLog is an in-memory call spy, not journal persistence/redaction. No physical casting, OS notification delivery or device acceptance.');
