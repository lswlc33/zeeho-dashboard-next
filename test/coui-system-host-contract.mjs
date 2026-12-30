import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = process.cwd();
const shared = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/';
const native = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidSystemHostPort.kt';
const pageNames = ['AndroidSystemPage.kt','AndroidSystemUtilityPages.kt','AndroidSystemTaskCapturePages.kt','AndroidSystemWidgetPage.kt','AndroidSystemFeaturePages.kt','AndroidSystemFeatureData.kt'];
const read = p => fs.readFileSync(path.join(root,p),'utf8');
const pages = pageNames.map(name => [name, read(shared+'ui/'+name)]);
const host = read(native);
const port = read(shared+'platform/SystemHostPort.kt');

// A small lexical check catches invalid raw linebreaks and unbalanced Kotlin delimiters,
// without pretending to be a Kotlin compiler or an Android acceptance test.
function kotlinLex(source,name) {
  const stack=[];
  for(let i=0;i<source.length;) {
    const c=source[i], n=source[i+1];
    if(c==='/'&&n==='/'){i=source.indexOf('\n',i);if(i<0)break;continue;}
    if(c==='/'&&n==='*'){let depth=1;i+=2;while(i<source.length&&depth){if(source.slice(i,i+2)==='/*'){depth++;i+=2;}else if(source.slice(i,i+2)==='*/'){depth--;i+=2;}else i++;}assert.equal(depth,0,name+' unterminated comment');continue;}
    if(source.slice(i,i+3)==='"""'){const end=source.indexOf('"""',i+3);assert.ok(end>=0,name+' unterminated raw string');i=end+3;continue;}
    if(c==='"'||c==="'"){const quote=c;let closed=false;i++;for(;i<source.length;i++){if(source[i]==='\\'){i++;continue;}assert.notEqual(source[i],'\n',name+' literal linebreak inside string');if(source[i]===quote){closed=true;i++;break;}}assert.ok(closed,name+' unterminated string');continue;}
    if('({['.includes(c))stack.push(c);
    else if(')}]'.includes(c)){const want={')':'(',']':'[','}':'{'}[c];assert.equal(stack.pop(),want,name+' mismatched '+c+' near '+source.slice(Math.max(0,i-40),i+40));}
    i++;
  }
  assert.equal(stack.length,0,name+' unclosed delimiters');
}
for(const [name,source] of [...pages,['SystemHostPort.kt',port],['AndroidSystemHostPort.kt',host]]) kotlinLex(source,name);

