// Offline source/metadata contracts only. No Gradle, network, credentials, signing, or native compilation.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = file => readFileSync(path.join(root, file), 'utf8');
const ios = 'ios-shell/';
const source = 'app-shell/composeApp/src/';

// A small strict parser for the OpenStep data syntax used by the checked-in pbxproj.
function openStep(text) {
  const tokens = [];
  const delimiters = '{}()=;,';
  let i = 0;
  while (i < text.length) {
    if (/\s/.test(text[i])) { i++; continue; }
    if (text.startsWith('//', i)) { const end = text.indexOf('\n', i); i = end < 0 ? text.length : end + 1; continue; }
    if (text.startsWith('/*', i)) { const end = text.indexOf('*/', i + 2); assert.ok(end >= 0, 'Unterminated pbxproj comment'); i = end + 2; continue; }
    if (delimiters.includes(text[i])) { tokens.push([text[i], text[i++]]); continue; }
    if (text[i] === '"') {
      i++;
      let value = '';
      while (i < text.length && text[i] !== '"') {
        if (text[i] === '\\') { i++; assert.ok(i < text.length, 'Unterminated pbxproj escape'); value += ({n:'\n',r:'\r',t:'\t'})[text[i]] ?? text[i]; }
        else value += text[i];
        i++;
      }
      assert.ok(i < text.length, 'Unterminated pbxproj quoted value');
      i++; tokens.push(['value', value]); continue;
    }
    const start = i;
    while (i < text.length && !/\s/.test(text[i]) && !delimiters.includes(text[i]) && text[i] !== '"') i++;
    assert.ok(i > start, 'Invalid pbxproj token');
    tokens.push(['value', text.slice(start, i)]);
  }
  let position = 0;
  function take(kind) { assert.equal(tokens[position]?.[0], kind, 'Unexpected pbxproj token at ' + position); return tokens[position++][1]; }
  function value() {
    if (tokens[position]?.[0] === '{') {
      take('{'); const result = {};
      while (tokens[position]?.[0] !== '}') { const key = take('value'); take('='); assert.ok(!Object.hasOwn(result, key), 'Duplicate pbxproj key: ' + key); result[key] = value(); take(';'); }
      take('}'); return result;
    }
    if (tokens[position]?.[0] === '(') {
      take('('); const result = [];
      while (tokens[position]?.[0] !== ')') { result.push(value()); if (tokens[position]?.[0] !== ')') take(','); }
      take(')'); return result;
    }
    return take('value');
  }
  const result = value(); assert.equal(position, tokens.length, 'Trailing pbxproj tokens'); return result;
}

