// Offline production multichannel message contract; synthetic data only, no Gradle.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const channel=readFileSync(path.join(source,'CouiMessageChannel.kt'),'utf8');
const channels=readFileSync(path.join(source,'CouiMessageChannels.kt'),'utf8');
const sheet=readFileSync(path.join(source,'CouiMessageCenterSheet.kt'),'utf8');
const endpoints=readFileSync(path.join(source,'CouiEndpoints.kt'),'utf8');
const repository=readFileSync(path.join(source,'CouiRepository.kt'),'utf8');
const appLog=readFileSync(path.join(source,'AppLog.java'),'utf8');
assert.match(channel,/VEHICLE\(3, R.string.cmc_channel_vehicle\)[\s\S]*?SYSTEM\(1,[\s\S]*?INTERACT\(2,[\s\S]*?DEAL\(4,[\s\S]*?CHAT\(null/,'vehicle first, then system/interact/deal/chat');
assert.match(channel,/val default: CouiMessageChannel = VEHICLE/,'vehicle is the default channel');
assert.match(channel,/internal fun CouiReply\.allUnreadCount\(\): Int\?/,'allUnRead parser stays typed');
assert.match(channels,/selected by mutableStateOf\(CouiMessageChannel\.default\)/,'controller opens on vehicle');
assert.match(channel,/val serverBacked: Boolean get\(\) = kind != null/,'chat is marked as not server-backed');
assert.match(sheet,/ChipTabRow\(/,'chip tabs');
assert.match(sheet,/CouiMessageChannel\.ordered\.map/,'chips use the canonical order');
assert.match(sheet,/if \(selected\.chat\)[\s\S]*?ChatGapPanel\(\)/,'chat renders an explicit capability gap');
assert.doesNotMatch(sheet,/fakeConversation|syntheticConversation|demoConversation/,'no fabricated chat conversations');
for(const id of ['msg_channel_list','msg_channel_unread','msg_channel_read_all','msg_channel_read','msg_channel_delete','msg_channel_del_all','msg_all_unread']) assert.match(endpoints,new RegExp(`e\\(\\"${id}\\"`),`endpoint ${id} registered`);
assert.match(endpoints,/"msg_channel_list"[\s\S]*?"messageKind" to "3"/,'channel list defaults to vehicle kind');
for(const id of ['msg_channel_read_all','msg_channel_read','msg_channel_delete','msg_channel_del_all']) assert.ok(repository.includes(`"${id}"`),`${id} classified as a side effect`);
for(const id of ['msg_channel_list','msg_channel_unread','msg_channel_read','msg_channel_delete','msg_all_unread']) assert.ok(appLog.includes(id),`${id} has a log alias`);
assert.doesNotMatch(channel+channels+sheet,/ik1qhw09ilzlp|RONGYUN_KEY|rongCloudToken\s*=/,'panel source must not embed third-party IM credentials');
const locales={};
for(const locale of ['values','values-en']) {
 const xml=readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_message_center.xml'),'utf8');
 locales[locale]=[...xml.matchAll(/<string name="([^"]+)"/g)].map(m=>m[1]).sort();
 for(const key of ['cmc_channel_vehicle','cmc_channel_system','cmc_channel_interact','cmc_channel_deal','cmc_channel_chat','cmc_chat_gap','cmc_chat_gap_detail','cmc_chat_levels','cmc_chat_requirements']) assert.ok(locales[locale].includes(key),`${locale} has ${key}`);
 assert.match(xml,locale==='values'?/车辆消息/:/Vehicle messages/,'channel strings are bilingual');
}
assert.deepEqual(locales.values,locales['values-en'],'bilingual channel keys stay aligned');
const scratch=mkdtempSync(path.join(tmpdir(),'coui-message-channel-'));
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
 const boundary=path.join(prepared.temp,'AccountNameBoundaries.kt');
 writeFileSync(boundary,readFileSync(boundary,'utf8').replace('const val coui_control_timeout=4;',
  'const val coui_control_timeout=4;const val cmc_channel_vehicle=5;const val cmc_channel_system=6;const val cmc_channel_interact=7;const val cmc_channel_deal=8;const val cmc_channel_chat=9;'));
 const compose=put('ChannelComposeBoundary.kt',[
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
 const local=put('ChannelContextBoundary.kt',['package androidx.compose.ui.platform','import android.content.Context','object LocalContext {lateinit var current:Context}'].join('\n'));
 const [java,compile,runJvm]=prepared.commands;
 run(java.command,java.args);
 const compileArgs=compile.args.filter(v=>!v.endsWith('CouiAccountNameContract.kt'));
 run(compile.command,[...compileArgs,
  path.join(source,'CouiMessageChannel.kt'),
  path.join(source,'CouiMessageRead.kt'),
  path.join(source,'CouiMessagePaging.kt'),
  path.join(source,'CouiMessageInbox.kt'),
  path.join(source,'CouiMessageChannels.kt'),
  path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiCustomDriveModePolicy.kt'),
  compose,
  local,
  path.join(root,'test/CouiMessageChannelContract.kt')]);
 const entry=runJvm.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAccountNameContractKt');
 run(runJvm.command,[...runJvm.args.slice(0,entry),'io.github.lswlc33.zeehowebnext.CouiMessageChannelContractKt']);
 console.log('PASS multichannel message UI contract: chip order/default, endpoints, side-effect registry, bilingual strings, no embedded IM credentials');
} finally {
 if(prepared)rmSync(prepared.temp,{recursive:true,force:true});
 rmSync(scratch,{recursive:true,force:true});
}
