// 执行生产 Kotlin helper 与实际 BaseWidget 分支；仅使用缓存 JDK/依赖，不运行 Gradle。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const fixture = JSON.parse(readFileSync(path.join(root,'test/fixtures/coui-range-parity-legacy.json'),'utf8'));
assert.equal(fixture.sourceSnapshot,'eb693559f521dd4966bbc27f030d5385638e6584','固定旧版 fixture 来源');
const fixtures = fixture.cases;
assert.equal(fixtures.length,239,'旧版对照场景完整性');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
 const directory=path.join(cache,group,artifact);
 for(const candidate of version?[version]:readdirSync(directory).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(directory,candidate))) {
   const file=path.join(directory,candidate,hash,artifact+'-'+candidate+'.jar'); if(existsSync(file)) return file;
  }
 throw Error('Missing cached jar: '+artifact);
}
const javaHome=process.env.JAVA_HOME;
const java=javaHome?path.join(javaHome,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const javac=javaHome?path.join(javaHome,'bin',process.platform==='win32'?'javac.exe':'javac'):'javac';
const jdkProbe=spawnSync(javac,['-version'],{encoding:'utf8'});
assert.ok(!jdkProbe.error && jdkProbe.status===0,'需要本机 JDK：请设置 JAVA_HOME 或将 javac 加入 PATH；无需旧仓库。');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const gson=jar('com.google.code.gson','gson');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),
 jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-range-contract-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
