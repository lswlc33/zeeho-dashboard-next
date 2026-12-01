// Executes the production GPS subscription with synthetic Android and Compose boundaries.
import assert from 'node:assert/strict';
import {existsSync,readdirSync,mkdtempSync,mkdirSync,rmSync,writeFileSync,readFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import boundaries from './coui-nearby-auto-boundaries.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const dir=path.join(cache,group,artifact);
 for(const v of version?[version]:readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(dir,v))) {const file=path.join(dir,v,hash,artifact+'-'+v+'.jar');if(existsSync(file))return file;}
 throw Error('Missing cached dependency: '+artifact);
}
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20'),annotations=jar('org.jetbrains','annotations'),coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const temp=mkdtempSync(path.join(tmpdir(),'coui-gauge-gps-')),classes=path.join(temp,'classes');mkdirSync(classes);
const put=(name,text)=>{const p=path.join(temp,name);writeFileSync(p,text);return p;};
const fixtures=[put('ComposeBoundary.kt',boundaries['ComposeBoundary.kt']),
 put('Os.kt',`package android.os
class Bundle
class Looper {companion object {fun getMainLooper()=Looper()}}`),
 put('Context.kt',`package android.content
class Context {val applicationContext get()=this; @Suppress("UNCHECKED_CAST") fun <T> getSystemService(c:Class<T>):T=android.location.LocationManager.instance as T}`),
 put('LocalContext.kt',`package androidx.compose.ui.platform
object LocalContext {val current=android.content.Context()}`),
 put('Location.kt',
 `package android.location
import android.os.*
class Location(val provider:String,val speed:Float=12.5f,val elapsedRealtimeNanos:Long=100000000000L,val speedPresent:Boolean=true){fun hasSpeed()=speedPresent}
interface LocationListener {fun onLocationChanged(location:Location);fun onProviderDisabled(provider:String);fun onProviderEnabled(provider:String);fun onStatusChanged(provider:String?,status:Int,extras:Bundle?)}
class LocationManager {companion object {const val GPS_PROVIDER="gps";val instance=LocationManager()};val listeners=mutableListOf<LocationListener>();var requests=0;var removals=0;var denied=false;var unavailable=false;fun requestLocationUpdates(p:String,t:Long,d:Float,l:LocationListener,looper:Looper){requests++;if(denied)throw SecurityException();if(unavailable)throw IllegalArgumentException();check(p==GPS_PROVIDER&&t==1000L&&d==0f);listeners+=l};fun removeUpdates(l:LocationListener){removals++;listeners-=l}}`),
];
function run(args) {const r=spawnSync(java,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});if(r.error)throw r.error;if(r.stdout)process.stdout.write(r.stdout);if(r.status!==0&&r.stderr)process.stderr.write(r.stderr);assert.equal(r.status,0,'GPS contract failed');}
try {
 run(['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,...fixtures,
  path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiGaugeGps.kt'),path.join(root,'test/CouiGaugeGpsContract.kt')]);
 run(['-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiGaugeGpsContractKt']);
 const ui=readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiGaugePage.kt'),'utf8');
 assert.ok(ui.includes('getBoolean("zeeho.gauge.gps-speed.v1", false)')&&ui.includes('putBoolean("zeeho.gauge.gps-speed.v1", enabled).apply()'),'GPS opt-in defaults off and persists');
 assert.ok(ui.indexOf('item(key = "gps_speed_settings")')>ui.indexOf('item(key = "evidence")'),'GPS option follows final gauge section');
 assert.ok(ui.includes('gpsEnabled && fineLocation && gpsAvailable && linked')&&ui.includes('CouiGaugePolicy.linked(projection) && resumed'),'Sampling requires opt-in, precise permission, provider, connection and foreground');
 assert.ok(ui.includes('minimumFractionDigits = 1; maximumFractionDigits = 1'),'GPS always displays one decimal');
 console.log('GPS preference, foreground gate, bottom placement and decimal contracts PASS');
} finally {assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});}
