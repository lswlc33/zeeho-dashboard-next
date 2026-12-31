import {readFileSync} from "node:fs";
import assert from "node:assert/strict";
import vm from "node:vm";
import {compileKotlinOffline} from "./coui-offline-kotlin-runner.mjs";
import json from "./CouiMigrationJsonStubs.mjs";
const root="app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/";
// Compile production members by stable declaration boundaries, never by line number.
const between=(name,start,end)=>{const s=readFileSync(root+name,"utf8"),a=s.indexOf(start),b=s.indexOf(end,a+start.length);assert(a>=0&&b>a,name+": missing source seam "+start);return s.slice(a,b).trim()};
const lines=(name,a,b)=>{
 const seam={
 "NativeStore.java:566":['if (j.has("fullMin")','if (j.has("msgTitle")'],
 "ApiClient.java:840":['static int chargedMinutes(', '/** 广场可能'],
 "Notify.java:1584":['private static String timeText(', 'private static Notification.Builder base('],
 "Poller.java:343":['String eta = ApiClient.text(', '        }\n        CouiRangeStore.attachStatusInputs'],
 "Poller.java:350":['int fullMin = ApiClient.fullMinutes(', 'double v = voltageOf('],
 "BatteryHistory.java:267":['int chargedMin = j.optInt(', '// ⚠️ 2026-11-02'],
 "ChargeLog.java:699":['private static JSONObject slice(', 'private static String failure('],
 "CouiChargeCards.kt:56":['internal data class ChargeSession(', '/** 本机充电账本'],
 "CouiChargeCards.kt:111":['private fun chargeSessionOf(', '/** 卡头时间'],
 "CouiChargeCards.kt:517":['internal fun chargeChargedMinutes(', '/**\n * 充电功率'],
 "CouiHistoryPage.kt:777":['internal fun historyNumber(', '/** 本机/轨迹时间'],
 "CouiHomePage.kt:1282":['internal fun homeText(', 'private fun homeTruthy('],
 "CouiHomePage.kt:1547":['internal fun homeDuration(', '/**\n * 顶栏'],
 }[name+":"+a];
 if(seam)return between(name,...seam);
 if(name==="ApiClient.java"&&a===64)return readFileSync(root+name,"utf8").split("\n").find(l=>l.includes("Pattern CHARGED"));
 if(name==="ChargeLog.java"&&a===53)return readFileSync(root+name,"utf8").split("\n").find(l=>l.includes("int MAX_POINTS ="));
 if(name==="CouiHistoryPage.kt"&&a===471)return readFileSync(root+name,"utf8").split("\n").find(l=>l.includes("val totalMin = all.sumOf"));
 throw Error("Missing seam: "+name+":"+a);
};
const java=`import org.json.*; import java.text.*; import java.util.*; import java.util.regex.*;
class Context { public String getString(int id,Object... a){return String.format(id==1?"预计 %s 充满":"已充 %s",a);} }
class R { static class string {static final int widget_eta=1,widget_charged=2;} }
class NativeStore { public static class Status { public int fullMin=-1,chargedMin=-1;public String eta="",charged=""; public long updatedAt=0,fullMinAt=0; public boolean chargeKnown=true; public int charge=1; public void apply(JSONObject j){long at=j.optLong("vehicleAt",0);${lines("NativeStore.java",566,569)}}}}
class ApiClient {${lines("ApiClient.java",64,64)} static String text(JSONObject j,String k){return j==null?"":j.optString(k,"");}
${lines("ApiClient.java",840,856)}
}
public class DurationJava {
private static final int MAX_POINTS = 600;
${lines("Notify.java",1584,1602)}
${between("BaseWidget.java","private static String time(Context", "/** 1×1/2×2")}
public static String widgetTime(NativeStore.Status s,long now){return time(new Context(),s,now);}
public static String notification(NativeStore.Status s){return timeText(null,s);}
public static JSONObject packet(JSONObject h,JSONObject b){long vehicleAt=1795608000000L,batteryAt=1795608000000L;JSONObject j=new JSONObject(); if(h!=null){${lines("Poller.java",343,347)}} ${lines("Poller.java",350,352)}return j;}
public static int acceptedCf(JSONObject j,NativeStore.Status s){${lines("BatteryHistory.java",267,268)}
 return chargedMin;}
${lines("ChargeLog.java",699,723)}
public static JSONObject sliceForAudit(java.util.List<JSONObject> p,long from,long to)throws Exception{return slice(p,from,to);}
}`;
const kotlin=`import org.json.*
import kotlin.math.max
import kotlin.math.abs
${lines("CouiChargeCards.kt",56,68)}
class CouiRangeCycle
fun couiRangeCycle(row:JSONObject,points:List<JSONObject>,truncated:Boolean):CouiRangeCycle?=null
${lines("CouiChargeCards.kt",111,188)}
${lines("CouiChargeCards.kt",517,524)}
${lines("CouiHistoryPage.kt",777,782)}
${between("CouiHistoryPage.kt","private fun hydratedSessions(","private fun tripKey(")}
${between("CouiHistoryPage.kt","private fun historyText(","private fun historyMonthRows(")}
${lines("CouiHomePage.kt",1282,1284)}
object HomeR{object string{const val chf_duration_minutes=1;const val chf_duration_hours=2;const val chf_duration_hours_minutes=3}}
fun stringResource(id:Int,vararg a:Any):String=when(id){1->"%d 分钟".format(*a);2->"%d 小时".format(*a);else->"%d 小时 %d 分钟".format(*a)}
${lines("CouiHomePage.kt",1547,1554).replaceAll("R.string.","HomeR.string.")}
fun point(t:Long,soc:Int,gap:Boolean=false)=JSONObject().put("t",t).put("soc",soc).put("gap",gap)
fun report(name:String,current:Any?,expected:Any?) {println(JSONObject().put("case",name).put("current",current?:JSONObject.NULL).put("expected",expected?:JSONObject.NULL))}
fun main(){
 java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
 val now=1795608000000L; val m=60000L
 val continuous=listOf(point(now-10*m,60),point(now-5*m,65),point(now,70))
 val baseline=chargeEta(continuous,now)!!;check(abs(baseline.etaMinutes!!-30.0)<0.0001);report("continuous_1pct_per_min",baseline.etaMinutes,30)
 val delayedEta=chargeEta(continuous,now+4*m)!!;report("local_eta_last_sample_4min_old",delayedEta.atMs,now+30*m)
 check(chargeEta(continuous.take(2),now)==null);report("fewer_than_three_samples",chargeEta(continuous.take(2),now),null)
 val gapped=listOf(point(now-40*m,20),point(now-30*m,30),point(now-10*m,60,true),point(now-5*m,60),point(now,60))
 val actualGap=chargeEta(gapped,now)!!; val postGap=chargeEta(gapped.takeLast(3),now)!!
 check(postGap.stalled);report("gap_then_10min_plateau",JSONObject().put("stalled",actualGap.stalled).put("etaMinutes",actualGap.etaMinutes?:JSONObject.NULL).put("samples",actualGap.samples),JSONObject().put("stalled",true).put("etaMinutes",JSONObject.NULL).put("samples",3))
 val future=chargeEta(listOf(point(now+60*m,70),point(now+65*m,75),point(now+70*m,80)),now);report("all_samples_60_to_70min_future",future?.toString(),null)
 val old=chargeEta(continuous.map{JSONObject(it.toString()).put("t",it.optLong("t")-6*m)},now);check(old==null);report("last_sample_6min_old",old,null)
 for(text in listOf("1h54min","46 min","1H 54 MIN","1h","已充1小时54分","","0min")){val native=chargeChargedMinutes(JSONObject().put("chargeTimeString",text));report("elapsed_"+text,JSONObject().put("apiMin",ApiClient.chargedMinutes(text)).put("cardMin",native?:JSONObject.NULL),"format contract probe")}
 for(h in listOf(JSONObject().put("fullChargeTime",114),JSONObject().put("fullChargeTimeSecond",6840),JSONObject().put("fullChargeTime",120).put("fullChargeTimeSecond",6840),JSONObject())) report("full_minutes_"+h,ApiClient.fullMinutes(h),"minute field first; seconds /60 fallback; missing -1")
 val many=JSONArray();repeat(101){i->many.put(JSONObject().put("id","synthetic-"+i).put("pts",JSONArray(continuous)))}
 val manyRoot=JSONObject().put("sessions",many).put("segments",many)
 report("old_record_after_100_new_sessions",hydratedSessions(manyRoot).size,101)
 val status=NativeStore.Status(); val first=DurationJava.packet(JSONObject().put("expectFullTimeDescribe","预计 18:00 充满").put("chargeTimeString","2h0min").put("fullChargeTime",30),null);status.apply(first)
 val second=DurationJava.packet(JSONObject().put("chargeState","1"),JSONObject());status.apply(second)
 report("fresh_missing_duration_after_previous_session",JSONObject().put("packet",second).put("notification",DurationJava.notification(status)).put("fullMin",status.fullMin).put("chargedMin",status.chargedMin),"no old session duration or ETA")
 val cf=DurationJava.acceptedCf(second,status);report("fresh_missing_cf_after_cached_120min",cf,-1)
 val row=JSONObject().put("id","synthetic").put("from",now-10*m).put("to",now+5*m).put("ended",true).put("pts",JSONArray(continuous));val session=chargeSessionOf(row)!!
 report("ledger_boundary_vs_sample_span",session.minutes,10)
 report("fractional_duration_display",homeDuration(114.9),"114 min, floor")
 report("full_soc",chargeEta(listOf(point(now-10*m,90),point(now-5*m,95),point(now,100)),now).toString(),"no remaining time; saturated")
 val rawCurve=DurationJava.sliceForAudit(continuous.map{it.put("state",1)},now-10*m,now).put("id","synthetic-finished").put("ended",true)
 val all=listOf(rawCurve)
 ${lines("CouiHistoryPage.kt",471,471)}
 report("charge_page_hydrated_total",JSONObject().put("rawCurve",rawCurve).put("totalMin",totalMin).put("ui",if(totalMin>0)homeDuration(totalMin)else "—"),JSONObject().put("totalMin",10).put("ui","10 分钟"))
 val delayed=NativeStore.Status();delayed.fullMin=30;delayed.updatedAt=System.currentTimeMillis()-10*m
 val anchorClock=java.text.SimpleDateFormat("HH:mm",java.util.Locale.CHINA).format(java.util.Date(delayed.updatedAt+30*m))
 report("notification_cached_fullmin_10min_later",DurationJava.notification(delayed),"预计 "+anchorClock+" 充满")
 report("widget_cached_fullmin_10min_later",DurationJava.widgetTime(delayed,System.currentTimeMillis()),"预计 "+anchorClock+" 充满")
 delayed.fullMinAt=delayed.updatedAt-5*m
 val sourceClock=java.text.SimpleDateFormat("HH:mm",java.util.Locale.CHINA).format(java.util.Date(delayed.fullMinAt+30*m))
 report("notification_source_clock",DurationJava.notification(delayed),"预计 "+sourceClock+" 充满")
 report("widget_source_clock",DurationJava.widgetTime(delayed,System.currentTimeMillis()),"预计 "+sourceClock+" 充满")
 val cached=NativeStore.Status();cached.chargedMin=120
 report("missing_cf_does_not_inherit_status",DurationJava.acceptedCf(JSONObject(),cached),-1)
 check(chargeEta(listOf(point(now-10*m,60),point(now-5*m,65),point(now+1,70)),now)==null)
 check(chargeEta(listOf(point(now-10*m,60),point(now-5*m,65),point(now,70).put("healthGap",true)),now)==null)
 check(chargeEta(listOf(point(now-10*m,60),point(now-5*m,65),point(now,1)),now)==null)
 check(chargeEta(listOf(point(now-10*m,60),point(now-5*m,-1),point(now,70)),now)==null)
}
`;
const compiled=compileKotlinOffline({sources:[],generated:{"DurationAudit.kt":kotlin},javaSources:{...json,"DurationJava.java":java},mainClass:"DurationAuditKt",prefix:"coui-charge-duration-audit-"});let output;try{output=compiled.run();console.log(output)}finally{compiled.dispose()}
const observations=output.trim().split("\n").map(s=>JSON.parse(s));
const observation=name=>{const o=observations.find(o=>o.case===name);assert(o,name);return o;};
for(const name of ["local_eta_last_sample_4min_old","old_record_after_100_new_sessions","notification_cached_fullmin_10min_later","widget_cached_fullmin_10min_later","notification_source_clock","widget_source_clock","fresh_missing_cf_after_cached_120min","missing_cf_does_not_inherit_status"]){const o=observation(name);assert.equal(o.current,o.expected,name);}
assert.deepEqual(observation("gap_then_10min_plateau").current,observation("gap_then_10min_plateau").expected);
assert.equal(observation("charge_page_hydrated_total").current.totalMin,10);
assert.equal(observation("fresh_missing_duration_after_previous_session").current.fullMin,-1);
assert.equal(observation("fresh_missing_duration_after_previous_session").current.chargedMin,-1);
assert.equal(observation("fresh_missing_duration_after_previous_session").current.notification,"");
assert.equal(observation("all_samples_60_to_70min_future").current,null);
assert.equal(observation("ledger_boundary_vs_sample_span").current,10);
const src=readFileSync(new URL("../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysisAlgorithms.kt",import.meta.url),"utf8");const algorithm=[...src.matchAll(/\bappend\(\s*"""([\s\S]*?)"""\s*\)/g)].map(m=>m[1].replaceAll("${'$'}","$")).join("");const sandbox={};sandbox.window=sandbox;sandbox.self=sandbox;vm.createContext(sandbox);vm.runInContext(algorithm,sandbox);
const now=1795608000000,min=60000;
const cf=observation("missing_cf_does_not_inherit_status").current;
const pts=[0,5,10].map((n,i)=>({t:now-(10-n)*min,soc:60+i*5,v:72,a:6,w:432,cf:cf<0?null:cf}));
assert.equal(sandbox.CHG.summarize(pts,now).durMin,10,"unknown accepted cf falls back to actual 10 minute sample span");
console.log("PASS production charge duration regressions and 101-session visibility (synthetic JVM/Kotlin boundaries)");