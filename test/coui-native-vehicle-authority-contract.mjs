// Execute the complete production NativeStore against synthetic canonical-authority and Android boundaries.
// No Gradle, real credentials, network, account data, or device access.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const pkg='io/github/lswlc33/zeehowebnext/';
const javaHome=process.env.JAVA_HOME||'E:/Java/jdk-21.0.12.1+1';
const binary=name=>path.join(javaHome,'bin',name+(process.platform==='win32'?'.exe':''));
for(const name of ['java','javac'])assert.ok(existsSync(binary(name)),'A local JDK is required');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1/com.google.code.gson/gson');
let gson;
for(const version of readdirSync(cache).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))){for(const hash of readdirSync(path.join(cache,version))){const p=path.join(cache,version,hash,'gson-'+version+'.jar');if(existsSync(p)){gson=p;break;}}if(gson)break;}
assert.ok(gson,'A cached Gson jar is required; no dependency downloads');
const helper=readFileSync(path.join(src,'CouiAccountRetention.kt'),'utf8');
const vehicleAllowed=helper.match(/@JvmStatic fun vehicleAllowed\([\s\S]*?\n    \}/)?.[0]||'';
assert.ok(vehicleAllowed.includes('vin in it.vins')&&!vehicleAllowed.includes('historyVins')&&!vehicleAllowed.includes('NativeStore.'),'Production helper must authorize only CURRENT proof.vins without NativeStore recursion');
const startup=readFileSync(path.join(src,'CouiStartupRoutes.kt'),'utf8');
assert.ok(startup.includes('NativeStore.vehicleSessions(context)'),'Startup recovery must consume filtered production route enumeration');
for(const check of ['it.id == route.vehicleAccountId','it.token == route.vehicleToken','it.userid == route.vehicleUid'])assert.ok(startup.includes(check),'Startup recovery credential boundary: '+check);
const temp=mkdtempSync(path.join(tmpdir(),'coui-native-vehicle-authority-')),classes=path.join(temp,'classes'),sources=[];
function put(relative,text){const p=path.join(temp,relative);mkdirSync(path.dirname(p),{recursive:true});writeFileSync(p,text);sources.push(p);}
function run(name,args){const r=spawnSync(binary(name),args,{encoding:'utf8',timeout:60000,maxBuffer:3*1024*1024,windowsHide:true});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+'\n'+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try {
 for(const [name,text]of Object.entries(jsonStubs))put(name,text);
 put('android/content/SharedPreferences.java',String.raw`package android.content;
import java.util.*;
public class SharedPreferences {
 public interface OnSharedPreferenceChangeListener {void onSharedPreferenceChanged(SharedPreferences prefs,String key);}
 public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener){}
 public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener){}
 private final Map<String,Object> values=new HashMap<>();
 public Map<String,?> getAll(){return new HashMap<>(values);} public boolean contains(String k){return values.containsKey(k);}
 public String getString(String k,String d){return values.containsKey(k)?(String)values.get(k):d;}
 public boolean getBoolean(String k,boolean d){return values.containsKey(k)?(Boolean)values.get(k):d;}
 public int getInt(String k,int d){return values.containsKey(k)?((Number)values.get(k)).intValue():d;}
 public long getLong(String k,long d){return values.containsKey(k)?((Number)values.get(k)).longValue():d;}
 public float getFloat(String k,float d){return values.containsKey(k)?((Number)values.get(k)).floatValue():d;}
 public Editor edit(){return new Editor();}
 public class Editor {
  private final Map<String,Object> changes=new HashMap<>(); private boolean clear;
  public Editor putString(String k,String v){changes.put(k,v);return this;} public Editor putInt(String k,int v){changes.put(k,v);return this;}
  public Editor putLong(String k,long v){changes.put(k,v);return this;} public Editor putFloat(String k,float v){changes.put(k,v);return this;}
  public Editor putBoolean(String k,boolean v){changes.put(k,v);return this;} public Editor remove(String k){changes.put(k,null);return this;}
  public Editor clear(){clear=true;return this;} public boolean commit(){apply();return true;}
  public void apply(){if(clear)values.clear();for(Map.Entry<String,Object> e:changes.entrySet()){if(e.getValue()==null)values.remove(e.getKey());else values.put(e.getKey(),e.getValue());}}
 }
}`);
 put('android/content/Context.java','package android.content; import java.util.*; public class Context { public static final int MODE_PRIVATE=0; private final Map<String,SharedPreferences> files=new HashMap<>(); public static class ApplicationInfo {public String dataDir=System.getProperty("test.snapshot.root");} public ApplicationInfo getApplicationInfo(){return new ApplicationInfo();} public Context getApplicationContext(){return this;} public SharedPreferences getSharedPreferences(String name,int mode){return files.computeIfAbsent(name,k->new SharedPreferences());} }');
 put('android/content/ComponentName.java','package android.content; public class ComponentName {public ComponentName(Context c,Class<?> cls){}}');
 put('android/appwidget/AppWidgetManager.java','package android.appwidget; public class AppWidgetManager {public static AppWidgetManager getInstance(android.content.Context c){return new AppWidgetManager();}public int[] getAppWidgetIds(android.content.ComponentName name){return new int[0];}}');
 put(pkg+'AuthorityBoundaries.java',String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.Context;import java.util.*;
final class CouiAccountRetention {
 static final CouiAccountRetention INSTANCE=new CouiAccountRetention();
 static String hash(String v){try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(v.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(Exception e){throw new RuntimeException(e);}}
 String uidDigest(String v){return hash(v);}
 String scopeKey(String id,String uid,String vin){return "scope:"+hash(new org.json.JSONArray().put(id).put(uidDigest(uid)).put(vin).toString());}
 static class Proof {String credential;Proof(String v){credential=v;}String getCredentialDigest(){return credential;}}
 Proof verified(CouiAccount a,java.util.List<String> vins){return new Proof(hash(a.token));}
 static final Map<String,String[]> accounts=new HashMap<>(),proofCredentials=new HashMap<>();
 static final Map<String,Set<String>> current=new HashMap<>(),history=new HashMap<>();static final Set<String> removing=new HashSet<>();
 static void canonical(String id,String token,String uid,String... vins){accounts.put(id,new String[]{token,uid});proofCredentials.put(id,new String[]{token,uid});current.put(id,new HashSet<>(Arrays.asList(vins)));history.computeIfAbsent(id,k->new HashSet<>()).addAll(Arrays.asList(vins));}
 static boolean accountAllowed(Context c,String id,String token,String uid){return same(accounts.get(id),token,uid);}
 static boolean same(String[] a,String token,String uid){return a!=null&&a[0].equals(token)&&a[1].equals(uid);}
 static boolean vehicleAllowed(Context c,String id,String token,String uid,String vin){return !removing.contains(id)&&accountAllowed(c,id,token,uid)&&same(proofCredentials.get(id),token,uid)&&current.getOrDefault(id,Collections.emptySet()).contains(vin);}
}
final class AppLog {static final class Scope {Scope withRun(String id){return this;}}static Scope scope(Context c,NativeStore.Session s,String source){return new Scope();}static Scope account(Context c,String id,String name,String source){return new Scope();}static void event(Scope scope,String a,String b,String d,String e,String f){}}
final class AccountPool {static final class Entry {String id="",token="",uid="",label="";boolean sameCredential(Entry o){return o!=null&&id.equals(o.id)&&token.equals(o.token)&&uid.equals(o.uid);}}static Entry find(Context c,String id){return null;}static List<Entry> participants(Context c){return new ArrayList<>();}}
final class AutoTaskScheduler {static void cancel(Context c){}}
final class Notify {static void cancelAll(Context c){}static void cancelVehicle(Context c){}}
final class BatteryHistory {static <T>T retentionLocked(Context c,java.util.concurrent.Callable<T> work)throws Exception{return work.call();}static void retentionAssertIdle(){}}
final class ChargeLog {static void retentionDrain(Context c){}static <T>T migrationLocked(java.util.concurrent.Callable<T> work)throws Exception{return work.call();}}
final class CouiAccount {String token;CouiAccount(String id,String token,String uid,String name,String label){this.token=token;}}
final class MonitorIdentity {
 static class AccountTicket {String accountKey;} static class VehicleTicket {String vehicleKey,selectionVersion="",membershipVersion="",vin="",ownerId="";}
 static NativeStore.Session session(Object t){return null;}
 static boolean commitIfAuthorized(Context c,Object t,Runnable r){return false;}
 static boolean commitVehicle(Context c,VehicleTicket t,Runnable r){return false;}
 static void widgetConfigChanged(Context c,Runnable apply){apply.run();}
 static java.util.List<VehicleTicket> pollingVehicles(Context c){return java.util.Collections.emptyList();}
 static java.util.List<AccountTicket> accounts(Context c){return java.util.Collections.emptyList();}
 static java.util.List<VehicleTicket> vehicles(Context c){return java.util.Collections.emptyList();}
 static void backgroundChanged(Context c,boolean on){}
}
class BaseWidget {}
final class WidgetProviders {static List<Class<? extends BaseWidget>> allClasses(){return Collections.emptyList();}}
final class WidgetStats {static final int SLOTS=8,SLOTS_4X2=4;static final class Field {String id;boolean retired;}static List<Field> resolve(List<String> ids,int slots){return Collections.emptyList();}static Field byId(String id){return null;}}
`);
 put(pkg+'NativeVehicleAuthorityContract.java',String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.*;import org.json.*;import java.util.*;
public final class NativeVehicleAuthorityContract {
 static int checks;static final String A="synthetic-account-a",B="synthetic-account-b",T="synthetic-token-a",TB="synthetic-token-b",U="synthetic-uid-a",UB="synthetic-uid-b",V1="VIN_SYNTHETIC_1",V2="VIN_SYNTHETIC_2";
 static void expect(boolean ok,String reason){checks++;if(!ok)throw new AssertionError(reason);}
 static SharedPreferences prefs(Context c){return c.getSharedPreferences("webnext_native",0);}
 static JSONObject route(String owner,String token,String uid,String vin){return new JSONObject().put("vin",vin).put("name","synthetic-name").put("accountId",owner).put("token",token).put("uid",uid);}
 static JSONObject doc(String vin,JSONObject... routes){JSONArray list=new JSONArray();for(JSONObject row:routes)list.put(row);return new JSONObject().put("accountId",A).put("token",T).put("uid",U).put("vin",vin).put("name","synthetic-name").put("vehicles",list);}
 static void raw(Context c,String owner,String token,String uid,String vin,boolean listed){SharedPreferences.Editor e=prefs(c).edit().putString("account_id",A).putString("token",T).putString("uid",U).putString("vin",vin).putString("name","synthetic-name").putString("vehicle_account_id",owner).putString("vehicle_token",token).putString("vehicle_uid",uid);if(listed)e.putString("vehicle_routes",new JSONArray().put(route(owner,token,uid,vin)).toString());else e.remove("vehicle_routes");e.apply();}
 static void rejected(Context c,String vin){NativeStore.Session now=NativeStore.snapshot(c);expect(!now.vehicleReady(),"snapshot masks withdrawn route");expect(now.vin.isEmpty()&&now.name.isEmpty(),"snapshot does not expose unauthorized selected VIN/name");expect(now.vehicleToken.isEmpty()&&now.vehicleUid.isEmpty(),"snapshot masks owner credentials");expect(NativeStore.vehicleSession(c,vin)==null,"target route denied");expect(NativeStore.vehicleTokenFor(c,vin).isEmpty(),"scalar route token denied");expect(NativeStore.vin(c).isEmpty()&&NativeStore.name(c).isEmpty(),"legacy scalar selected route denied");expect(!NativeStore.isConfigured(c)&&!NativeStore.monitorConfigured(c),"stale route cannot configure background monitor");}
 public static void main(String[] args) throws Exception {
  Context c=new Context();CouiAccountRetention.canonical(A,T,U,V1,V2);
  NativeStore.Session captured=NativeStore.updateSessionV2(c,doc(V1,route(A,T,U,V1),route(A,T,U,V2)));
  expect(captured.vehicleReady()&&captured.vin.equals(V1),"initial current route admitted");expect(NativeStore.sameVehicle(c,captured),"initial captured route matches");
  // Canonical successful unbind commits while native prefs remain byte-for-byte stale.
  String stale=prefs(c).getString("vehicle_routes","");CouiAccountRetention.canonical(A,T,U,V2);
  expect(CouiAccountRetention.history.get(A).contains(V1),"fixture historical VIN retained");rejected(c,V1);
  expect(stale.equals(prefs(c).getString("vehicle_routes","")),"read rejection does not require native prefs synchronization");
  expect(NativeStore.sameAccount(c,captured),"VIN withdrawal does not revoke still-valid account credentials");expect(!NativeStore.sameVehicle(c,captured),"captured withdrawn VIN rejected at execution guard");
  boolean[] wrote={false};expect(!NativeStore.withVehicle(c,captured,()->wrote[0]=true)&&!wrote[0],"withdrawn route cannot enter side-effect closure");expect(NativeStore.receiptState(captured)==-1,"strong snapshot invalidates old receipt matching");
  NativeStore.Session valid=NativeStore.vehicleSession(c,V2);expect(valid!=null&&valid.vehicleReady()&&valid.vin.equals(V2),"other CURRENT VIN remains available");expect(NativeStore.vehicleSessions(c).size()==1&&NativeStore.vehicleSessions(c).get(0).vin.equals(V2),"startup route enumeration excludes historical/withdrawn VIN");
  expect(NativeStore.token(c).equals(T)&&NativeStore.uid(c).equals(U),"canonical account scalar access remains valid");
  // A repeated forged/stale V2 bridge sync cannot persist historical routes again.
  rejectedAfterSync(c,NativeStore.updateSessionV2(c,doc(V1,route(A,T,U,V1))),V1);
  expect(new JSONArray(prefs(c).getString("vehicle_routes","[]")).length()==0,"V2 admission discards historical route before persistence");
  NativeStore.Session v2=NativeStore.updateSessionV2(c,doc(V2,route(A,T,U,V1),route(A,T,U,V2)));
  expect(v2.vehicleReady()&&v2.vin.equals(V2),"V2 bridge accepts current VIN");expect(new JSONArray(prefs(c).getString("vehicle_routes","[]")).length()==1,"V2 bridge stores only current route");
  rejectedAfterSync(c,NativeStore.updateSession(c,T,U,V1,"synthetic-name"),V1);
  NativeStore.Session oldBridge=NativeStore.updateSession(c,T,U,V2,"synthetic-name");expect(oldBridge.vehicleReady()&&oldBridge.vin.equals(V2),"legacy bridge still accepts currently verified VIN");
  // Legacy prefs lack the routes array: the fallback must use the same canonical proof.
  raw(c,A,T,U,V1,false);rejected(c,V1);expect(NativeStore.vehicleSessions(c).isEmpty(),"legacy fallback cannot enumerate historical VIN");
  raw(c,A,T,U,V2,false);expect(NativeStore.snapshot(c).vehicleReady()&&NativeStore.vehicleSession(c,V2)!=null,"legacy fallback retains verified current route");
  // Same VIN under another principal needs that principal's current proof, not A's or history.
  CouiAccountRetention.canonical(B,TB,UB);CouiAccountRetention.history.computeIfAbsent(B,k->new HashSet<>()).add(V2);
  raw(c,B,TB,UB,V2,true);rejected(c,V2);
  CouiAccountRetention.canonical(B,TB,UB,V2);expect(NativeStore.vehicleSession(c,V2)!=null&&NativeStore.vehicleSession(c,V2).vehicleAccountId.equals(B),"independently verified second principal may own same VIN");
  raw(c,B,T,UB,V2,true);rejected(c,V2);
  raw(c,B,TB,U,V2,true);rejected(c,V2);
  // Credential replacement without a matching new proof must fail closed.
  raw(c,A,T,U,V2,true);CouiAccountRetention.accounts.put(A,new String[]{T,U});CouiAccountRetention.proofCredentials.put(A,new String[]{"synthetic-replaced-token",U});rejected(c,V2);
  CouiAccountRetention.canonical(A,T,U,V2);CouiAccountRetention.removing.add(A);rejected(c,V2);CouiAccountRetention.removing.remove(A);
  // Canonical removal precedes synchronous revocation of every native credential projection.
  raw(c,A,T,U,V2,true);NativeStore.Session beforeRemoval=NativeStore.snapshot(c);
  android.content.SharedPreferences removalPrefs=c.getSharedPreferences("webnext_native",0);
  long oldEpoch=removalPrefs.getLong("account_epoch",1),oldVehicleEpoch=removalPrefs.getLong("vehicle_epoch",1);
  CouiAccountRetention.accounts.remove(A);NativeStore.revokeRemovedAccount(c,A);
  expect(removalPrefs.getString("token","").isEmpty()&&removalPrefs.getString("uid","").isEmpty(),"revocation physically erases current credentials");
  expect(removalPrefs.getString("vehicle_token","").isEmpty()&&removalPrefs.getString("vehicle_uid","").isEmpty()&&removalPrefs.getString("vehicle_account_id","").isEmpty(),"revocation physically erases vehicle credentials");
  expect(removalPrefs.getString("vin","").isEmpty()&&removalPrefs.getString("name","").isEmpty(),"revocation erases current vehicle metadata");
  expect(new JSONArray(removalPrefs.getString("vehicle_routes","[]")).length()==0,"revocation removes account-owned native route credentials");
  expect(removalPrefs.getLong("account_epoch",1)>oldEpoch&&removalPrefs.getLong("vehicle_epoch",1)>oldVehicleEpoch,"revocation advances both native epochs");
  expect(NativeStore.receiptSnapshot()==null,"revocation invalidates fast receipt snapshot before next read");
  rejected(c,V2);expect(!NativeStore.sameAccount(c,beforeRemoval),"revocation rejects captured account identity");
  // No canonical record is not permission to revive a legacy native projection.
  raw(c,A,T,U,V2,true);CouiAccountRetention.accounts.clear();rejected(c,V2);expect(NativeStore.token(c).isEmpty()&&NativeStore.uid(c).isEmpty(),"legacy scalar credentials cannot bypass canonical removal");
  // Java's known hash collision must no longer alias the two VIN snapshots.
  expect("Aa".hashCode()=="BB".hashCode(),"synthetic old-key collision established");
  CouiAccountRetention.canonical(A,T,U,"Aa","BB");
  NativeStore.Session hashOwner=NativeStore.updateSessionV2(c,doc("Aa",route(A,T,U,"Aa"),route(A,T,U,"BB")));
  NativeStore.Status one=new NativeStore.Status();one.soc=31;NativeStore.saveStatusFor(c,hashOwner,"Aa",one);
  NativeStore.Status two=new NativeStore.Status();two.soc=72;NativeStore.saveStatusFor(c,hashOwner,"BB",two);
  expect(NativeStore.statusFor(c,"Aa").soc==31&&NativeStore.statusFor(c,"BB").soc==72,"colliding integer VIN hashes retain separate snapshots");
  String keyA=CouiAccountRetention.INSTANCE.scopeKey(A,U,"Aa");
  SharedPreferences stable=NativeStore.scopeSp(c,keyA);
  expect(!stable.contains("status_owner_token")&&!stable.contains("status_owner_uid"),"new snapshot contains no raw credential copies");
  CouiAccountRetention.canonical(B,TB,UB,"Aa");raw(c,B,TB,UB,"Aa",true);
  expect(NativeStore.statusFor(c,"Aa")==null,"different owner same VIN cannot see A snapshot");
  NativeStore.Status other=new NativeStore.Status();other.soc=48;NativeStore.saveStatusFor(c,NativeStore.snapshot(c),"Aa",other);
  expect(NativeStore.statusFor(c,"Aa").soc==48&&NativeStore.scopeSp(c,keyA).getInt("soc",-1)==31,"same VIN owners keep independent persistent snapshots");
  NativeStore.Session authOwner=NativeStore.snapshot(c);expect(NativeStore.setVehicleAuthFailed(c,authOwner,true)&&NativeStore.vehicleAuthFailed(c,authOwner),"vehicle auth state remains bound to current credential digest");
  SharedPreferences authPrefs=NativeStore.scopeSp(c,CouiAccountRetention.INSTANCE.scopeKey(B,UB,"Aa"));
  expect(!authPrefs.contains("vehicle_auth_token")&&!authPrefs.contains("vehicle_auth_uid")&&authPrefs.contains("vehicle_auth_credential"),"auth snapshot stores proof without raw credential copy");
  // Startup sweeps all old snapshot files, including targets never selected again.
  java.io.File oldDir=new java.io.File(c.getApplicationInfo().dataDir,"shared_prefs");oldDir.mkdirs();
  java.io.File old=new java.io.File(oldDir,"vin_-123.xml");old.createNewFile();
  SharedPreferences legacy=c.getSharedPreferences("vin_-123",0);legacy.edit().putString("status_owner_token","synthetic-secret").putString("status_owner_uid","synthetic-old-uid").putString("vehicle_auth_token","synthetic-old-auth").putString("vehicle_auth_uid","synthetic-old-auth-uid").putInt("soc",52).commit();
  prefs(c).edit().putString("token",T).commit();NativeStore.cleanLegacySnapshots(c);
  expect(!legacy.contains("status_owner_token")&&!legacy.contains("status_owner_uid")&&!legacy.contains("vehicle_auth_token")&&!legacy.contains("vehicle_auth_uid")&&legacy.getInt("soc",-1)==52,"startup sweep removes credentials and preserves other legacy fields");
  expect(prefs(c).getString("token","").equals(T),"snapshot cleanup excludes canonical/native active credential store");
  System.out.println("PASS native vehicle canonical authority: "+checks+" assertions; complete production NativeStore; synthetic Android/canonical-authority boundaries");
 }
 static void rejectedAfterSync(Context c,NativeStore.Session s,String vin){expect(!s.vehicleReady()&&s.vin.isEmpty(),"bridge admission rejects withdrawn VIN");rejected(c,vin);}
}
`);
 sources.push(path.join(src,'NativeStore.java'));
 run('javac',['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',gson,'-d',classes,...sources]);
 run('java',['-Dfile.encoding=UTF-8','-Dtest.snapshot.root='+temp,'-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.NativeVehicleAuthorityContract']);
 console.log('PASS helper CURRENT proof.vins and startup consumer source boundaries (static checks; production helper separately exercised by account retention contract)');
} finally {rmSync(temp,{recursive:true,force:true});}
