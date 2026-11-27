// 几何面板 Android 独立发布通道。密钥沿用既有发布证书，检查点与旧面板完全独立。
import * as fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {acquireSequenceLock,reserveSequenceCheckpoint} from './release-sequence-lock.mjs';
import {ROOT,command,inspectApk,inspectSource} from './release-inspect.mjs';
export const NOTES=fs.readFileSync(path.join(ROOT,'app-shell/release-notes-android.txt'),'utf8').replace(/\r\n/g,'\n').trim();
// 此校验只约束 COUI 安卓通道：逐行写清用户可见的变化，避免恢复成泛化模板。
if(!NOTES || NOTES.split('\n').some(line => line!==line.trim() || [...line].length>24 || !/^(新增|修复|优化|完善|调整|支持|移除|更新|提升)\s*[^。！？]+。$/u.test(line))) throw Error('COUI 安卓更新说明须每行一句简短动宾句，约 12 字，以句号结尾');
const CERT='98ec534d668f192ebbafd210dad28ef84c673da9efe9e7d754cf4399d7bf32ea';
const mode=process.argv[2] || 'check', artifacts=path.resolve(process.argv[3] || '../zeeho-3d-models');
const checkpoint=path.resolve(process.env.COUI_RELEASE_CHECKPOINT || path.join(ROOT,'.state/android-release.json'));
const text=fs.readFileSync(path.join(ROOT,'app-shell/gradle.properties'),'utf8');
const versionCode=Number(text.match(/^webnext.versionCode=(\d+)/m)?.[1]),versionName=text.match(/^webnext.versionName=([^\r\n]+)/m)?.[1];
if(!Number.isSafeInteger(versionCode)||versionCode<1||!/^\d+\.\d+\.\d+$/.test(versionName||'')) throw Error('源码版本无效');
const previous=fs.existsSync(checkpoint)?JSON.parse(fs.readFileSync(checkpoint,'utf8')):null;
const currentFile=path.join(artifacts,'app/version3.json');
const published=fs.existsSync(currentFile)?JSON.parse(fs.readFileSync(currentFile,'utf8')):null;
if(published?.packageName && published.packageName!=='io.github.lswlc33.zeehocoui')throw Error('远端通道包名冲突');
const floor=Math.max(previous?.apkCode||0,published?.versionCode||0);
const sourceCommit=command('git',['rev-parse','HEAD'],{cwd:ROOT}).trim();
if(mode==='check') {
  console.log(JSON.stringify({channel:'version3',source:{versionCode,versionName},checkpoint:previous?{sequence:previous.sequence,apkCode:previous.apkCode,versionName:previous.versionName,state:previous.state}:null,published:published?{versionCode:published.versionCode,versionName:published.versionName}:null,nextVersionCodeAtLeast:floor+1,notes:NOTES},null,2));
} else if(mode==='reserve') {
  inspectSource();
  if(command('git',['status','--porcelain'],{cwd:ROOT}).trim())throw Error('发布源码须先提交，不能预约未固定的工作树');
  if(versionCode<=floor)throw Error('版本号未高于已发布/失败消耗高水位');
  fs.mkdirSync(path.dirname(checkpoint),{recursive:true});const held=await acquireSequenceLock(checkpoint);
  try {
    const old=fs.existsSync(checkpoint)?JSON.parse(fs.readFileSync(checkpoint,'utf8')):null;
    if(versionCode<=(old?.apkCode||0))throw Error('并发预约已消耗此版本');
    reserveSequenceCheckpoint(held,{schema:1,sequence:(old?.sequence||0)+1,apkCode:versionCode,versionName,sourceCommit,state:'reserved',at:new Date().toISOString()});
    console.log('已持久预约 Android '+versionName+' ('+versionCode+')；失败也不得重用。');
  } finally {held.release();}
} else if(mode==='stage') {
  if(!previous || previous.apkCode!==versionCode || previous.versionName!==versionName || previous.sourceCommit!==sourceCommit || previous.state!=='reserved')throw Error('签名前须为当前源码预约独立高水位');
  if(command('git',['status','--porcelain'],{cwd:ROOT}).trim())throw Error('构建源码已改变');
  const apk=path.join(ROOT,'app-shell/webnext/build/outputs/apk/release/webnext-release.apk');
  const info=inspectApk(apk);if(info.versionCode!==versionCode||info.versionName!==versionName)throw Error('APK 与版本单源不一致');
  if(!process.env.JAVA_HOME)throw Error('缺少 JAVA_HOME');
  const buildTools=process.env.RELEASE_BUILD_TOOLS||'E:/Android/Sdk/build-tools/37.0.0';
  const verify=command(path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'),['-jar',path.join(buildTools,'lib/apksigner.jar'),'verify','--print-certs',apk]);
  const hashes=[...verify.matchAll(/certificate SHA-256 digest:\s*([0-9a-f]+)/g)].map(m=>m[1]);
  if(hashes.length!==1||hashes[0]!==CERT)throw Error('APK 未使用既有正式证书');
  const bytes=fs.readFileSync(apk),sha256=createHash('sha256').update(bytes).digest('hex');
  const metadata={versionCode,versionName,url:'https://lswlc33.github.io/zeeho-3d-models/app/zhbnext.apk',notes:NOTES,packageName:info.packageName,sha256,size:bytes.length};
  fs.mkdirSync(path.join(artifacts,'app'),{recursive:true});
  fs.writeFileSync(path.join(artifacts,'app/zhbnext.apk'),bytes);
  fs.writeFileSync(currentFile,JSON.stringify(metadata)+'\n');
  const held=await acquireSequenceLock(checkpoint);
  try {
    const old=JSON.parse(fs.readFileSync(checkpoint,'utf8'));
    if(old.sourceCommit!==sourceCommit||old.state!=='reserved'||old.apkCode!==versionCode)throw Error('发布预约已改变');
    const temp=checkpoint+'.staged-'+held.token;fs.writeFileSync(temp,JSON.stringify({...old,state:'staged',sha256,size:bytes.length})+'\n');fs.renameSync(temp,checkpoint);
  } finally {held.release();}
  console.log(JSON.stringify(metadata,null,2));
} else {throw Error('用法：release-android.mjs check|reserve|stage <产物仓库>');}
