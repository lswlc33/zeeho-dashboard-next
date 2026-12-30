import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {dirname,resolve} from 'node:path';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const read=path=>readFileSync(resolve(root,path),'utf8');
const project=read('ZeehoCouiApp.xcodeproj/project.pbxproj');
const scheme=read('ZeehoCouiApp.xcodeproj/xcshareddata/xcschemes/ZeehoCouiApp.xcscheme');
const baseConfig=read('Configuration/Base.xcconfig');
const source=read('BroadcastUpload/SampleHandler.swift');
const sender=read('ZeehoCouiApp/Cast/InstrumentCastServer.swift');
const screen=read('ZeehoCouiApp/ScreenCastBridge.swift');
const info=read('BroadcastUpload/Info.plist');
const extensionEntitlements=read('BroadcastUpload/BroadcastUpload.entitlements');
const appEntitlements=read('Entitlements/App.entitlements');

const ids=text=>[...text.matchAll(/[A-F0-9]{24}/g)].map(match=>match[0]);
const object=id=>{
  const start=project.match(new RegExp('^[ \\t]*'+id+'(?: /\\*[^\\n]*?\\*/)? = \\{','m'));
  assert.ok(start,'missing PBX object '+id);
  let depth=0;
  for(let end=start.index;end<project.length;end++){
    if(project[end]==='{') depth++;
    else if(project[end]==='}' && --depth===0) return project.slice(start.index,end+1);
  }
  assert.fail('unterminated PBX object '+id);
};
const listOf=(text,key)=>ids(text.match(new RegExp(key+' = \\(([^)]*)\\);'))[1]);
const fileReference=(name,path)=>{
  const pattern=new RegExp('^[ \\t]*([A-F0-9]{24}) /\\* '+name+' \\*/ = \\{isa = PBXFileReference;[^\\n]*path = '+path.replaceAll('/','\\/')+';','m');
  const match=project.match(pattern);
  assert.ok(match,'missing PBX file reference '+name);
  return match[1];
};
const buildFilesFor=ref=>[...project.matchAll(new RegExp('^[ \\t]*([A-F0-9]{24}).*isa = PBXBuildFile; fileRef = '+ref+';','gm'))].map(match=>match[1]);
const configsOf=target=>{
  const list=object(object(target).match(/buildConfigurationList = ([A-F0-9]{24});/)[1]);
  return listOf(list,'buildConfigurations').map(object);
};

// Cross-language and PBX wiring checks: each target phase/dependency is resolved
// by object id so a token that merely appears in the file cannot pass.
const hostTargetId='D10000000000000000000001';
const extensionTargetId='D30000000000000000000004';
const hostTarget=object(hostTargetId);
const extensionTarget=object(extensionTargetId);
assert.match(hostTarget,/productType = "com.apple.product-type.application";/);
assert.match(extensionTarget,/productType = "com.apple.product-type.app-extension";/);

