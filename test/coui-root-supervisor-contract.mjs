// 离线执行生产 root 协议、授权控制与 socket 监听；替换 Android/命令边界，不启动 Gradle。
// node test/coui-root-supervisor-contract.mjs
// 需要本机 JDK、已缓存 Gson；shell quoting 使用本机 sh（COUI_ROOT_TEST_SH 可覆盖）。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(javaHome, 'bin/java.exe'), javac = path.join(javaHome, 'bin/javac.exe');
const shell = process.env.COUI_ROOT_TEST_SH || 'C:/Program Files/MI/HyperConnect/2.0.3.566/resources/mingit/bin/sh.exe';
for (const binary of [java, javac, shell]) assert.ok(existsSync(binary), '缺少本机依赖：' + binary);
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
let gson;
for (const version of readdirSync(cache).sort().reverse()) {
  for (const hash of readdirSync(path.join(cache, version))) {
    const candidate = path.join(cache, version, hash, 'gson-' + version + '.jar');
    if (existsSync(candidate)) { gson = candidate; break; }
  }
  if (gson) break;
}
assert.ok(gson, '需要已缓存 Gson；不下载依赖');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-root-contract-'));
const classes = path.join(temp, 'classes');
const sources = [];
function put(relative, text) {
  const file = path.join(temp, relative);
  mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); sources.push(file);
}
function run(command, args) {
  const result = spawnSync(command, args, { encoding: 'utf8', timeout: 30_000, maxBuffer: 2 * 1024 * 1024 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr || 'exit ' + result.status);
}
const stubs = {
'android/content/SharedPreferences.java':
'package android.content; import java.util.*; public class SharedPreferences { private final Map<String,Object> values=new java.util.concurrent.ConcurrentHashMap<>(); public boolean getBoolean(String k,boolean d){ return (Boolean)values.getOrDefault(k,d); } public int getInt(String k,int d){return (Integer)values.getOrDefault(k,d);} public long getLong(String k,long d){return (Long)values.getOrDefault(k,d);} public Editor edit(){return new Editor();} public class Editor { public Editor putBoolean(String k,boolean v){values.put(k,v);return this;} public Editor putInt(String k,int v){values.put(k,v);return this;} public Editor putLong(String k,long v){values.put(k,v);return this;} public boolean commit(){return true;} public void apply(){} } }',
'android/content/Context.java':
'package android.content; import java.io.*; public class Context { private final File dir; private final SharedPreferences prefs=new SharedPreferences(); public Context(File dir){this.dir=dir;dir.mkdirs();} public Context getApplicationContext(){return this;} public SharedPreferences getSharedPreferences(String n,int mode){return prefs;} public File getNoBackupFilesDir(){return dir;} public String getPackageName(){return "io.github.lswlc33.zeehocoui";} public android.content.pm.ApplicationInfo getApplicationInfo(){return new android.content.pm.ApplicationInfo();} public Object getContentResolver(){return null;} }',
'android/content/pm/ApplicationInfo.java': 'package android.content.pm; public class ApplicationInfo { public String sourceDir="/data/app/with space/a\'b$HOME\\\\line/base.apk"; }',
'android/os/Process.java': 'package android.os; public class Process { public static int uid=10123; public static int myUid(){return uid;} public static int myPid(){return 2468;} }',
'android/os/SystemClock.java': 'package android.os; public class SystemClock { public static long elapsedRealtime(){return System.nanoTime()/1000000L;} }',
'android/provider/Settings.java': 'package android.provider; public class Settings { public static class Global { public static int getInt(Object r,String k,int d){return 3;} } }',
'android/system/StructStat.java': 'package android.system; public class StructStat { public int st_uid=10123; }',
'android/system/Os.java': 'package android.system; import java.nio.file.*; public class Os { public static void rename(String a,String b)throws Exception {Files.move(Path.of(a),Path.of(b),StandardCopyOption.REPLACE_EXISTING);} public static StructStat lstat(String p){return new StructStat();} public static void setsid(){} }',
'android/util/Log.java': 'package android.util; public class Log { public static int w(String tag,String message,Throwable t){ return 0; } }',
'android/net/Credentials.java': 'package android.net; public class Credentials { private final int uid; Credentials(int uid){this.uid=uid;} public int getUid(){return uid;} }',
'android/net/LocalSocketAddress.java': 'package android.net; public class LocalSocketAddress { final String name; public LocalSocketAddress(String name){this.name=name;} }',
'android/net/LocalServerSocket.java': 'package android.net; import java.io.*; import java.util.concurrent.*; public class LocalServerSocket { static final ConcurrentMap<String,LocalServerSocket> servers=new ConcurrentHashMap<>(); final BlockingQueue<LocalSocket> clients=new LinkedBlockingQueue<>(); final int uid=android.os.Process.myUid(); public LocalServerSocket(String name)throws IOException {if(servers.putIfAbsent(name,this)!=null)throw new IOException("taken");} public LocalSocket accept()throws IOException {try{return clients.take();}catch(InterruptedException e){throw new IOException(e);}} }',
'android/net/LocalSocket.java':
'package android.net; import java.io.*; import java.util.concurrent.*; public class LocalSocket implements AutoCloseable { private final int localUid; private int peerUid,timeout=250; private final BlockingQueue<Integer> incoming=new LinkedBlockingQueue<>(); private LocalSocket remote; public LocalSocket(){this(android.os.Process.myUid());} public LocalSocket(int uid){localUid=uid;} public void connect(LocalSocketAddress address)throws IOException {LocalServerSocket server=LocalServerSocket.servers.get(address.name);if(server==null)throw new IOException("offline");LocalSocket accepted=new LocalSocket(server.uid);accepted.peerUid=localUid;accepted.remote=this;remote=accepted;peerUid=server.uid;server.clients.add(accepted);} public void setSoTimeout(int value){timeout=value;} public Credentials getPeerCredentials(){return new Credentials(peerUid);} public InputStream getInputStream(){return new InputStream(){public int read()throws IOException{try{Integer c=incoming.poll(timeout,TimeUnit.MILLISECONDS);if(c==null)throw new java.net.SocketTimeoutException();return c;}catch(InterruptedException e){throw new IOException(e);}}};} public OutputStream getOutputStream(){return new OutputStream(){public void write(int c)throws IOException{if(remote==null)throw new IOException("closed");remote.incoming.add(c&255);}};} public void close(){incoming.add(-1);if(remote!=null)remote.incoming.add(-1);} }',
'io/github/lswlc33/zeehowebnext/BuildConfig.java': 'package io.github.lswlc33.zeehowebnext; final class BuildConfig { static final String APPLICATION_ID="io.github.lswlc33.zeehocoui"; }',
'io/github/lswlc33/zeehowebnext/NativeStore.java': 'package io.github.lswlc33.zeehowebnext; import android.content.Context; class NativeStore { static boolean background,configured; static boolean backgroundEnabled(Context c){return background;} static boolean monitorConfigured(Context c){return configured;} }',
'io/github/lswlc33/zeehowebnext/KeepaliveModule.java': 'package io.github.lswlc33.zeehowebnext; import android.content.Context; import org.json.JSONObject; class KeepaliveModule { static boolean legacy; static JSONObject detect(Context c)throws Exception{return new JSONObject().put("installed",legacy);} }',
'io/github/lswlc33/zeehowebnext/MonitorService.java': 'package io.github.lswlc33.zeehowebnext; class MonitorService { static boolean running; static boolean isRunning(){return running;} static long supervisorRetryAt(){return 0;} }'
};
const harness = String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.Context;
import android.net.*;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class RootSupervisorContract {
    static int checks;
    static void expect(boolean ok,String message){if(!ok)throw new AssertionError(message);checks++;}
    static void set(String key,Object value)throws Exception { Field f=RootSupervisor.class.getDeclaredField(key);f.setAccessible(true);f.set(null,value); }
    static Object get(String key)throws Exception { Field f=RootSupervisor.class.getDeclaredField(key);f.setAccessible(true);return f.get(null); }
    static void reconcile(boolean requested)throws Exception { Method m=RootSupervisor.class.getDeclaredMethod("reconcile",boolean.class);m.setAccessible(true);m.invoke(null,requested); }
    static JSONObject policy()throws Exception {Method m=RootSupervisor.class.getDeclaredMethod("policy");m.setAccessible(true);return (JSONObject)m.invoke(null);}
    static JSONObject fixture(){return new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("package",BuildConfig.APPLICATION_ID).put("uid",10123).put("apk","/data/app/a'b/base.apk").put("instance","instance-one").put("elapsed",2000).put("expiresAt",902000).put("enabled",true).put("authorizationEpoch",0L).put("revision","revision-one").put("challenge","challenge-one");}
    static void protocol()throws Exception {
        expect(RootSupervisorProtocol.validIdentity(BuildConfig.APPLICATION_ID,10123),"正式包名必须可用");
        expect(RootSupervisorProtocol.validIdentity(BuildConfig.APPLICATION_ID,1010123),"次用户 UID 必须可用");
        expect(!RootSupervisorProtocol.validIdentity("io.github.lswlc33.zeehowebnext",10123),"旧包不能冒用新身份");
        expect(!RootSupervisorProtocol.validIdentity(BuildConfig.APPLICATION_ID+".uiprobe",10123),"变体必须精确匹配");
        expect(!RootSupervisorProtocol.validIdentity(BuildConfig.APPLICATION_ID,0),"应用 UID 不能为 root");
        expect(!RootSupervisorProtocol.validIdentity(BuildConfig.APPLICATION_ID,99001),"拒绝隔离 UID");
        expect(RootSupervisorProtocol.controlPath(BuildConfig.APPLICATION_ID,1010123).startsWith("/data/user/10/"),"control 使用 Android 用户");
        JSONObject p=fixture();
        expect(RootSupervisorProtocol.hello(p,p,0),"真实 root hello");
        expect(!RootSupervisorProtocol.hello(p,p,10123),"普通 UID 不能冒充 root");
        JSONObject stale=new JSONObject(p.toString()).put("instance","old-process");
        expect(!RootSupervisorProtocol.hello(stale,p,0),"拒绝旧实例 hello");
        JSONObject other=new JSONObject(p.toString()).put("apk","/old/base.apk");
        expect(!RootSupervisorProtocol.hello(other,p,0),"拒绝旧 APK");
        expect(RootSupervisorProtocol.reply(p,p,10123,2100),"App 对端与新策略有效");
        expect(!RootSupervisorProtocol.reply(p,p,0,2100),"daemon 拒绝非 app 对端");
        expect(!RootSupervisorProtocol.reply(p,p,10123,92000),"拒绝过期策略");
        expect(!RootSupervisorProtocol.reply(p,p,10123,1000),"拒绝未来策略");
        expect(!RootSupervisorProtocol.acknowledged(new JSONObject(),p),"没有 ACK 不能成功");
        expect(!RootSupervisorProtocol.acknowledged(new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("ack","old"),p),"错挑战不能成功");
        expect(RootSupervisorProtocol.acknowledged(new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("ack","challenge-one"),p),"当前挑战可确认");
        expect(!RootSupervisorProtocol.automaticProbe("30.5:MAGISKSU",false),"首装 Magisk 不执行 su");
        expect(RootSupervisorProtocol.automaticProbe("30.5:MAGISKSU",true),"曾实测授权 Magisk 自动复核");
        expect(!RootSupervisorProtocol.automaticProbe("unknown-su",true),"未知管理器不能自动弹窗");
        expect(!RootSupervisorProtocol.silentManager("30.5:MAGISKSU"),"MAGISKSU 子串不能识别成 KSU");
        expect(RootSupervisorProtocol.automaticProbe("APatch",false),"APatch 授权策略探测");
        expect(RootSupervisorProtocol.automaticProbe("KernelSU",false),"KernelSU 只允许已授权策略直通");
        try {RootSupervisorProtocol.readLine(new ByteArrayInputStream(("x".repeat(4097)+"\n").getBytes(StandardCharsets.UTF_8)));throw new AssertionError("超长协议应拒绝");}catch(IOException expected){checks++;}
        try {RootSupervisorProtocol.readLine(new ByteArrayInputStream("partial".getBytes(StandardCharsets.UTF_8)));throw new AssertionError("截断协议应拒绝");}catch(EOFException expected){checks++;}
    }
    static void quoting(String shell)throws Exception {
        String sample="/data/app/with space/a'b/$HOME; printf bad/base.apk";
        String command="printf '%s' "+RootSupervisorProtocol.quote(sample);
        expect(sample.equals(RootSupervisorProtocol.run(new String[]{shell,"-c",command},3000)),"含单引号 APK 实际 shell 往返");
        String launch=RootSupervisorProtocol.launch(BuildConfig.APPLICATION_ID,10123,sample,"/data/a'b/control.json","/data/a'b/log");
        // 将命令中固定 app_process 换成纯 shell 捕获函数；实际执行同一 quoting、环境赋值和后台重定向。
        String transformed=launch.replace("/system/bin/app_process", "capture");
        String capture="capture() { printf '%s\\n' \"$CLASSPATH\" \"$@\"; }; "+transformed.replace(" >"+RootSupervisorProtocol.quote("/data/a'b/log")+" 2>&1", "")+" wait";
        Path script=Files.createTempFile("root-command-", ".sh");
        String out;
        try { Files.writeString(script,capture);out=RootSupervisorProtocol.run(new String[]{shell,script.toString().replace('\\','/')},3000); }
        finally { Files.deleteIfExists(script); }
        expect(out.contains(sample+"\n"),"启动命令 CLASSPATH 与 argv 保留单引号");
        expect(out.contains("/data/a'b/control.json"),"控制文件路径保留单引号");
        String broken="'"+sample.replace("'","'''")+"'";
        try {String result=RootSupervisorProtocol.run(new String[]{shell,"-c","printf '%s' "+broken},3000);expect(!sample.equals(result),"回归应检出旧转义破坏");}catch(IOException expected){checks++;}
    }
    static Context initialize(File directory,boolean denied)throws Exception {
        Context app=new Context(directory);
        app.getSharedPreferences("root_supervisor",0).edit().putBoolean("authorizationDenied",denied).commit();
        // 避开定时器；仍执行生产 reconcile 与生产 listener。
        java.util.concurrent.ScheduledExecutorService io=(java.util.concurrent.ScheduledExecutorService)get("IO");io.shutdownNow();
        try {RootSupervisor.initialize(app);}catch(java.util.concurrent.RejectedExecutionException expected){}
        expect(((java.util.concurrent.CountDownLatch)get("SERVER_READY")).await(2,java.util.concurrent.TimeUnit.SECONDS),"生产监听已就绪");
        return app;
    }
    static void successCommands(List<String> calls)throws Exception {
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->{
            calls.add(String.join(" ",command));
            if(command.length==2)return "30.5:MAGISKSU";
            if(command[2].equals("id -u"))return "0";
            link(true,0);return "";
        });
    }
    static void state(File directory)throws Exception {
        Context app=initialize(directory,false);
        List<String> calls=new ArrayList<>();
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->{calls.add(String.join(" ",command));if(command.length==2)return "30.5:MAGISKSU";throw new IOException("denied");});
        reconcile(false);
        expect(calls.size()==1&&calls.get(0).equals("su -v"),"首装仅执行版本查询");
        expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("enabled"),"首次未授权不能启用");
        calls.clear();set("nextProbe",0L);app.getSharedPreferences("root_supervisor",0).edit().putBoolean("enabled",true).apply();reconcile(false);
        expect(calls.size()==1,"旧 enabled 意图不能充当授权证据");
        calls.clear();set("nextProbe",0L);app.getSharedPreferences("root_supervisor",0).edit().putBoolean("confirmedGrant",true).apply();reconcile(false);
        expect(calls.contains("su -c id -u"),"Magisk 进程重启后自动验证");
        expect(!app.getSharedPreferences("root_supervisor",0).getBoolean("confirmedGrant",true),"拒绝后清掉自动验证资格");
        calls.clear();set("nextProbe",0L);reconcile(false);expect(calls.isEmpty(),"拒绝后不再后台重复请求");
        calls.clear();reconcile(true);expect(calls.contains("su -c id -u"),"用户主动操作可再次申请");
        successCommands(calls);reconcile(true);
        JSONObject status=new JSONObject(RootSupervisor.status(app));
        expect(status.optBoolean("rootGranted")&&status.optBoolean("enabled")&&status.optBoolean("running"),"授权与 ACK 后才启用/连接");
        expect(!status.optBoolean("active")&&status.optString("reason").equals("background_disabled"),"无后台配置仍正确连接但不监控");
        calls.clear();reconcile(false);expect(calls.isEmpty(),"新鲜连接且近期 su 验证成功允许自动快路径");
        calls.clear();reconcile(true);expect(calls.contains("su -c id -u"),"新鲜连接的主动 request 仍必须重验 su");
        expect(calls.size()==2,"已有连接重验成功无需重复启动 daemon");
        long verified=(Long)get("authorizationVerifiedAt");link(true,0);
        expect(verified==(Long)get("authorizationVerifiedAt"),"握手不能刷新授权验证时间");
        set("authorizationVerifiedAt",android.os.SystemClock.elapsedRealtime()-RootSupervisorProtocol.AUTH_FRESH_MS-1);set("nextProbe",0L);
        calls.clear();reconcile(false);expect(calls.contains("su -c id -u"),"新鲜连接但授权验证过期须重新验证");
        // 老连接在 challenge 后等待 ACK，此时主动 su 被拒绝；迟到 ACK 不能复活。
        LocalSocket pending=new LocalSocket(0);pending.connect(new LocalSocketAddress(RootSupervisor.socketName(10123)));pending.setSoTimeout(3000);
        RootSupervisor.writeLine(pending.getOutputStream(),policy().toString());
        JSONObject challenge=new JSONObject(RootSupervisor.readLine(pending.getInputStream()));
        calls.clear();set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->{calls.add(String.join(" ",command));if(command.length==2)return "30.5:MAGISKSU";throw new IOException("revoked");});
        reconcile(true);
        expect(calls.contains("su -c id -u"),"撤权时新鲜连接也实际重新请求");
        RootSupervisor.writeLine(pending.getOutputStream(),new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("ack",challenge.optString("challenge")).toString());pending.close();Thread.sleep(30);
        status=new JSONObject(RootSupervisor.status(app));
        expect(!status.optBoolean("rootGranted")&&!status.optBoolean("running")&&!status.optBoolean("enabled"),"迟到 ACK 不能冲掉拒绝");
        expect((Long)get("lastSeen")==0L,"拒绝清空 lastSeen");
        JSONObject disk=new JSONObject(Files.readString(new File(directory,"root-supervisor.json").toPath()));
        expect(!disk.optBoolean("enabled")&&!disk.optBoolean("watch"),"拒绝显式写 disabled 策略通知 daemon");
        expect(app.getSharedPreferences("root_supervisor",0).getBoolean("authorizationDenied",false),"拒绝跨进程持久保存");
        // 旧 hello 使用拒绝前的代次，仍收到 disabled 且不能将权限重新变成 true。
        JSONObject oldHello=new JSONObject(challenge.toString());
        disabledHello(oldHello);
        expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("rootGranted"),"拒绝后旧 hello 不能重新确认授权");
        link(true,0);expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("running"),"拒绝后当前代次 hello 也不能恢复");
        calls.clear();reconcile(false);expect(calls.isEmpty(),"拒绝后自动 reconcile 不循环申请");
        java.util.concurrent.atomic.AtomicInteger launches=new java.util.concurrent.atomic.AtomicInteger();
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->{
            if(command.length==2)return "30.5:MAGISKSU";
            if(command[2].equals("id -u")){expect(timeout==60000L,"主动申请给授权框六十秒等待");return "0";}
            if(launches.incrementAndGet()>1)link(true,0); // 第一次模拟旧 daemon 仍持锁，第二次完成交接。
            return "";
        });
        reconcile(true);
        expect(launches.get()==2,"旧 daemon 短暂持锁后同一握手窗口重试启动");
        expect(!app.getSharedPreferences("root_supervisor",0).getBoolean("authorizationDenied",true),"只有新 su 成功解除拒绝");
        expect(new JSONObject(RootSupervisor.status(app)).optBoolean("running"),"用户重授后可重新握手");
        NativeStore.background=true;set("lastSeen",0L);link(true,0);status=new JSONObject(RootSupervisor.status(app));
        expect(status.optString("reason").equals("unconfigured")&&!status.optBoolean("active"),"账号未配置单独显示");
        NativeStore.configured=true;set("lastSeen",0L);link(true,0);status=new JSONObject(RootSupervisor.status(app));
        expect(status.optBoolean("active")&&!status.optBoolean("monitorRunning"),"监督可用不能冒充业务运行");
        KeepaliveModule.legacy=true;link(true,0);status=new JSONObject(RootSupervisor.status(app));
        expect(!status.optBoolean("active")&&status.optString("reason").equals("legacy_module"),"legacy 接管时不重复恢复");KeepaliveModule.legacy=false;
        set("lastSeen",0L);set("rootGranted",false);link(false,0);
        status=new JSONObject(RootSupervisor.status(app));expect(!status.optBoolean("running")&&!status.optBoolean("rootGranted"),"root 只连 socket 无 ACK 仍离线");
        set("lastSeen",0L);link(true,10123);expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("running"),"伪造 root 对端不能上线");
        set("lastSeen",android.os.SystemClock.elapsedRealtime()-91000);expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("running"),"握手超时自动离线");
        set("lastSeen",0L);set("rootGranted",false);set("nextProbe",0L);
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->command.length==2?"KernelSU":"2000");
        reconcile(false);expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("rootGranted"),"su 退出成功但非 UID 0 不能授权");
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->{
            if(command.length==2)return "30.5:MAGISKSU";
            if(command[2].equals("id -u"))return "0";
            throw new IOException("revoked_between_id_and_launch");
        });
        reconcile(true);status=new JSONObject(RootSupervisor.status(app));
        expect(!status.optBoolean("rootGranted")&&!status.optBoolean("running"),"UID 验证后启动命令被拒也必须撤销本次授权");
        expect(!new JSONObject(Files.readString(new File(directory,"root-supervisor.json").toPath())).optBoolean("enabled"),"启动阶段拒绝同样通知 daemon 停止");
    }
    static void disabledHello(JSONObject hello)throws Exception {
        try(LocalSocket socket=new LocalSocket(0)) {
            socket.connect(new LocalSocketAddress(RootSupervisor.socketName(10123)));socket.setSoTimeout(3000);
            RootSupervisor.writeLine(socket.getOutputStream(),hello.toString());
            JSONObject stop=new JSONObject(RootSupervisor.readLine(socket.getInputStream()));
            expect(!stop.optBoolean("enabled")&&!stop.optBoolean("watch"),"旧 root 连接得到停用指令");
            RootSupervisor.writeLine(socket.getOutputStream(),new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("ack",stop.optString("challenge")).toString());
        }
        Thread.sleep(30);
    }
    static void restart(File directory,boolean denied)throws Exception {
        Context app=initialize(directory,denied);
        // 当前初始化真实读取持久拒绝位；不通过设置内存字段绕过生产加载。
        set("commands",(RootSupervisorProtocol.Commands)(command,timeout)->"unknown-su");
        reconcile(false);
        if(denied) {
            disabledHello(policy());
            expect(!new JSONObject(RootSupervisor.status(app)).optBoolean("rootGranted"),"App 重启后旧 daemon 不能解除持久拒绝");
        } else {
            link(true,0);
            expect(new JSONObject(RootSupervisor.status(app)).optBoolean("running"),"未被拒绝的新 App 进程可接受已有 daemon 握手");
            expect((Long)get("authorizationVerifiedAt")==0L,"重启握手不是本进程 su 授权验证");
            List<String> calls=new ArrayList<>();successCommands(calls);set("nextProbe",0L);reconcile(false);
            expect(calls.contains("su -c id -u"),"重启后的新鲜握手仍须实际 su 复核");
        }
    }
    static void link(boolean ack,int peer)throws Exception {
        LocalSocket socket=new LocalSocket(peer);socket.connect(new LocalSocketAddress(RootSupervisor.socketName(10123)));socket.setSoTimeout(3000);
        JSONObject p=policy();RootSupervisor.writeLine(socket.getOutputStream(),p.toString());
        try {
            JSONObject received=new JSONObject(RootSupervisor.readLine(socket.getInputStream()));
            if(ack&&received.optBoolean("enabled"))RootSupervisor.writeLine(socket.getOutputStream(),new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("ack",received.optString("challenge")).toString());
        }catch(IOException expected){if(peer==0)throw expected;}finally{socket.close();}
        Thread.sleep(30);
    }
    static class DaemonFiles {
        final File apk, control;
        JSONObject observed;
        long modified,size;
        DaemonFiles(File parent,String name)throws Exception {
            File dir=new File(parent,name);dir.mkdirs();
            apk=new File(dir,"base.apk");Files.writeString(apk.toPath(),"offline-apk-fixture");
            control=new File(dir,"root-supervisor.json");
            long now=android.os.SystemClock.elapsedRealtime();
            observed=new JSONObject().put("protocol",RootSupervisorProtocol.VERSION).put("package",BuildConfig.APPLICATION_ID)
                .put("uid",10123).put("apk",apk.getPath()).put("instance","daemon-instance")
                .put("authorizationEpoch",0L).put("revision","revision-one").put("enabled",true).put("watch",true)
                .put("elapsed",now).put("expiresAt",now+RootSupervisorProtocol.POLICY_LEASE_MS);
            write(observed);modified=control.lastModified();size=control.length();
        }
        void write(JSONObject p)throws Exception {
            Path staged=Files.createTempFile(control.getParentFile().toPath(),"policy-",".tmp");
            Files.writeString(staged,p.toString());Files.move(staged,control.toPath(),StandardCopyOption.REPLACE_EXISTING);
        }
        int state(){return RootSupervisorDaemon.policyState(apk,control,10123,BuildConfig.APPLICATION_ID,observed,modified,size);}
    }
    interface Mutation { void run(DaemonFiles files)throws Exception; }
    static void daemonExit(File parent,String name,Mutation mutation)throws Exception {
        DaemonFiles f=new DaemonFiles(parent,name);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure=new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker=new Thread(()->{try{RootSupervisorDaemon.supervise(BuildConfig.APPLICATION_ID,10123,f.apk,f.control);}catch(Throwable e){failure.set(e);}},"daemon-exit-fixture");
        worker.start();
        try {
            Thread.sleep(100);
            expect(worker.isAlive(),"daemon 实际进入等待循环："+name);
            mutation.run(f);
            worker.join(2500);
            expect(!worker.isAlive(),"daemon 在一秒检查周期响应退出："+name);
            expect(failure.get()==null,"daemon 正常退出："+name);
        } finally { if(worker.isAlive()){worker.interrupt();worker.join(1500);} }
    }
    static void daemon(File parent)throws Exception {
        long now=2000L;
        JSONObject p=fixture();
        expect(RootSupervisorProtocol.validLease(p,now),"离线策略租约有效");
        expect(!RootSupervisorProtocol.validLease(p,902000L),"十五分钟边界到期即失效");
        expect(!RootSupervisorProtocol.validLease(new JSONObject(p.toString()).put("expiresAt",902001L),now),"不能伪造超过十五分钟租约");
        expect(!RootSupervisorProtocol.validLease(p,1000L),"拒绝跨启动时钟回退策略");
        expect(!RootSupervisorProtocol.sameAuthorization(p,new JSONObject(p.toString()).put("authorizationEpoch",1L)),"旧授权代次不匹配");
        expect(!RootSupervisorProtocol.reply(new JSONObject(p.toString()).put("authorizationEpoch",1L),p,10123,2100L),"新代次不能沿用旧启用回复");
        expect(RootSupervisorProtocol.reply(new JSONObject(p.toString()).put("authorizationEpoch",1L).put("enabled",false),p,10123,2100L),"新代次 disabled 指令可通知旧 daemon");
        DaemonFiles f=new DaemonFiles(parent,"snapshot");
        expect(f.state()==RootSupervisorDaemon.UNCHANGED,"有效原策略保持等待");
        JSONObject replaced=new JSONObject(f.observed.toString()).put("revision","revision-two");
        f.write(replaced);Files.setLastModifiedTime(f.control.toPath(),java.nio.file.attribute.FileTime.fromMillis(f.modified));
        expect(f.control.length()==f.size,"构造同长度同毫秒原子替换");
        expect(f.state()==RootSupervisorDaemon.CHANGED,"revision 检出同时间同长度文件替换");
        long begin=System.nanoTime();
        expect(RootSupervisorDaemon.awaitPolicy(f.apk,f.control,10123,BuildConfig.APPLICATION_ID,f.observed,f.modified,f.size),"等待前已变化立即刷新");
        expect((System.nanoTime()-begin)/1000000L<300,"读后写入不会漏变化睡满三十秒");
        f.write(new JSONObject(f.observed.toString()).put("instance","next-app-instance"));
        expect(f.state()==RootSupervisorDaemon.CHANGED,"宿主新实例使 daemon 重新读取和握手");
        f.write(new JSONObject(f.observed.toString()).put("enabled",false).put("watch",false));
        expect(f.state()==RootSupervisorDaemon.STOP,"拒绝策略使等待立即停止");
        f.write(new JSONObject(f.observed.toString()).put("apk",new File(f.apk.getParentFile(),"upgrade.apk").getPath()));
        expect(f.state()==RootSupervisorDaemon.STOP,"旧 APK 仍存在也因新策略身份退出");
        f.write(new JSONObject(f.observed.toString()).put("elapsed",0L).put("expiresAt",1L));
        expect(f.state()==RootSupervisorDaemon.STOP,"过期磁盘策略不能继续恢复");
        daemonExit(parent,"upgrade-removed",files->Files.delete(files.apk.toPath()));
        daemonExit(parent,"upgrade-identity",files->files.write(new JSONObject(files.observed.toString()).put("apk",new File(files.apk.getParentFile(),"new.apk").getPath())));
        daemonExit(parent,"revocation",files->files.write(new JSONObject(files.observed.toString()).put("enabled",false).put("watch",false)));
        daemonExit(parent,"lease-expired",files->files.write(new JSONObject(files.observed.toString()).put("elapsed",0L).put("expiresAt",1L)));
        daemonExit(parent,"lease-natural-expiry",files->{
            long tick=android.os.SystemClock.elapsedRealtime();
            files.observed=new JSONObject(files.observed.toString()).put("elapsed",tick).put("expiresAt",tick+400L);
            files.write(files.observed); // 等待循环在没有后续写入时也必须因时间到期退出。
        });
    }
    public static void main(String[] args)throws Exception {
        if(args.length>2){restart(new File(args[1]),args[2].equals("denied"));}
        else{protocol();quoting(args[0]);state(new File(args[1]));daemon(new File(args[1]));}
        System.out.println("PASS root supervisor: "+checks+" assertions; production policy/listener/daemon + actual shell quoting; Android boundaries stubbed");
    }
}
`;

try {
  mkdirSync(classes, { recursive: true });
  for (const [name, text] of Object.entries({ ...jsonStubs, ...stubs })) put(name, text);
  for (const name of ['RootSupervisorProtocol.java', 'RootSupervisor.java', 'RootSupervisorDaemon.java'])
    put('io/github/lswlc33/zeehowebnext/' + name, readFileSync(path.join(source, name), 'utf8'));
  put('io/github/lswlc33/zeehowebnext/RootSupervisorContract.java', harness);
  const response = path.join(temp, 'javac.args');
  writeFileSync(response, ['-encoding', 'UTF-8', '-classpath', gson, '-d', classes, ...sources].map(x => '"' + x.replaceAll('\\', '/') + '"').join('\n'));
  run(javac, ['@' + response]);
  const androidJar = 'E:/Android/Sdk/platforms/android-37.0/android.jar';
  assert.ok(existsSync(androidJar), '需要已安装 Android SDK；不下载依赖');
  const androidClasses = path.join(temp, 'android-api-classes');
  mkdirSync(androidClasses);
  const productionNames = ['BuildConfig.java', 'NativeStore.java', 'KeepaliveModule.java', 'MonitorService.java', 'RootSupervisorProtocol.java', 'RootSupervisor.java', 'RootSupervisorDaemon.java'];
  const androidArgs = path.join(temp, 'android-javac.args');
  writeFileSync(androidArgs, ['-encoding', 'UTF-8', '-classpath', androidJar, '-d', androidClasses, ...productionNames.map(name => path.join(temp, 'io/github/lswlc33/zeehowebnext', name))].map(x => '"' + x.replaceAll('\\', '/') + '"').join('\n'));
  run(javac, ['@' + androidArgs]);
  console.log('PASS root production Java against installed Android SDK; no Gradle');
  run(java, ['-cp', classes + path.delimiter + gson, 'io.github.lswlc33.zeehowebnext.RootSupervisorContract', shell, path.join(temp, 'app-private')]);
  for (const mode of ['denied', 'permitted']) run(java, ['-cp', classes + path.delimiter + gson, 'io.github.lswlc33.zeehowebnext.RootSupervisorContract', shell, path.join(temp, 'restart-' + mode), mode]);
} finally { rmSync(temp, { recursive: true, force: true }); }
