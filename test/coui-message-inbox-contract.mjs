// Offline production message controller/repository compilation; synthetic data only, no Gradle.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const text=readFileSync(path.join(source,'CouiCommonTopBar.kt'),'utf8');
const center=readFileSync(path.join(source,'CouiMessageCenterSheet.kt'),'utf8');
const channelSrc=readFileSync(path.join(source,'CouiMessageChannel.kt'),'utf8');
const home=readFileSync(path.join(source,'CouiHomePage.kt'),'utf8');
const reads=readFileSync(path.join(source,'CouiMessageRead.kt'),'utf8');
const inbox=readFileSync(path.join(source,'CouiMessageInbox.kt'),'utf8');
const sheet=center.slice(center.indexOf('internal fun CouiMessageCenterSheet('),center.indexOf('private fun ChatGapPanel('));
assert.match(sheet,/startAction = if \(active == null\) null else \{\{[\s\S]*?IconButton\([\s\S]*?contentDescription = label[\s\S]*?COUIIcons.Basic.Check/);
assert.match(sheet,/show = show && confirmReadAll/);
assert.match(sheet,/target.markAllRead\(\)/);
assert.doesNotMatch(sheet,/LocalCouiMarketInbox|market\?\.|CouiWallpaperRepliesSection/);
assert.match(sheet,/scrollState = scroll/);
assert.match(sheet,/snapshotFlow[\s\S]*?scroll.value >= scroll.maxValue[\s\S]*?active.loadMore\(\)/);
assert.match(sheet,/onDispose \{ session.close/);
assert.match(sheet,/ChipTabRow\(/);
assert.match(sheet,/CouiMessageChannel.ordered.map/);
assert.match(channelSrc,/VEHICLE\(3, R.string.cmc_channel_vehicle\)/);
assert.match(channelSrc,/SYSTEM\(1, R.string.cmc_channel_system\)/);
assert.match(sheet,/if \(selected.chat\)[\s\S]*?ChatGapPanel\(\)/);
assert.match(home,/val unreadCount = couiVisibleMessageUnread\(state\)/);
assert.match(home,/homeAnomalies\(home, state, seatVisibility.hidesStatus, batteryRemoved\)/);
assert.match(home,/if \(batteryRemoved\) out \+= stringResource\(R.string.chf_anomaly_battery_removed\)/);
assert.match(home,/anomalyLabel = if \(anomalyItems.isNotEmpty\(\) && preview == null\) stringResource\(R.string.chf_anomaly_status\)[\s\S]*?onAnomaly = \{ alertSheet = true \}/,'home anomaly tag must open its explicit alert sheet');
assert.match(home,/val items = anomalyItems/);
assert.doesNotMatch(home,/couiVisibleMessageUnread\(state\) \+/);
assert.match(text,/val unread = couiVisibleMessageUnread\(state\)/);
assert.match(sheet,/val totalUnread = channels.totalUnread/);
assert.match(sheet,/if \(show\) session.acceptRows/,'hidden prefetched rows must not enter close-to-read ledger');
assert.match(sheet,/cmc_total_unread, totalUnread[\s\S]*?cmc_total_pending/);
assert.match(home,/count != null && count > 0/);
assert.match(text,/unread != null && unread > 0/);
assert.match(home,/colors.primary[\s\S]*?colors.onPrimary/);
assert.match(text,/background\(COUITheme.colorScheme.primary\)[\s\S]*?color = COUITheme.colorScheme.onPrimary/);
assert.doesNotMatch(text,/BadgeDefaults/);
assert.doesNotMatch(reads,/LocalCouiMarketInbox|market.unreadCount/);
assert.match(inbox,/controller.reconcileUnread\(\)/);
assert.match(inbox,/evidenceComplete = !pages.hasMore && !pages.repeatedPage/);
assert.match(home,/var messageSheet by remember\(repository\) \{ mutableStateOf\(false\) \}/);
assert.equal((home.match(/messageSheet = true/g)??[]).length,1,'sheet opens only from its existing explicit action');
const keys=[];
for(const locale of ['values','values-en']) {
 const xml=readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_message_inbox.xml'),'utf8');
 keys.push([...xml.matchAll(/<string name="([^"]+)"/g)].map(m=>m[1]).sort());
 assert.doesNotMatch(xml,/最近20|latest 20/);
 assert.doesNotMatch(xml,/壁纸|wallpaper/i,'vehicle inbox resources must not mention wallpaper replies');
 assert.match(xml,locale==='values'?/车辆消息/:/vehicle messages/i,'vehicle inbox resources must describe vehicle messages');
}
assert.deepEqual(keys[0],keys[1]);
for(const key of ['cmi_unread_total','cmi_unread_pending','cmi_messages_pending']) assert.ok(keys[0].includes(key));
const scratch=mkdtempSync(path.join(tmpdir(),'coui-message-inbox-'));
let prepared;
function run(command,args) {
 const r=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
 if(r.error)throw r.error;
 assert.equal(r.status,0,r.stdout+r.stderr);
 if(r.stdout)process.stdout.write(r.stdout);
}
try {
 const manifest=path.join(scratch,'commands.json');
 run(process.execPath,[path.join(root,'test/coui-account-name-contract.mjs'),'--prepare',manifest]);
 prepared=JSON.parse(readFileSync(manifest,'utf8'));
 const put=(name,content)=>{const p=path.join(prepared.temp,name);writeFileSync(p,content);return p;};
 const context=path.join(prepared.temp,'android/content/Context.java');
 writeFileSync(context,readFileSync(context,'utf8').replace('public String getString(int id)', 'public android.content.SharedPreferences getSharedPreferences(String name,int mode){return null;} public String getString(int id)'));
 const compose=put('MessageComposeBoundary.kt',[
  'package androidx.compose.runtime',
  'import kotlin.reflect.KProperty',
  'import kotlinx.coroutines.CoroutineScope',
  'import kotlinx.coroutines.Dispatchers',
  '@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable',
  'class MutableState<T>(var value:T)',
  'operator fun <T> MutableState<T>.getValue(owner:Any?,p:KProperty<*>)=value',
  'operator fun <T> MutableState<T>.setValue(owner:Any?,p:KProperty<*>,v:T){value=v}',
  'fun <T> mutableStateOf(v:T)=MutableState(v)',
  'fun <T> remember(vararg keys:Any?,calculation:()->T):T=calculation()',
  'fun <T> rememberUpdatedState(v:T)=MutableState(v)',
  'class Local<T>(factory:()->T){var current:T=factory()}',
  'fun <T> staticCompositionLocalOf(factory:()->T)=Local(factory)',
  'fun rememberCoroutineScope()=CoroutineScope(Dispatchers.Unconfined)',
  'class DisposableEffectScope {fun onDispose(block:()->Unit){}}',
  'fun DisposableEffect(vararg keys:Any?,effect:DisposableEffectScope.()->Unit){}',
  'fun LaunchedEffect(vararg keys:Any?,effect:suspend CoroutineScope.()->Unit){}',
 ].join('\n'));
 const local=put('MessageContextBoundary.kt',[
  'package androidx.compose.ui.platform',
  'import android.content.Context',
  'object LocalContext {lateinit var current:Context}',
 ].join('\n'));
 const market=put('MessageMarketBoundary.kt',[
  'package io.github.lswlc33.zeehowebnext',
  'import androidx.compose.runtime.staticCompositionLocalOf',
  'internal class CouiMarketInboxController(var available:Boolean=true,var loaded:Boolean=false,var unreadCount:Int=0)',
  'internal val LocalCouiMarketInbox=staticCompositionLocalOf<CouiMarketInboxController?> { null }',
 ].join('\n'));
 const channel=put('MessageChannelBoundary.kt',[
 'package io.github.lswlc33.zeehowebnext',
 'internal enum class CouiMessageWriteResult { NONE, VERIFIED, FAILED, UNCONFIRMED }',
 'internal enum class CouiMessageChannel(val kind:Int?,val labelRes:Int){ VEHICLE(3,0), SYSTEM(1,0), INTERACT(2,0), DEAL(4,0), CHAT(null,0); val chat:Boolean get()=this==CHAT; val serverBacked:Boolean get()=kind!=null; companion object { val ordered:List<CouiMessageChannel> = values().toList(); val default=CouiMessageChannel.VEHICLE } }',
 'internal class CouiMessageChannelsController(val available:Boolean=false,val totalUnread:Int?=null)',
 'internal val LocalCouiMessageChannels=androidx.compose.runtime.staticCompositionLocalOf<CouiMessageChannelsController?>{null}',
].join('\n'));
const [java,compile,runJvm]=prepared.commands;
 run(java.command,java.args);
 const compileArgs=compile.args.filter(v=>!v.endsWith('CouiAccountNameContract.kt'));
 run(compile.command,[...compileArgs,...['CouiMessageRead.kt','CouiMessagePaging.kt','CouiMessageInbox.kt'].map(f=>path.join(source,f)),compose,local,market,channel,path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiCustomDriveModePolicy.kt'),path.join(root,'test/CouiMessageInboxContract.kt')]);
 const entry=runJvm.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAccountNameContractKt');
 run(runJvm.command,[...runJvm.args.slice(0,entry),'io.github.lswlc33.zeehowebnext.CouiMessageInboxContractKt']);
 console.log('PASS message sheet contract: confirmed vehicle-only total, primary/onPrimary badges, hidden-prefetch ledger guard, pending and bilingual feedback, explicit sheet open, confirm/readback and bottom append');
} finally {
 if(prepared)rmSync(prepared.temp,{recursive:true,force:true});
 rmSync(scratch,{recursive:true,force:true});
}
