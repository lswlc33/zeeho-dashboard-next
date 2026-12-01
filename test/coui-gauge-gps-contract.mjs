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
 const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
 const ui=readFileSync(path.join(source,'CouiGaugePage.kt'),'utf8');
 const settings=readFileSync(path.join(source,'CouiGaugeSettingsPage.kt'),'utf8');
 const code=text=>text.replace(/("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')|\/\/[^\r\n]*|\/\*[\s\S]*?\*\//g,(match,literal)=>literal??'');
 function assertGpsPreferences(text) {
  const settings=code(text);
  assert.match(settings,/context\.getSharedPreferences\(CouiGaugePowerPolicy\.PREFERENCES_NAME, Context\.MODE_PRIVATE\)/,'GPS settings use the canonical gauge store');
  assert.match(settings,/useGpsAbove45 = preferences\.getBoolean\(CouiGaugePowerPolicy\.KEY_GPS_ABOVE_45, false\)/,'GPS opt-in defaults off');
  assert.match(settings,/migrateLegacyGaugeGpsPreferences\(store, context\.getSharedPreferences\("coui_ui", Context\.MODE_PRIVATE\)\)/,'Observable settings invoke migration with the legacy store');
  const migration=/internal fun migrateLegacyGaugeGpsPreferences\([^)]*\)\s*\{[\s\S]*?\n\}/.exec(settings)?.[0];
  assert.ok(migration,'The production migration helper is present');
  assert.ok(migration.includes('val legacyKey = "zeeho.gauge.gps-speed.v1"'),'Migration recognizes the previous opt-in key');
  assert.ok(migration.includes('val migratedKey = "gps_speed_v1_migrated"'),'Migration marker is stable across launches');
  assert.match(migration,/if \(store\.getBoolean\(migratedKey, false\)\) return/,'Migration returns after the persisted marker');
  assert.doesNotMatch(migration,/store\.contains\(CouiGaugePowerPolicy\.KEY_GPS_ABOVE_45\)/,'Legacy choice is restored once even when the canonical key already exists');
  assert.match(migration,/if \(legacy\.contains\(legacyKey\)\)/,'Migration distinguishes an absent legacy value from explicit false');
  assert.match(migration,/\.putBoolean\(CouiGaugePowerPolicy\.KEY_GPS_ABOVE_45, legacy\.getBoolean\(legacyKey, false\)\)/,'Migration copies either legacy Boolean value');
  assert.ok(migration.includes('.putBoolean(migratedKey, true).apply()'),'Migration persists its completion marker');
  assert.match(settings,/checked = preferences\.useGpsAbove45/,'Restored settings observe the same GPS preference as the gauge');
  assert.match(settings,/store\.edit\(\)\.putBoolean\(CouiGaugePowerPolicy\.KEY_GPS_ABOVE_45, checked\)\.apply\(\)/,'Subsequent settings changes persist to the canonical key');
  return migration;
 }
 const migration=assertGpsPreferences(settings);
 const preferenceMutations=[
  ['missing legacy store','getSharedPreferences("coui_ui",','getSharedPreferences("retired_ui",'],
  ['orphaned migration helper','migrateLegacyGaugeGpsPreferences(store, context','retiredMigration(store, context'],
  ['canonical key blocks legacy restoration','legacy.contains(legacyKey)','!store.contains(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45) && legacy.contains(legacyKey)'],
  ['explicit legacy false lost','legacy.getBoolean(legacyKey, false)','true'],
  ['missing migration marker','.putBoolean(migratedKey, true)','.putBoolean(migratedKey, false)'],
 ];
 for(const [label,before,after] of preferenceMutations) {
  const changed=settings.replace(before,after);
  assert.ok(changed!==settings,'Migration mutation must apply: '+label);
  assert.throws(()=>assertGpsPreferences(changed),assert.AssertionError,'GPS migration regression must fail: '+label);
 }
 const gate=/val gpsActive = ([\s\S]*?)(?=\n\s*(?:val|var|fun|DisposableEffect)\b)/.exec(code(ui))?.[1]||'';
 for(const condition of ['preferences.useGpsAbove45','fineLocation','gpsAvailable','linked','!settingsOpen','vehicleSpeed != null']) assert.ok(gate.includes(condition),'GPS sampling requires '+condition);
 assert.match(gate,/vehicleSpeed\s*>=\s*45(?:\.0)?(?![\d.])/,'GPS policy preserves the inclusive 45 km/h boundary');
 assert.ok(ui.includes('CouiGaugePolicy.linked(projection) && resumed'),'GPS requires a foreground connected vehicle');
 assert.ok(ui.includes('rememberCouiGaugeGps(gpsActive, identity)'),'Gauge invokes its identity-bound GPS subscription');
 assert.match(ui,/CouiGaugePolicy\.gpsSpeed\(gpsActive, vehicleSpeed, gpsSample\?\.metersPerSecond,\s*gpsSample\?\.elapsedMs \?: 0L, SystemClock\.elapsedRealtime\(\)\)/,'GPS freshness uses monotonic elapsed time');
 assert.ok(ui.includes('minimumFractionDigits = 1; maximumFractionDigits = 1'),'GPS displays exactly one decimal');
 assert.match(ui,/val speedText = gpsSpeed\?\.let \{ gpsFormat\.format\(it\) \} \?: number\(vehicleSpeed\)/,'Dial falls back to vehicle speed when GPS is unavailable');
 assert.ok(ui.includes('GaugeSpeedDial(speedText, speed)')&&ui.includes('R.string.cg_gps_badge'),'Selected speed reaches the arc dial and retains the GPS badge');

 // Compile the actual helper extracted above; only SharedPreferences storage is synthetic.
 const preferenceFixture=put('SharedPreferences.kt',`package android.content
interface SharedPreferences {
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor
    interface Editor {
        fun putBoolean(key: String, value: Boolean): Editor
        fun apply()
    }
}
`);
 const migrationFixture=put('GaugeGpsPreferencesContract.kt',`package io.github.lswlc33.zeehowebnext
import android.content.SharedPreferences
${migration}
private class Preferences(initial: Map<String, Boolean> = emptyMap()) : SharedPreferences {
    val values = initial.toMutableMap()
    val commits = mutableListOf<Map<String, Boolean>>()
    override fun getBoolean(key: String, defValue: Boolean) = values[key] ?: defValue
    override fun contains(key: String) = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = mutableMapOf<String, Boolean>()
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending[key] = value; return this }
        override fun apply() { values.putAll(pending); commits += pending.toMap() }
    }
}
fun main() {
    var checks = 0
    fun verify(condition: Boolean, label: String) { checks++; check(condition) { label } }
    val key = CouiGaugePowerPolicy.KEY_GPS_ABOVE_45
    val legacyKey = "zeeho.gauge.gps-speed.v1"
    val marker = "gps_speed_v1_migrated"
    for (old in listOf(false, true)) for (canonical in listOf<Boolean?>(null, false, true)) {
        val store = Preferences(if (canonical == null) emptyMap() else mapOf(key to canonical))
        val legacy = Preferences(mapOf(legacyKey to old))
        migrateLegacyGaugeGpsPreferences(store, legacy)
        verify(store.getBoolean(key, !old) == old, "Legacy true/false overrides any prior canonical value on first migration")
        verify(store.getBoolean(marker, false), "First migration marks completion")
        verify(store.commits.single() == mapOf(key to old, marker to true), "Value and marker share one applied Editor")
        verify(legacy.commits.isEmpty(), "Legacy preference is read-only")
        store.edit().putBoolean(key, !old).apply()
        val applied = store.commits.size
        migrateLegacyGaugeGpsPreferences(store, legacy)
        verify(store.getBoolean(key, old) == !old, "Canonical user change survives reopening with the stale legacy value")
        verify(store.commits.size == applied, "Completed migration performs no further writes")
    }
    for (canonical in listOf<Boolean?>(null, false, true)) {
        val store = Preferences(if (canonical == null) emptyMap() else mapOf(key to canonical))
        val legacy = Preferences()
        migrateLegacyGaugeGpsPreferences(store, legacy)
        verify(store.contains(key) == (canonical != null), "No legacy leaves canonical presence unchanged")
        verify(store.getBoolean(key, false) == (canonical ?: false), "No legacy preserves canonical value or the off default")
        verify(store.commits.single() == mapOf(marker to true), "No legacy still persists the one-time marker")
        legacy.edit().putBoolean(legacyKey, !(canonical ?: false)).apply()
        val applied = store.commits.size
        migrateLegacyGaugeGpsPreferences(store, legacy)
        verify(store.getBoolean(key, false) == (canonical ?: false), "A legacy value appearing after migration is ignored")
        verify(store.commits.size == applied, "No-legacy migration also remains idempotent")
    }
    for (canonical in listOf(false, true)) {
        val store = Preferences(mapOf(key to canonical, marker to true))
        migrateLegacyGaugeGpsPreferences(store, Preferences(mapOf(legacyKey to !canonical)))
        verify(store.getBoolean(key, !canonical) == canonical, "Persisted marker survives a new preference instance")
        verify(store.commits.isEmpty(), "An already migrated store is not written")
    }
    println("CouiGaugeGpsPreferencesContract PASS: " + checks + " production helper migration checks (synthetic SharedPreferences)")
}
`);
 run(['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,preferenceFixture,migrationFixture,path.join(source,'CouiGaugePowerPolicy.kt')]);
 run(['-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.GaugeGpsPreferencesContractKt']);
 console.log('GPS migration, foreground/threshold gate, monotonic freshness and decimal contracts PASS; '+preferenceMutations.length+' preference regressions rejected');
} finally {assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});}