// Parse only local XML: no external entities, network resolution, or third-party packages.
function xml(text) {
  const stack = [], roots = [];
  let i = 0;
  function decode(value) {
    return value.replace(/&([^;]+);/g, (_, entity) => {
      const named = {amp:'&',lt:'<',gt:'>',quot:'"',apos:"'"};
      if (Object.hasOwn(named, entity)) return named[entity];
      assert.match(entity, /^#(?:[0-9]+|x[0-9a-fA-F]+)$/, 'Unsupported XML entity');
      return String.fromCodePoint(entity.startsWith('#x') ? parseInt(entity.slice(2),16) : parseInt(entity.slice(1),10));
    });
  }
  while (i < text.length) {
    if (text.startsWith('<!--', i)) { const end = text.indexOf('-->',i+4); assert.ok(end>=0); i=end+3; continue; }
    if (text.startsWith('<?',i)) { const end=text.indexOf('?>',i+2); assert.ok(end>=0); i=end+2; continue; }
    if (text.startsWith('<!DOCTYPE',i)) { const end=text.indexOf('>',i+9); assert.ok(end>=0); assert.ok(!text.slice(i,end).includes('['),'XML internal DTD subsets are not supported'); i=end+1; continue; }
    if (text.startsWith('<![CDATA[',i)) { const end=text.indexOf(']]>',i+9); assert.ok(end>=0 && stack.length>0); stack.at(-1).text+=text.slice(i+9,end); i=end+3; continue; }
    if (text[i] !== '<') { const end=text.indexOf('<',i); const value=decode(text.slice(i,end<0?text.length:end)); if(stack.length) stack.at(-1).text+=value; else assert.equal(value.trim(),''); i=end<0?text.length:end; continue; }
    const close = /^<\/([\w:.-]+)\s*>/.exec(text.slice(i));
    if(close) { assert.equal(stack.pop()?.name,close[1],'Mismatched XML tag'); i+=close[0].length; continue; }
    const start = /^<([\w:.-]+)((?:[^<>"']|"[^"]*"|'[^']*')*)>/.exec(text.slice(i));
    assert.ok(start,'Malformed XML opening tag at '+i);
    let tail=start[2], selfClosing=/\/\s*$/.test(tail);
    if(selfClosing) tail=tail.replace(/\/\s*$/,'');
    const attrs={};
    while(tail.trim()) { const attr=/^\s+([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/.exec(tail); assert.ok(attr,'Malformed XML attributes'); assert.ok(!Object.hasOwn(attrs,attr[1]),'Duplicate XML attribute'); attrs[attr[1]]=decode(attr[2]??attr[3]); tail=tail.slice(attr[0].length); }
    const node={name:start[1],attrs,children:[],text:''};
    if(stack.length) stack.at(-1).children.push(node); else roots.push(node);
    if(!selfClosing) stack.push(node);
    i+=start[0].length;
  }
  assert.equal(stack.length,0,'Unclosed XML element'); assert.equal(roots.length,1,'XML must have one root'); return roots[0];
}
function nodes(node, name) { return [...(node.name===name?[node]:[]), ...node.children.flatMap(child=>nodes(child,name))]; }
function plist(text) {
  const document=xml(text); assert.equal(document.name,'plist'); assert.equal(document.children.length,1);
  function value(node) {
    if(node.name==='dict') { const output={}; assert.equal(node.children.length%2,0); for(let i=0;i<node.children.length;i+=2) { const key=node.children[i]; assert.equal(key.name,'key'); assert.ok(!Object.hasOwn(output,key.text),'Duplicate plist key'); output[key.text]=value(node.children[i+1]); } return output; }
    if(node.name==='array') return node.children.map(value);
    if(node.name==='true') return true;
    if(node.name==='false') return false;
    assert.ok(['string','integer'].includes(node.name),'Unexpected plist type '+node.name); return node.name==='integer'?Number(node.text):node.text;
  }
  return value(document.children[0]);
}

const project=openStep(read(ios+'ZeehoCouiApp.xcodeproj/project.pbxproj'));
const objects=project.objects, uuid=/^[A-F0-9]{24}$/;
function references(value) {
  if(Array.isArray(value)) value.forEach(references);
  else if(value && typeof value==='object') for(const [key,child] of Object.entries(value)) { if(uuid.test(key)) assert.ok(objects[key],'Unknown Xcode key '+key); references(child); }
  else if(typeof value==='string' && uuid.test(value)) assert.ok(objects[value],'Unknown Xcode reference '+value);
}
references(project);
const projectObject=objects[project.rootObject]; assert.equal(projectObject.isa,'PBXProject');
assert.equal(projectObject.targets.length,3,'Host, Widget extension and shared framework are required');
const targets=projectObject.targets.map(id=>objects[id]);
const targetId=projectObject.targets.find(id=>objects[id].name==='ZeehoCouiApp'), target=objects[targetId];
const widget=targets.find(item=>item.name==='ZeehoCouiWidgets'), shared=targets.find(item=>item.name==='ZeehoSystemShared');
assert.equal(target.productType,'com.apple.product-type.application');
assert.equal(widget.productType,'com.apple.product-type.app-extension');
assert.equal(shared.productType,'com.apple.product-type.framework');
function dependencies(value) { return value.dependencies.map(id=>objects[objects[id].target].name).sort(); }
assert.deepEqual(dependencies(target),['ZeehoCouiWidgets','ZeehoSystemShared']);
assert.deepEqual(dependencies(widget),['ZeehoSystemShared']);
function phaseFiles(value,kind) { return value.buildPhases.filter(id=>objects[id].isa===kind).flatMap(id=>objects[id].files).map(id=>objects[objects[id].fileRef].path); }
for(const [value,directory] of [[shared,'Shared'],[widget,'Widgets']]) {
  assert.deepEqual(phaseFiles(value,'PBXSourcesBuildPhase').sort(),readdirSync(path.join(root,ios,directory)).filter(file=>file.endsWith('.swift')).sort(),'All native Swift sources must compile in their owning target');
  for(const id of objects[value.buildConfigurationList].buildConfigurations) assert.ok(objects[objects[id].baseConfigurationReference].path.includes(objects[id].name));
}
assert.ok(phaseFiles(target,'PBXSourcesBuildPhase').includes('SystemSurfacesBridge.swift'));
assert.deepEqual(phaseFiles(target,'PBXFrameworksBuildPhase'),['ZeehoSystemShared.framework']);
assert.deepEqual(phaseFiles(widget,'PBXFrameworksBuildPhase'),['ZeehoSystemShared.framework']);
assert.ok(phaseFiles(widget,'PBXResourcesBuildPhase').includes('PrivacyInfo.xcprivacy'));
const configurations=objects[target.buildConfigurationList].buildConfigurations.map(id=>objects[id]);
assert.deepEqual(configurations.map(item=>item.name).sort(),['Debug','Release']);
for(const config of configurations) assert.equal(objects[config.baseConfigurationReference].path,config.name+'.xcconfig');
const nativePhase=objects[target.buildPhases[0]];
assert.equal(nativePhase.isa,'PBXShellScriptBuildPhase'); assert.equal(nativePhase.alwaysOutOfDate,'1');
assert.equal(nativePhase.shellScript,'/bin/bash "$SRCROOT/scripts/embed-framework.sh"\n','Gradle shell phase must be correctly quoted');
const embedExtensions=target.buildPhases.map(id=>objects[id]).filter(item=>item.isa==='PBXCopyFilesBuildPhase');
assert.equal(embedExtensions.length,1); assert.equal(embedExtensions[0].dstSubfolderSpec,'13');
assert.deepEqual(embedExtensions[0].files.map(id=>objects[objects[id].fileRef].path),['ZeehoCouiWidgets.appex'],'Embed only the real Widget extension, never static frameworks');
function groupFiles(id,parent) { const group=objects[id], directory=path.join(parent,group.path??''); for(const childId of group.children??[]) { const child=objects[childId]; if(child.isa==='PBXGroup') groupFiles(childId,directory); else if(child.sourceTree!=='BUILT_PRODUCTS_DIR') { const file=statSync(path.join(directory,child.path)); assert.ok(child.lastKnownFileType==='folder.assetcatalog' ? file.isDirectory() : file.isFile(),'Missing Xcode source '+child.path); } } }
groupFiles(projectObject.mainGroup,path.join(root,ios));
const bundled=target.buildPhases.filter(id=>objects[id].isa==='PBXResourcesBuildPhase').flatMap(id=>objects[id].files).map(id=>objects[objects[id].fileRef].path);
assert.ok(bundled.includes('PrivacyInfo.xcprivacy'));
// Windows may provide python.exe without python3.exe (or a nonfunctional Store alias).
// Select a verified interpreter first; an icon self-test failure always fails this contract.
function pythonExecutable() {
  const configured=process.env.PYTHON?.trim();
  const candidates=configured ? [configured] : ['python3','python'];
  const failures=[];
  for(const candidate of candidates) {
    const probe=spawnSync(candidate,['-S','-c','import sys; assert sys.version_info.major == 3; print(sys.executable)'],{cwd:root,encoding:'utf8',timeout:10000});
    const executable=probe.stdout?.trim();
    if(!probe.error && probe.status===0 && executable) return executable;
    failures.push(candidate+': '+(probe.error?.message || probe.stderr?.trim() || 'exit '+probe.status));
  }
  assert.fail('A working Python 3 interpreter is required for the mandatory iOS icon self-test. Set PYTHON to its executable. '+failures.join('; '));
}
const icons=spawnSync(pythonExecutable(),['-S','tools/ios-app-icons.py','--self-test'],{cwd:root,encoding:'utf8',timeout:120000});
assert.ifError(icons.error); assert.equal(icons.status,0,icons.stderr || icons.stdout);
assert.match(icons.stdout,/PASS/,'The mandatory icon self-test must report successful coverage');
const schemeDir=path.join(root,ios,'ZeehoCouiApp.xcodeproj/xcshareddata/xcschemes');
assert.deepEqual(readdirSync(schemeDir).filter(name=>name.endsWith('.xcscheme')),['ZeehoCouiApp.xcscheme']);
const scheme=xml(read(ios+'ZeehoCouiApp.xcodeproj/xcshareddata/xcschemes/ZeehoCouiApp.xcscheme'));
for(const ref of nodes(scheme,'BuildableReference')) { const item=objects[ref.attrs.BlueprintIdentifier]; assert.ok(targets.includes(item)); assert.equal(ref.attrs.ReferencedContainer,'container:ZeehoCouiApp.xcodeproj'); assert.equal(ref.attrs.BuildableName,objects[item.productReference].path); }
assert.equal(nodes(scheme,'BuildActionEntry').length,3);
for(const action of ['LaunchAction','ProfileAction']) assert.equal(nodes(nodes(scheme,action)[0],'BuildableReference')[0].attrs.BlueprintIdentifier,targetId);
assert.equal(nodes(scheme,'LaunchAction')[0].attrs.buildConfiguration,'Debug'); assert.equal(nodes(scheme,'ArchiveAction')[0].attrs.buildConfiguration,'Release');
assert.equal(xml(read(ios+'ZeehoCouiApp.xcodeproj/project.xcworkspace/contents.xcworkspacedata')).name,'Workspace');
const info=plist(read(ios+'ZeehoCouiApp/Info.plist'));
assert.equal(info.CFBundleIdentifier,'$(PRODUCT_BUNDLE_IDENTIFIER)'); assert.equal(info.CADisableMinimumFrameDurationOnPhone,true);
assert.ok(!info.NSAppTransportSecurity,'No broad ATS exemption');
assert.deepEqual(info.UIBackgroundModes,['bluetooth-central','audio']);
for (const source of ['Integration.swift','ReceiverViewController.swift','DirectAccessoryTransport.m','TDSCarKitCrypto.c']) {
  assert.ok(phaseFiles(target,'PBXSourcesBuildPhase').some(file=>file.split('/').at(-1)===source), 'CarPlay host source missing: '+source);
}
assert.ok(bundled.includes('THIRD_PARTY_NOTICES.txt'));
assert.match(read(ios+'ZeehoCouiApp/ComposeView.swift'),/if #available\(iOS 16\.0, \*\) \{\s*return CarPlayHostController\(\)/);
const carPlaySource = name => read(ios+'CarPlay/App/'+name+'.swift');
const zeehoConnection = carPlaySource('ZeehoConnection');
const zeehoControl = zeehoConnection.split('private func control(')[1].split('private func sendControl(')[0];
assert.match(zeehoControl, /var payload = Data\(\)\s+switch request\.command/);
assert.match(zeehoControl, /case 0x103b0 where profile == \.zeehoAE4i:\s+break\s+case 0x103b1 where profile == \.zeehoAE4i:\s+continue/);
assert.match(zeehoControl, /try replyControl\(socket, request, payload: payload\)/);
assert.match(zeehoControl, /ZeehoProtocol\.control\(request\.command &\+ 1, identifier: request\.identifier, payload: payload\)/);
assert.match(carPlaySource('ReceiverConfiguration'), /var zeehoProfile: ZeehoDisplayProfile = \.zeeho62/);
assert.match(carPlaySource('ReceiverViewController'), /if !LANSimulator\.isActive \{\s+config\.zeehoProfile = ZeehoDisplayProfile\(rawValue: zeehoProfileControl\.selectedSegmentIndex\)/);
assert.match(carPlaySource('NativeReceiver'), /profile: configuration\.zeehoProfile/);
const zeehoOutput = carPlaySource('ZeehoOutput');
assert.match(zeehoOutput, /ZeehoConnection\(localIP:[^\n]*\n\s+profile: profile/);
assert.match(zeehoConnection, /case \.zeehoAE4i:\s+guard \(1024\.\.\.2048\).*\n\s+width >= height, width\.isMultiple\(of: 2\), height\.isMultiple\(of: 2\) else \{ return nil \}\s+return \(width, height\)/);
assert.match(zeehoConnection, /payload\.appendLE\(UInt16\(size\.width\)\)\s+payload\.appendLE\(UInt16\(size\.height\)\)/);
assert.match(zeehoOutput, /let negotiated = try current\.start\(\)[\s\S]*?outputSize = negotiatedSize/);
assert.match(zeehoConnection, /uint32LE\(4\) == 60 && request\.payload\.uint32LE\(8\) == 2\s*&& request\.payload\.uint32LE\(20\) == 6_291_456/);
assert.match(zeehoOutput, /onHighRate\?\(negotiated\.enhancedVideo\)/);
assert.match(zeehoOutput, /requestedFPS == 60 && !negotiated\.enhancedVideo \? ZeehoOutput\.defaultFPS : requestedFPS/);
assert.match(zeehoOutput, /fps == 60 \? 6_291_456/);
assert.match(carPlaySource('ReceiverViewController'), /let enabled = highRateAvailable\s+navigationItem\.rightBarButtonItem = enabled \? projectionSettingsItem : nil[\s\S]*?frameRateControl\.setEnabled\(enabled, forSegmentAt: highRateIndex\)/);
assert.match(zeehoOutput, /H264Encoder\(width: outputSize\.width, height: outputSize\.height/);
const privacy=plist(read(ios+'ZeehoCouiApp/PrivacyInfo.xcprivacy'));
assert.equal(privacy.NSPrivacyTracking,false); assert.deepEqual(privacy.NSPrivacyTrackingDomains,[]);
assert.deepEqual(privacy.NSPrivacyAccessedAPITypes,[{NSPrivacyAccessedAPIType:'NSPrivacyAccessedAPICategoryUserDefaults',NSPrivacyAccessedAPITypeReasons:['1C8F.1','CA92.1']}]);
const widgetInfo=plist(read(ios+'Widgets/Info.plist'));
assert.equal(widgetInfo.NSExtension.NSExtensionPointIdentifier,'com.apple.widgetkit-extension');
assert.ok(!widgetInfo.NSExtension.NSExtensionPrincipalClass,'WidgetKit uses its Swift @main entry');
assert.equal(info.NSSupportsLiveActivities,true);
assert.deepEqual(info.CFBundleURLTypes[0].CFBundleURLSchemes,['zeehocoui']);
for(const value of [info,widgetInfo]) assert.equal(value.ZeehoWidgetKeychainAccessGroup,'$(AppIdentifierPrefix)io.github.lswlc33.zeehocoui.widgets');
const widgetPrivacy=plist(read(ios+'Widgets/PrivacyInfo.xcprivacy'));
assert.deepEqual(widgetPrivacy.NSPrivacyCollectedDataTypes,privacy.NSPrivacyCollectedDataTypes);
assert.deepEqual(widgetPrivacy.NSPrivacyAccessedAPITypes,[{NSPrivacyAccessedAPIType:'NSPrivacyAccessedAPICategoryUserDefaults',NSPrivacyAccessedAPITypeReasons:['1C8F.1']}]);
assert.match(read(ios+'Shared/ZeehoActivityAttributes.swift'),/@available\(iOS 16\.1, \*\)/);
assert.match(read(ios+'Widgets/LiveActivityWidget.swift'),/if #available\(iOS 16\.2, \*\)/);
assert.match(read(ios+'Widgets/WidgetCommands.swift'),/@available\(iOS 17\.0, \*\)\s*struct ZeehoWidgetCommandIntent/);
assert.equal((read(ios+'Widgets/ZeehoWidgets.swift').match(/^@main$/gm)??[]).length,1);
assert.ok(!read(ios+'Shared/ZeehoActivityAttributes.swift').includes('@main'));
const appEntitlements=plist(read(ios+'Entitlements/App.entitlements')); const widgetEntitlements=plist(read(ios+'Entitlements/Widgets.entitlements'));
assert.deepEqual(appEntitlements['com.apple.security.application-groups'],['group.io.github.lswlc33.zeehocoui.ios']);
assert.deepEqual(widgetEntitlements['com.apple.security.application-groups'],['group.io.github.lswlc33.zeehocoui.ios']);
assert.deepEqual(appEntitlements['keychain-access-groups'],['$(AppIdentifierPrefix)io.github.lswlc33.zeehocoui.widgets']);
assert.deepEqual(widgetEntitlements['keychain-access-groups'],['$(AppIdentifierPrefix)io.github.lswlc33.zeehocoui.widgets']);
assert.equal(info.ZeehoLegacyPrivateKeychainAccessGroup,'$(AppIdentifierPrefix)io.github.lswlc33.zeehocoui.private');
assert.equal(info.ZeehoPrivateKeychainAccessGroup,undefined);
assert.equal(widgetInfo.ZeehoLegacyPrivateKeychainAccessGroup,undefined);
assert.equal(widgetInfo.ZeehoPrivateKeychainAccessGroup,undefined);
const keychainStore=read(ios+'../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/KeychainAppStore.kt');
const activeKeychainQuery=keychainStore.split('private fun keychainQuery()')[1].split('private fun legacyWidgetKeychainQuery()')[0];
assert.ok(!activeKeychainQuery.includes('kSecAttrAccessGroup'));
assert.ok(keychainStore.includes('legacyPrivateKeychainQueryOrNull'));
assert.ok(keychainStore.includes('SECURE_STORE_KEYCHAIN_READ_-34018'));
assert.ok(keychainStore.includes('contentEquals(bytes)'));
// Follow checked-in xcconfig includes, allowing only the optional local signing override.
function configuration(file) {
  const result={};
  for(const line of read(ios+'Configuration/'+file).split(/\r?\n/)) {
    const include=/^#include(\?)? "([^"]+)"/.exec(line);
    if(include) { if(include[1]) { assert.equal(include[2],'Local.xcconfig'); continue; } Object.assign(result,configuration(include[2])); continue; }
    const setting=/^([A-Z_]+)\s*=\s*(.*)$/.exec(line); if(setting) result[setting[1]]=setting[2];
  }
  return result;
}
for(const name of ['Debug','Release']) {
  const host=configuration(name+'.xcconfig'), ext=configuration('Widgets'+name+'.xcconfig'), module=configuration('Shared'+name+'.xcconfig');
  assert.equal(host.IPHONEOS_DEPLOYMENT_TARGET,'15.0'); assert.equal(ext.IPHONEOS_DEPLOYMENT_TARGET,'15.4'); assert.equal(module.IPHONEOS_DEPLOYMENT_TARGET,'15.0');
  assert.equal(ext.PRODUCT_BUNDLE_IDENTIFIER,'io.github.lswlc33.zeehocoui.ios.widgets');
  assert.equal(host.CODE_SIGN_ENTITLEMENTS,'Entitlements/App.entitlements'); assert.equal(ext.CODE_SIGN_ENTITLEMENTS,'Entitlements/Widgets.entitlements');
  assert.equal(ext.APPLICATION_EXTENSION_API_ONLY,'YES'); assert.equal(module.MACH_O_TYPE,'staticlib'); assert.equal(module.DEFINES_MODULE,'YES');
  assert.equal(ext.ENABLE_APP_INTENTS_METADATA_GENERATION,'YES'); assert.ok(ext.OTHER_LDFLAGS.includes('-weak_framework AppIntents')); assert.ok(ext.OTHER_LDFLAGS.includes('-weak_framework ActivityKit'));
  assert.equal(host.SWIFT_OBJC_BRIDGING_HEADER,'CarPlay/Bridging-Header.h');
  assert.equal(host.ARCHS,'arm64'); assert.equal(ext.ARCHS,'arm64'); assert.equal(module.ARCHS,'arm64');
  assert.equal(host.MARKETING_VERSION,ext.MARKETING_VERSION); assert.equal(host.CURRENT_PROJECT_VERSION,ext.CURRENT_PROJECT_VERSION);
}
assert.deepEqual(privacy.NSPrivacyCollectedDataTypes.map(item=>item.NSPrivacyCollectedDataType),['NSPrivacyCollectedDataTypeUserID']);
for(const item of privacy.NSPrivacyCollectedDataTypes) { assert.equal(item.NSPrivacyCollectedDataTypeTracking,false); assert.deepEqual(item.NSPrivacyCollectedDataTypePurposes,['NSPrivacyCollectedDataTypePurposeAppFunctionality']); }
const xcconfig=read(ios+'Configuration/Base.xcconfig');
assert.match(xcconfig,/PRODUCT_BUNDLE_IDENTIFIER\s*=\s*io\.github\.lswlc33\.zeehocoui\.ios\s*$/m);
assert.match(xcconfig,/ENABLE_USER_SCRIPT_SANDBOXING\s*=\s*NO\s*$/m); assert.ok(xcconfig.includes('$(CONFIGURATION)/$(SDK_NAME)'));
assert.doesNotMatch(xcconfig,/^\s*(?:DEVELOPMENT_TEAM|PROVISIONING_PROFILE(?:_SPECIFIER)?)\s*=/m);
assert.match(read(ios+'ZeehoCouiApp/ComposeView.swift'),/MainViewControllerKt\.MainViewController\(/);

function walk(directory) { return readdirSync(path.join(root,directory),{withFileTypes:true}).flatMap(entry=>entry.isDirectory()?walk(directory+'/'+entry.name):[directory+'/'+entry.name]); }
const commonFiles=walk(source+'commonMain').filter(file=>file.endsWith('.kt'));
const appleFiles=walk(source+'iosMain').filter(file=>file.endsWith('.kt'));
for(const file of [...commonFiles,...appleFiles]) assert.doesNotMatch(read(file),/^\s*import\s+(?:android\.|java\.|javax\.|androidx\.(?:activity|appcompat|core|fragment|security|work|webkit)\.|io\.github\.lswlc33\.zeehowebnext\.)/m,'Android/JVM-only import in '+file);
const main=read(source+'iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');
assert.match(main,/package\s+io\.github\.lswlc33\.zeehocoui\b/); assert.match(main,/fun\s+MainViewController\s*\(/);
const build=read('app-shell/composeApp/build.gradle.kts'), settings=read('app-shell/settings.gradle.kts'), rootBuild=read('app-shell/build.gradle.kts');
for(const plugin of ['org.jetbrains.kotlin.multiplatform','com.android.kotlin.multiplatform.library','org.jetbrains.kotlin.plugin.compose','org.jetbrains.kotlin.plugin.serialization','org.jetbrains.compose']) assert.ok(build.includes('id("'+plugin+'")'));
assert.ok(rootBuild.includes('"9.3.1"')&&rootBuild.includes('"2.4.20"')&&rootBuild.includes('"1.11.1"'));
assert.match(build,/android\s*\{/); assert.doesNotMatch(build,/^\s*androidTarget\s*\(/m); assert.match(build,/iosArm64\(\)/); assert.match(build,/iosSimulatorArm64\(\)/); assert.match(build,/baseName\s*=\s*"ZeehoCoui"/); assert.match(build,/isStatic\s*=\s*true/);
assert.match(build,/packageOfResClass\s*=\s*"io\.github\.lswlc33\.zeehocoui\.resources"/);
assert.ok(build.includes('implementation("io.github.lswlc33:zeeho-native-shared-kmp:1.0.0")'));
for(const gav of ['io.github.lswlc33:zeeho-native-shared-kmp','io.github.lswlc33:zeeho-native-shared']) assert.ok(settings.includes('substitute(module("'+gav+'")).using(project(":"))'),'Missing composite source substitution '+gav);
assert.match(settings,/include\([^\n]*":webnext"[^\n]*":composeApp"/);
assert.ok(settings.includes('../native-shared'));

// Guard the native boundary and the pinned workaround that keeps Android/JVM at target 17.
assert.doesNotMatch(build, /JvmTarget\.JVM_21/, 'Shared targets must preserve JVM 17');
const appUi=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ZeehoCouiApp.kt');
const homeUi=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomePageHost.kt');
const homeSections=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomeDashboardSections.kt');
assert.doesNotMatch(appUi,/rememberNavBackStack<|entry<AppRoute\./,'Avoid higher-bytecode inline navigation helpers');
assert.match(appUi,/import io\.github\.lswlc33\.zeehocoui\.navigation\.CouiRoute as AppRoute/,'iOS uses the shared route hierarchy');
assert.doesNotMatch(appUi,/sealed (?:class|interface) AppRoute|enum class AppRoute/,'Do not restore an iOS-only route hierarchy');
const sharedRoutes=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRoute.kt');
assert.match(sharedRoutes,/data object Home : CouiRoute \{ override val path: String = "" \}/,'Home retains its Android root identity');
assert.match(sharedRoutes,/data class Feature\(/,'Shared routing preserves platform feature routes');
assert.match(appUi,/appEntry\(AppRoute\.Home\)/,'Home must remain the default registered route');
assert.match(homeUi,/HomeSharedPage\(/,'iOS Home uses the Android-authoritative shared page');
assert.match(homeUi,/HomeDashboardSections\(dashboard, dashboardActions\)/,'Both preview and real snapshots use the actual shared Android section tree');
const homeCards=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomeCards.kt');
assert.match(homeCards,/HomeVehicleHeroCard\(model/,'iOS hero delegates to the actual shared hero composition');
assert.match(homeCards,/HomeControlEntryRow\(/,'iOS controls delegate to the actual shared action row');
assert.match(homeSections,/HomeRideStatisticsCard\(model\.vehicle/,'iOS recent ride delegates to the shared component');
assert.match(appUi,/iosDiagnosticsEnabled:\s*Boolean\s*=\s*false/,'iOS diagnostics must be opt-in');
assert.doesNotMatch(homeUi,/if\s*\(iosDiagnosticsEnabled\)[\s\S]*AppRoute\.IosDiagnostics/,'Home no longer owns the diagnostics entry');
assert.doesNotMatch(homeUi,/COUIIcons\.Info/,'Home no longer exposes a diagnostics icon');
const profileUi=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfilePage.kt');
assert.match(profileUi,/if\s*\(iosDiagnosticsEnabled && onOpenDiagnostics != null\)[\s\S]*ProfileActionButton\(stringResource\(Res\.string\.ios_diagnostics\)/,'Diagnostics is the final Login & account action');
const dashboardUi=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/DashboardPages.kt');
assert.match(dashboardUi,/iosDiagnosticsEnabled/);
assert.match(dashboardUi,/HomePage\([\s\S]*iosDiagnosticsEnabled\s*=\s*iosDiagnosticsEnabled/);
const diagnostics=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/IosDiagnosticsPage.kt');
assert.match(diagnostics,/safeStorageDiagnostic/); assert.match(diagnostics,/safeRefreshDiagnostic/);
assert.doesNotMatch(diagnostics,/account\.token|\.vin|exception\.message|responses\[[^\]]+\]\?\.data/,'Diagnostics must not expose credentials, VINs or raw response data');
const preview=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomePreview.kt');
assert.match(preview,/enum class CouiPreviewMode\s*\{\s*None,\s*FirstRun\s*\}/);
assert.match(preview,/!accountsLoaded\s*->\s*CouiPreviewMode\.None/);
assert.match(preview,/accountCount\s*==\s*0\s*->\s*CouiPreviewMode\.FirstRun/);
assert.match(preview,/onlineStatus\s*=\s*"1"[\s\S]*chargeState\s*=\s*"1"[\s\S]*headLock\s*=\s*"1"[\s\S]*seatLock\s*=\s*"1"[\s\S]*soc\s*=\s*72\.0[\s\S]*voltage\s*=\s*71\.6[\s\S]*mileageKm\s*=\s*1286\.4[\s\S]*temperatureC\s*=\s*30\.5/);
assert.match(preview,/UI-only|never inserted into AppState/);
assert.match(homeUi,/val previewMode = couiPreviewMode\(state\.accountsLoaded, state\.accounts\.size\)/);
assert.match(homeUi,/val currentTicket = \(if \(readOnlyPreview\) null/);
assert.match(homeUi,/if \(!readOnlyPreview\) task\.run \{ repository\.refresh\(\) \}/);
assert.match(homeUi,/onRefresh = pull\.takeUnless \{ readOnlyPreview \}/);
assert.match(homeUi,/show = vehiclePicker && !readOnlyPreview/);
assert.match(homeUi,/val display = if \(readOnlyPreview\) firstRunPreviewDisplay\(\)/,'Preview stays a UI-only display projection');
assert.match(homeUi,/if \(readOnlyPreview \|\| busy\) return/,'Preview cannot prepare a vehicle control ticket');
for (const callback of ['onHorn','onLoudHorn','onSeat','onLocation','onToggleLocation','onRide','onCharging','onTire']) {
  assert.match(homeUi,new RegExp(callback + ' = if \\(readOnlyPreview\\) null'),'Preview disables side effects: '+callback);
}
assert.match(homeUi,/locationVisible = !readOnlyPreview && state\.mapVisible/,'Preview never reveals real location');
assert.match(homeUi,/ticket\.accountEpoch == state\.accountEpoch && ticket\.vehicleEpoch == state\.vehicleEpoch/,'Control review stays bound to both epochs');
assert.match(homeUi,/ticket\.ownerAccountId == state\.selectedVehicleAccountId && ticket\.vin == state\.selectedVin/,'Control review stays bound to owner and VIN');
assert.match(homeUi,/repository\.confirmControl\(ticket\.id\)/,'Controls require explicit ticket confirmation');
assert.match(homeSections,/painterResource\(Res\.drawable\.home_vehicle_preview\)/,'Original Android vehicle artwork remains visible');
assert.doesNotMatch(homeUi,/parity_image_unavailable|ios_preview_hint/,'Home cannot substitute unsupported text or explainer cards for the original UI');
const iosMain=read(source+'iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');
assert.match(iosMain,/iosDiagnosticsEnabled\s*=\s*true/,'Only the iOS host enables diagnostics');
const sharedAndroidRoutes=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt');
assert.match(sharedAndroidRoutes,/sharedAndroidDestinationAvailable/);
assert.match(sharedAndroidRoutes,/surfaces\?\.state\?\.value\?\.supported/);
const androidHost=read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMainActivity.kt');
assert.match(androidHost,/import io\.github\.lswlc33\.zeehocoui\.ui\.ZeehoCouiApp/,'Android host uses the shared KMP root');
assert.match(androidHost,/ZeehoCouiApp\(/,'Android host renders the shared KMP root');
assert.doesNotMatch(androidHost,/CouiDashboard\(|CouiRepository\(/,'Android main Activity has no duplicate UI root');
const navCompat=read(source+'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/CouiNavigationCompat.kt');
assert.match(navCompat,/import io\.github\.lswlc33\.zeehocoui\.navigation\.CouiRoute as AppRoute/,'Compatibility registration uses the same shared routes');
assert.match(navCompat,/register\(route::class\)/); assert.match(navCompat,/rememberSaveable\(saver = saver\)/);
assert.match(navCompat,/routes\.ifEmpty \{ listOf\(AppRoute\.Home\) \}/,'An empty restored back stack returns to shared Home');
const picker=read(source+'iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosPlatformFileExchange.kt');
assert.match(picker,/: PlatformFileExchange\s*\{/); assert.doesNotMatch(picker,/FailureCapable|platform\/UIKit|TODO\(|NotImplementedError/);
assert.match(picker,/forOpeningContentTypes/); assert.match(picker,/forExportingURLs/);
assert.match(picker,/coordinateReadingItemAtURL/); assert.match(picker,/startAccessingSecurityScopedResource/); assert.match(picker,/stopAccessingSecurityScopedResource/);
assert.match(picker,/invokeOnCancellation/); assert.match(picker,/dismissViewControllerAnimated/);
const secureStore=read(source+'iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/KeychainAppStore.kt');
assert.match(secureStore,/kSecAttrAccessibleWhenUnlockedThisDeviceOnly/);
// This is a source guard only; iosTest verifies the real CFBoolean type IDs on Apple.
assert.match(secureStore,/CFDictionarySetValue\(dictionary, kSecAttrSynchronizable, kCFBooleanFalse\)/);
assert.doesNotMatch(secureStore,/sec\(kSec(?:ReturnData|AttrSynchronizable)\) to (?:true|false)/);
assert.ok(secureStore.indexOf('iosSync(dir)') < secureStore.indexOf('commitManifest(manifestBytes'), 'Files must sync before the Keychain commit');
assert.match(secureStore,/iosCanRecoverOrphanedManifest/,'Orphaned Keychain manifests need an explicit recovery seam');
assert.match(secureStore,/deleteManifest\(keychainQuery\(\)\)/,'Orphan recovery must clear only the active manifest');
assert.ok(secureStore.indexOf('fileExistsAtPath(candidate.path') < secureStore.indexOf('newUrl = candidate'), 'Rollback must not delete pre-existing generations');
assert.doesNotMatch([...commonFiles,...appleFiles].map(read).join('\n'),/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/,'Unexpected source control characters');

function strings(directory) {
  const result=new Map();
  for(const file of walk(directory).filter(file=>file.endsWith('.xml'))) {
    const resources=xml(read(file)); assert.equal(resources.name,'resources');
    for(const node of resources.children.filter(node=>node.name==='string')) { assert.ok(node.attrs.name); assert.ok(!result.has(node.attrs.name),'Duplicate resource '+node.attrs.name); result.set(node.attrs.name,{text:node.text,formatted:node.attrs.formatted!=='false'}); }
  }
  return result;
}
const english=strings(source+'commonMain/composeResources/values'), chinese=strings(source+'commonMain/composeResources/values-zh');
assert.ok(english.size>0); assert.deepEqual([...english.keys()].sort(),[...chinese.keys()].sort(),'Shared resource language keys differ');
function formats(resource) { return resource.formatted ? [...resource.text.matchAll(/%(?:\d+\$)?[-+# 0,(]*\d*(?:\.\d+)?[a-zA-Z%]/g)].map(item=>item[0]).filter(item=>item!=='%%').sort() : []; }
assert.deepEqual(formats({text:'10% battery, 5% held',formatted:false}),[],'Literal percent prose respects formatted=false');
assert.deepEqual(formats({text:'%1$s%% · %2$.1f V',formatted:true}),['%1$s','%2$.1f'],'Real indexed arguments remain checked beside escaped percent');
for(const [key,resource] of english) {
  assert.equal(resource.formatted,chinese.get(key).formatted,'Resource formatting mode differs: '+key);
  assert.deepEqual(formats(resource),formats(chinese.get(key)),'Resource format arguments differ: '+key);
}

for(const script of ['build-ios.sh','embed-framework.sh']) {
  const text=read(ios+'scripts/'+script);
  assert.match(text,/^set -euo pipefail$/m); assert.ok(text.includes('== Darwin ]] || fail'));
  assert.doesNotMatch(text,/\|\|\s*(?:true|:)(?:\s|$)|set\s+\+e|SKIP_KOTLIN_BUILD|2\s*>\s*\/dev\/null/,'Script must not swallow build failures');
  assert.doesNotMatch(text,/\b(?:curl|wget|gh)\b|release-android|\.ipa\b/,'No publishing or external artifact fallback');
}
const embed=read(ios+'scripts/embed-framework.sh'), macBuild=read(ios+'scripts/build-ios.sh');
assert.ok(embed.includes(':composeApp:embedAndSignAppleFrameworkForXcode')); assert.ok(embed.includes('$BUILT_PRODUCTS_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/compose-resources'));
assert.ok(embed.includes('[[ -f "$framework/ZeehoCoui" ]] || fail')&&embed.includes('[[ -d "$resources" ]] || fail'));
assert.ok(macBuild.includes('CODE_SIGNING_ALLOWED=NO')); assert.ok(macBuild.includes('[[ -d "$app/compose-resources" ]] || fail'));
assert.ok(embed.includes('find "$resources" -type f -print -quit')&&macBuild.includes('find "$app/compose-resources" -type f -print -quit'),'Resource packaging checks must reject empty directories');
const verifyProducts=read(ios+'scripts/verify-products.py');
for(const required of ['Mach-O','lipo','extract.actionsdata','ZeehoSystemShared.swiftmodule','codesign','com.apple.security.application-groups','keychain-access-groups','CODE_SIGN_ENTITLEMENTS','APPLICATION_EXTENSION_API_ONLY']) assert.ok(verifyProducts.includes(required),'Missing native product check: '+required);
assert.ok(macBuild.includes('-showBuildSettings -json') && macBuild.includes('verify-products.py'));
assert.doesNotMatch(macBuild+embed,/appintentsmetadataprocessor|touch .*appex|mkdir .*appex/,'Xcode must own AppIntents extraction and real extension products');
if(process.platform!=='darwin') {
  const guarded=spawnSync('bash',['ios-shell/scripts/build-ios.sh'],{cwd:root,encoding:'utf8'});
  assert.ifError(guarded.error); assert.equal(guarded.status,69,'Non-Mac build must fail before building artifacts'); assert.match(guarded.stderr,/requires macOS with full Xcode; no app or framework was built/);
}
console.log('PASS: '+Object.keys(objects).length+' Xcode objects, shared scheme, plist/privacy, bridge, '+english.size+' bilingual keys, source imports, direct composite routes, and fail-closed Mac scripts.');
console.log('STATIC ONLY: no Swift/Kotlin-Native build, signing, installation, real account, device, or vehicle verification.');