assert.match(port,/ownerAccountId == state\.vehicle\?\.ownerAccountId/);
assert.match(port,/accountEpoch == state\.accountEpoch/);
assert.match(port,/vehicleEpoch == state\.vehicleEpoch/);
assert.match(host,/private fun checkNative[\s\S]*?NativeStore\.sameAccount[\s\S]*?NativeStore\.sameVehicle/);
assert.match(host,/currentCoroutineContext\(\)\.ensureActive\(\)/);
assert.doesNotMatch(host,/CouiRepository\s*\(|Coui(?:System|Utility|Tasks|Capture|Migration|WidgetSettings)Page\s*\(/);

const reads=host.slice(host.indexOf('override suspend fun read('),host.indexOf('override suspend fun perform('));
assert.doesNotMatch(reads,/RootSupervisor\.(request|check|setEnabled)|MonitorService\.start|MonitorScheduler\.ensure|AutoCaptureService\.start|setBackgroundEnabled|\.requestPermissions\(/);
for(const action of ['background.set','notification.set','root.request','widget.set','widget.stats','widget.reset','widget.pin','cache.clear','logs.export','logs.clear','automation.save','capture.start','capture.stop','capture.import','task.sign','task.quick','task.claim','task.single']) assert.ok(host.includes('"'+action+'"'),action+' must be executable');
assert.match(host,/AutoTaskScheduler\.scheduleTomorrow/);
assert.match(host,/SocialPosts\.baseline/);
assert.match(host,/SocialPosts\.match/);
assert.match(host,/coui_manual_tasks/);
assert.match(host,/signPrizeDate/);
assert.match(host,/prize\.code == "10000"/);
assert.match(host,/backupPicker\.launch/);
assert.match(host,/CouiMigrationStore\.backupPlan/);
assert.match(host,/repository\.applyExternalSnapshot/);
assert.match(host,/secureStore\.transaction/);
assert.match(host,/CouiMigrationStore\.apply/);
assert.match(host,/override fun rollback[\s\S]*?restorePreferences/);
assert.match(host,/delegate\.commit\(transactionId, nextSnapshot\)/);
assert.match(host,/previewDelegate\.isInitialized/);
assert.match(host,/"widget_preview" -> readWidgetPreview/);
for(const [name,source] of pages) assert.doesNotMatch(source,/feedback\.draft\(|feedback\.unavailable\(\)/,name+' still contains a draft action');
  assert.match(pages.find(([n])=>n==='AndroidSystemFeaturePages.kt')[1],/mutateSystemMessages\(repo, captured, kind, endpoint, messageId/);
const inbox = pages.find(([n]) => n === 'AndroidSystemFeaturePages.kt')[1];
assert.match(inbox, /msg_read_one/);
assert.match(inbox, /msg_read_all/);
assert.doesNotMatch(inbox, /msg_del_one|msg_del_all/);
assert.match(pages.find(([n])=>n==='AndroidSystemFeaturePages.kt')[1],/repository.confirmFeatureWrite\(ticket.id\)/);
const messages = pages.find(([n]) => n === 'AndroidSystemFeatureData.kt')[1];
assert.doesNotMatch(messages, /[.]mapVisible/);
assert.ok(messages.includes('it.startsWith("https://", ignoreCase = true)'));

const resourcesBase='app-shell/composeApp/src/commonMain/composeResources/';
function resourceMap(dir){const values=new Map();for(const file of fs.readdirSync(path.join(root,resourcesBase+dir)).filter(n=>n.endsWith('.xml'))){for(const m of read(resourcesBase+dir+'/'+file).matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {assert.ok(!values.has(m[1]),'duplicate '+dir+' '+m[1]);values.set(m[1],m[2]);}}return values;}
const en=resourceMap('values'),zh=resourceMap('values-zh');
for(const [name,source] of pages)for(const match of source.matchAll(/Res\.string\.([A-Za-z0-9_]+)/g)){assert.ok(en.has(match[1]),name+' missing English resource '+match[1]);assert.ok(zh.has(match[1]),name+' missing Chinese resource '+match[1]);}
for(const [key,value] of en){if(!key.startsWith('sys_'))continue;assert.ok(zh.has(key),key+' missing Chinese resource');assert.deepEqual(value.match(/%\d+\$[sd]/g)??[],zh.get(key).match(/%\d+\$[sd]/g)??[],key+' format mismatch');}

const logPage = read(shared+'ui/AndroidSystemUtilityPages.kt');
const logActions = logPage.slice(logPage.indexOf('actions = {'), logPage.indexOf('topBarContainer ='));
assert.match(logActions, /if \(route == "logs"\) IconButton\(onClick = \{ session.run\("logs.export"\) \}, enabled = !session.busy,[\s\S]*?Icon\(COUIIcons.Download, stringResource\(Res.string.asp_cu_export\)/);
assert.equal(logPage.split('session.run("logs.export")').length, 2);
assert.ok(host.includes('val version = BuildConfig.VERSION_NAME'));
assert.ok(host.includes('zeeho-app-log-v$version-${System.currentTimeMillis()}.txt'));
assert.ok(host.includes('App v$version (${BuildConfig.VERSION_CODE})'));
assert.match(host, /CouiLogReader.exportText\(app, repository.state.value.accounts.map/);
console.log('System host source contracts passed: lexical syntax, paired resources, identity/cancellation, explicit writes, task evidence and complete archive rollback.');