const hostPhaseIds=listOf(hostTarget,'buildPhases');
const hostSourcesId=hostPhaseIds.find(id=>object(id).includes('isa = PBXSourcesBuildPhase;'));
const hostSources=object(hostSourcesId);
const broadcastSourcesId=(project.match(/^[ \t]*([A-F0-9]{24}) \/\* Broadcast Upload Sources \*\/ = \{isa = PBXSourcesBuildPhase;/m)||[])[1];
assert.ok(broadcastSourcesId,'missing Broadcast Upload Sources phase');
const broadcastSources=object(broadcastSourcesId);

const sampleRef=fileReference('SampleHandler.swift','SampleHandler.swift');
const castWireRef=fileReference('CastWire.swift','Cast/CastWire.swift');
const senderBuilds=buildFilesFor(fileReference('InstrumentCastServer.swift','Cast/InstrumentCastServer.swift'));
assert.equal(senderBuilds.length,2);
for(const phase of [broadcastSources,hostSources]) {
  assert.equal(senderBuilds.filter(id=>listOf(phase,'files').includes(id)).length,1);
}
const sampleBuild=buildFilesFor(sampleRef);
const castWireBuilds=buildFilesFor(castWireRef);
assert.ok(sampleBuild.some(id=>listOf(broadcastSources,'files').includes(id)),'SampleHandler.swift is not in Broadcast Upload Sources');
assert.ok(castWireBuilds.some(id=>listOf(broadcastSources,'files').includes(id)),'CastWire.swift is not in Broadcast Upload Sources');
assert.ok(castWireBuilds.some(id=>listOf(hostSources,'files').includes(id)),'CastWire.swift is not in Host Sources');

const embeddedAppex=buildFilesFor(extensionTarget.match(/productReference = ([A-F0-9]{24});/)[1]);
const embedPhaseId=hostPhaseIds.find(id=>object(id).includes('isa = PBXCopyFilesBuildPhase;')&&object(id).includes('name = "Embed App Extensions";'));
assert.ok(embedPhaseId,'Host has no Embed App Extensions phase');
const embedFiles=listOf(object(embedPhaseId),'files');
assert.ok(embeddedAppex.some(id=>embedFiles.includes(id)&&object(id).includes('CodeSignOnCopy')),'Extension is not embedded with CodeSignOnCopy');
assert.ok(project.includes('remoteInfo = BroadcastUpload;'));

const dependencies=listOf(hostTarget,'dependencies');
assert.ok(dependencies.some(id=>object(id).includes('isa = PBXTargetDependency;')&&object(id).includes('target = '+extensionTargetId+';')),'Host does not depend on BroadcastUpload');

const hostBundle=baseConfig.match(/^PRODUCT_BUNDLE_IDENTIFIER = ([^\n]+)$/m)[1].trim();
const extensionConfigs=configsOf(extensionTargetId);
assert.equal(extensionConfigs.length,2,'expected Debug and Release configurations for BroadcastUpload');
for(const config of extensionConfigs){
  assert.ok(config.includes('PRODUCT_BUNDLE_IDENTIFIER = '+hostBundle+'.broadcast;'),'BroadcastUpload bundle id must extend Host bundle id');
  assert.ok(config.includes('PRODUCT_NAME = BroadcastUpload;'));
  assert.ok(config.includes('PRODUCT_MODULE_NAME = ZeehoScreenCast;'));
  assert.ok(config.includes('APPLICATION_EXTENSION_API_ONLY = YES;'));
  assert.ok(config.includes('ARCHS = arm64;'),'BroadcastUpload must build arm64 only');
  assert.ok(config.includes('CODE_SIGN_STYLE = Automatic;'),'BroadcastUpload must use automatic signing style in Debug and Release');
  assert.ok(config.includes('INFOPLIST_FILE = BroadcastUpload/Info.plist;'));
  assert.ok(config.includes('CODE_SIGN_ENTITLEMENTS = BroadcastUpload/BroadcastUpload.entitlements;'));
  for(const framework of ['Network','ReplayKit','VideoToolbox']) assert.ok(config.includes('"-framework", '+framework),'BroadcastUpload does not link '+framework);
}
assert.ok(baseConfig.includes('-framework ZeehoCoui'),'Host does not link ZeehoCoui');
assert.ok(!project.includes('Embed Frameworks'),'static ZeehoCoui framework must not be embedded');
assert.ok(info.includes('<key>CFBundleIdentifier</key><string>$(PRODUCT_BUNDLE_IDENTIFIER)</string>'));
assert.match(info,/<key>NSExtensionPointIdentifier<\/key><string>com\.apple\.broadcast-services-upload<\/string>/);
assert.match(info,/<key>NSExtensionPrincipalClass<\/key><string>\$\(PRODUCT_MODULE_NAME\)\.SampleHandler<\/string>/);
assert.ok(extensionEntitlements.includes('group.io.github.lswlc33.zeehocoui.ios'));
assert.ok(appEntitlements.includes('group.io.github.lswlc33.zeehocoui.ios'));
assert.match(scheme,new RegExp('BlueprintIdentifier="'+extensionTargetId+'"'));
assert.match(scheme,/BuildableName="BroadcastUpload\.appex"/);
assert.match(source,/ScreenCastShared\.publish\("active"\)/,'extension must publish active state to the shared App Group');
assert.match(source,/stopRequested\(after: self\.startedAt\)/,'extension must consume host stop requests');
assert.match(source,/zeehocoui\.screen-cast\.state\.v1/,'extension must use the host state key');
assert.match(scheme,/BlueprintName="BroadcastUpload"/);
for (const token of ['import ReplayKit','InstrumentCastServer()', 'server.onOutput = ScreenCastShared.output', 'server.onPreview', 'server.stopLocked()', 'timer.cancel()', 'ScreenCastShared.heartbeat()']) assert.ok(source.includes(token),token);
for (const token of ['InstrumentCastServer.outputKey','zeehocoui.screen-cast.heartbeat.v1']) assert.ok(source.includes(token) && screen.includes(token), token);
assert.match(screen,/guard status\(\) == \.active else \{ return 0 \}/);
assert.match(screen,/guard \(0\.\.\.6\)\.contains\(age\) else \{ return \.stopped \}/);
for(const token of ['NWListener','CastWire.portControl','CastWire.portMedia','CastWire.portData','VTCompressionSessionCreate','VTCompressionSessionEncodeFrame','cmdConfigure','cmdHeartbeatA','cmdHeartbeatB','cmdViewConfig','cmdStart','cmdPullFrame','msgClientInfoRequest','msgSerialCheck']) assert.ok(sender.includes(token),'missing sender implementation evidence: '+token);
assert.ok(sender.includes('No fabricated identity/authorization'));
for (const token of ['CastWire.drain(bytes', 'buffer: remainder', 'self.connections[channel] === connection', 'self.generation == generation', 'self.connections["data"] === connection', 'pendingDataPulls = 0','sentFirstFrame = false','pulled = false', 'self.flushPendingDataPull()']) assert.ok(sender.includes(token),token);
const completion = sender.slice(sender.indexOf('connection.send(content: payload,'),sender.indexOf('private func annexB'));
assert.match(completion,/contentProcessed[\s\S]*self\.generation == generation[\s\S]*guard error == nil else[\s\S]*self\.sentFirstFrame = true[\s\S]*self\.publish\(\)/);
assert.equal(sender.match(/sentFirstFrame = true/g)?.length,1);
console.log(JSON.stringify({ok:true,target:'Broadcast Upload Extension',checks:['host-target','extension-target','sources-phase','embed-and-code-sign','host-dependency','bundle-id','extension-metadata','app-group','framework-linking','scheme'],scope:'static PBX/source contract only; does not compile Swift or verify signed IPA/runtime behavior'}));