const sources=[];
function put(file,text){const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);sources.push(full);return full;}
for(const [file,text] of Object.entries(jsonStubs)) put(file,text);
put('android/content/Context.java','package android.content; public class Context { public String getString(int id){return id==1?"耗尽":"保底";} }');
const widget=readFileSync(path.join(source,'BaseWidget.java'),'utf8');
const widgetStats=readFileSync(path.join(source,'WidgetStats.java'),'utf8');
assert.match(widgetStats,/SOH = add\(\"soh\", R\.string\.widget_battery_soh_label, true\)/,'BMS SOH 指标必须从小组件配置中退役');
assert.doesNotMatch(widget,/if \(f == WidgetStats\.SOH\)/,'小组件不得直接渲染未分类 BMS SOH');
const start=widget.indexOf('        if (f == WidgetStats.REMAINING) {');
// 只切「剩余里程」一个分支：后续新增字段不得把整条 statCell 链带进桩里，否则桩要为无关分支
// 铺一堆假字段，编译错误会掩盖真正要守的显示优先级。
const end=widget.indexOf('        if (f == WidgetStats.',start+10);
assert.ok(start>0&&end>start,'实际小组件剩余分支');
const remainingBranch=widget.slice(start,end);
assert.ok(remainingBranch.includes('s.remaining')&&remainingBranch.includes('s.rangeMile'),
 '剩余里程仍是「canonical 剩余续航 → 仪表续航」的合并分支');
put('io/github/lswlc33/zeehowebnext/WidgetRemainingContract.java',
 'package io.github.lswlc33.zeehowebnext; import android.content.Context; public class WidgetRemainingContract {'+
 'public static int checks; static class WidgetStats { static final int REMAINING=1; } '+
 'static class Status {boolean hasData;int rangeMile=-1;double remaining=Double.NaN;} '+
 'static class StatCell {String value,unit;StatCell(String t,String v,String u){value=v;unit=u;}}'+
 // 格式化只做透传桩：本契约校验「选中哪个数值/单位」，数字格式由各自实现另行负责。
 'static String trim1(double v){return String.valueOf(v);} static String km(int m){return String.valueOf(m);}'+
 'static StatCell render(int f,Status s,boolean hasData){Context c=new Context();'+remainingBranch+'throw new AssertionError();}'+
 'static void check(boolean hasData,double remaining,int rangeMile,String expected,String unit){Status s=new Status();s.hasData=hasData;s.remaining=remaining;s.rangeMile=rangeMile;StatCell r=render(1,s,hasData);checks++;if(!r.value.equals(expected)||!r.unit.equals(unit))throw new AssertionError("widget "+r.value+" "+r.unit+" expected "+expected+" "+unit);}'+
 'public static void run(){'+
 'check(true,55,12000,"55.0","km");'+            // canonical 剩余续航优先于仪表续航
 'check(true,0,12000,"0.0","km");'+              // 显式 0 保留，不回退仪表
 'check(true,Double.NaN,12000,"12000","km");'+   // canonical 缺失时回退仪表续航
 'check(true,Double.NaN,0,"0","km");'+           // 仪表 0 米是有效值
 'check(true,Double.NaN,-1,"—","");'+            // canonical 与仪表都缺失
 'check(true,-5,-1,"—","");'+                    // 非法负值不显示
 'check(false,55,12000,"—","");'+                // 无车辆数据时一律横杠
 '}}');
const boundaries=put('RangeBoundaries.kt', String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
internal object PanelStore {
 val values = mutableMapOf<String,String>()
 var version = 0L
 var beforeCommit: (() -> Unit)? = null
 fun revision() = version
 fun commit(c:Context, text:String):Boolean {
  beforeCommit?.let { beforeCommit = null; it() }
  val puts = JSONObject(text).optJSONObject("puts")!!
  for (key in puts.keys()) values[key] = puts.optString(key)
  version++
  return true
 }
 fun get(c: Context, key: String) = values[key]
 fun commitConditional(c: Context, text: String, revision: Long): Boolean {
  beforeCommit?.let { beforeCommit = null; it() }
  if (revision != version) return false
  val change = JSONObject(text)
  val expected = change.optJSONObject("expected")!!
  for (key in expected.keys()) {
   val before = if (expected.isNull(key)) null else expected.optString(key)
   if (values[key] != before) return false
  }
  val puts = change.optJSONObject("puts")!!
  for (key in puts.keys()) values[key] = puts.optString(key)
  version++
  return true
 }
}
internal object NativeStore {
 data class Session(val accountId:String, val token:String, val uid:String, val vin:String,
  val vehicleAccountId:String, val vehicleToken:String, val vehicleUid:String) {fun vehicleReady() = vin.isNotBlank() && vehicleAccountId.isNotBlank() && vehicleToken.isNotBlank()}
 var active: Session? = null
 var stored: Status? = null
 var vehicleStored: Status? = null
 var projection: Status? = null
 var beforeSourceUpdate: (() -> Unit)? = null
 fun snapshot(c:Context)=checkNotNull(active)
 fun sameVehicle(c:Context,s:Session)=s==active
 fun withVehicle(c:Context,s:Session,write:Runnable):Boolean {if(!sameVehicle(c,s))return false;write.run();return true}
 data class Status(val vin:String="",val updatedAt:Long=0,val batteryAt:Long=0,var remaining:Double=Double.NaN,
  val homeRangeInputs:String="",val batteryRangeInputs:String="",
  var soc:Int=-1,var totalMile:Int=-1,var rangeMile:Int=-1,var chargeKnown:Boolean=false,var charge:Int=0) {fun apply(j:JSONObject){remaining=j.optDouble("remaining",Double.NaN)}}
 fun status(c:Context)=projection?:stored
 fun localStatus(c:Context)=stored
 fun statusFor(c:Context,vin:String)=projection?:vehicleStored
 fun updateStatusFor(c:Context,s:Session,vin:String,update:java.util.function.UnaryOperator<Status?>){beforeSourceUpdate?.let{beforeSourceUpdate=null;it()};update.apply(vehicleStored)?.let{vehicleStored=it}}
 fun saveStatus(c:Context,s:Session,status:Status){stored=status}
 fun saveStatusFor(c:Context,s:Session,vin:String,status:Status){vehicleStored=status}
}
internal object CouiAccountRetention {
 fun vehicleKey(c:Context,vin:String):String? {val s=NativeStore.snapshot(c);return if(s.vin!=vin)null else "scope:"+java.security.MessageDigest.getInstance("SHA-256").digest((s.vehicleAccountId+"|"+s.vehicleUid+"|"+vin).toByteArray()).joinToString(""){"%02x".format(it)}}
}
internal object WidgetProviders {fun updateAll(c:Context){}}
// 原生显示通知为 Android 边界；此处仅补齐生产规格读写片段的依赖。
internal object ShellBridge {fun refreshNativeBatteryDisplay(c:Context){}}
internal data class ChargeSession(val id:String, val ended:Boolean,val rangeCycle:CouiRangeCycle?)
internal data class ChargeLedger(val sessions:List<ChargeSession> = emptyList()) {val current get()=sessions.firstOrNull{!it.ended}}
internal fun readChargeLedger(c:Context,s:NativeStore.Session)=ChargeLedger()
internal fun historyNumber(value:Any?)=CouiRangeStore.number(value)
`);
// 直接执行生产规格读写片段；WebView/Compose 的计算与界面另有现成契约。
const batteryStore=readFileSync(path.join(source,'CouiBatteryStore.kt'),'utf8');
const preferencesStart=batteryStore.indexOf('    private fun objectValue(');
const preferencesEnd=batteryStore.indexOf('    suspend fun load(',preferencesStart);
assert.ok(preferencesStart>0 && preferencesEnd>preferencesStart,'生产电池规格读写边界');
const batteryPreferences=put('BatteryPreferences.kt','package io.github.lswlc33.zeehowebnext\nimport android.content.Context\nimport org.json.JSONArray\nimport org.json.JSONObject\ninternal object CouiBatteryStore {\n'+batteryStore.slice(preferencesStart,preferencesEnd)+'\n}');
const jsonFile=path.join(temp,'fixtures.json');writeFileSync(jsonFile,JSON.stringify(fixtures));
const commands=[
 {command:javac,args:['-encoding','UTF-8','-cp',gson,'-d',classes,...sources.filter(x=>x.endsWith('.java'))]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
  '-no-stdlib','-no-reflect','-classpath',[classes,gson,std,annotations].join(path.delimiter),'-d',classes,
  path.join(source,'CouiModels.kt'),path.join(source,'CouiRangePolicy.kt'),path.join(source,'CouiRangeStore.kt'),batteryPreferences,boundaries,path.join(root,'test/CouiRangeParityContract.kt')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,gson,std].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiRangeParityContractKt',jsonFile]},
];
if(process.argv[2]==='--prepare'){
 assert.ok(process.argv[3],'Provide command manifest path');writeFileSync(process.argv[3],JSON.stringify(commands,null,2));console.log('Prepared offline commands:',process.argv[3]);
}else{
 try {for(const {command,args} of commands){const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);assert.equal(result.status,0,'Range contract failed');}}
 finally {rmSync(temp,{recursive:true,force:true});}
}
