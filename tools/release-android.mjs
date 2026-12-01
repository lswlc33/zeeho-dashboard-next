// 几何面板 Android 独立发布通道。密钥沿用既有发布证书，检查点与旧面板完全独立。
import * as fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {acquireSequenceLock,reserveSequenceCheckpoint} from './release-sequence-lock.mjs';
import {ROOT,command,inspectApk,inspectSource,releaseBuildTools} from './release-inspect.mjs';
import {parseVersion} from './android-version.mjs';
import {assertNoStageTransaction,recoverStageTransaction,stageReleaseFiles} from './release-stage.mjs';
export const NOTES=fs.readFileSync(path.join(ROOT,'app-shell/release-notes-android.txt'),'utf8').replace(/\r\n/g,'\n').trim();
// 此校验只约束 COUI 安卓通道：逐行写清用户可见的变化，避免恢复成泛化模板。
if(!NOTES || NOTES.split('\n').some(line => line!==line.trim() || [...line].length>24 || !/^(新增|修复|优化|完善|调整|支持|移除|更新|提升)\s*[^。！？]+。$/u.test(line))) throw Error('COUI 安卓更新说明须每行一句简短动宾句，约 12 字，以句号结尾');
const CERT='98ec534d668f192ebbafd210dad28ef84c673da9efe9e7d754cf4399d7bf32ea';
const mode=process.argv[2] || 'check', artifacts=path.resolve(process.argv[3] || '../zeeho-3d-models');
if(!['check','reserve','stage'].includes(mode))throw Error('用法：release-android.mjs check|reserve|stage <产物仓库>');
const checkpoint=path.resolve(process.env.COUI_RELEASE_CHECKPOINT || path.join(ROOT,'.state/android-release.json'));
const sourceFile=path.join(ROOT,'app-shell/gradle.properties');
const text=fs.readFileSync(sourceFile,'utf8');
const versionCode=Number(text.match(/^webnext.versionCode=([0-9]+)\r?$/m)?.[1]),versionName=text.match(/^webnext.versionName=([^\r\n]+)/m)?.[1];
function validCode(code) { return Number.isSafeInteger(code) && code>=1 && code<=2100000000; }
if(!validCode(versionCode))throw Error('源码版本无效');
parseVersion(versionName);
const currentFile=path.join(artifacts,'app/version3.json');
const publishedFile=path.resolve(process.env.COUI_PUBLISHED_MANIFEST || currentFile);
function readPublished(file) {
  if(!fs.existsSync(file))throw Error('找不到已发布清单；不能跳过高水位');
  const record=JSON.parse(fs.readFileSync(file,'utf8'));
  if(!record || !validCode(record.versionCode))throw Error('已发布清单构建号无效');
  parseVersion(record.versionName);
  if(record.packageName!==undefined && record.packageName!=='io.github.lswlc33.zeehocoui')throw Error('远端通道包名冲突');
  return record;
}
function publishedRecords() {
  const records=[readPublished(publishedFile)];
  if(publishedFile!==currentFile && fs.existsSync(currentFile))records.push(readPublished(currentFile));
  return records;
}
function readCheckpoint() {
  if(!fs.existsSync(checkpoint))return null;
  const record=JSON.parse(fs.readFileSync(checkpoint,'utf8'));
  if(!record || !validCode(record.apkCode) || !Number.isSafeInteger(record.sequence) || record.sequence<1)throw Error('发布检查点无效');
  parseVersion(record.versionName);
  return record;
}
const sourceCommit=command('git',['rev-parse','HEAD'],{cwd:ROOT}).trim();
function assertSource(message) {
  if(command('git',['status','--porcelain'],{cwd:ROOT}).trim())throw Error(message);
  if(command('git',['rev-parse','HEAD'],{cwd:ROOT}).trim()!==sourceCommit || fs.readFileSync(sourceFile,'utf8')!==text)throw Error('构建源码已改变');
}
function assertReserved(record, previous) {
  if(!record || record.apkCode!==versionCode || record.versionName!==versionName || record.sourceCommit!==sourceCommit || record.state!=='reserved')throw Error('签名前须为当前源码预约独立高水位');
  if(previous && record.sequence!==previous.sequence)throw Error('发布预约已改变');
}
if(mode==='check') {
  assertNoStageTransaction(checkpoint,artifacts);
  const previous=readCheckpoint(), records=publishedRecords(), published=records[0];
  const floor=Math.max(previous?.apkCode||0,...records.map(record=>record.versionCode));
  console.log(JSON.stringify({channel:'version3',source:{versionCode,versionName},checkpoint:previous?{sequence:previous.sequence,apkCode:previous.apkCode,versionName:previous.versionName,state:previous.state}:null,published:{versionCode:published.versionCode,versionName:published.versionName},nextVersionCodeAtLeast:floor+1,notes:NOTES},null,2));
} else if(mode==='reserve') {
  assertNoStageTransaction(checkpoint,artifacts);
  publishedRecords(); // 缺失清单必须在创建预约锁之前拒绝。
  inspectSource();assertSource('发布源码须先提交，不能预约未固定的工作树');
  const held=await acquireSequenceLock(checkpoint);
  try {
    assertNoStageTransaction(checkpoint,artifacts);
    const old=readCheckpoint(), records=publishedRecords();
    const floor=Math.max(old?.apkCode||0,...records.map(record=>record.versionCode));
    if(versionCode<=floor)throw Error('版本号未高于已发布/失败消耗高水位');
    assertSource('发布源码须先提交，不能预约未固定的工作树');
    reserveSequenceCheckpoint(held,{schema:1,sequence:(old?.sequence||0)+1,apkCode:versionCode,versionName,sourceCommit,state:'reserved',at:new Date().toISOString()});
    console.log('已持久预约 Android '+versionName+' ('+versionCode+')；失败也不得重用。');
  } finally {held.release();}
} else {
  const held=await acquireSequenceLock(checkpoint);
  try {
    // 同一产物目录也串行，防止不同工作树/检查点同时移交。
    const outputLock=await acquireSequenceLock(path.join(artifacts,'.state/android-stage'));
    try {
      if(recoverStageTransaction(checkpoint,artifacts)) {
        console.log(JSON.stringify(readPublished(currentFile),null,2));
      } else {
        const previous=readCheckpoint();assertReserved(previous);
        const records=publishedRecords();
        if(versionCode<=Math.max(...records.map(record=>record.versionCode)))throw Error('版本号未高于已发布/失败消耗高水位');
        assertSource('构建源码已改变');
        const apk=path.join(ROOT,'app-shell/webnext/build/outputs/apk/release/webnext-release.apk');
        const bytes=fs.readFileSync(apk),sha256=createHash('sha256').update(bytes).digest('hex');
        const info=inspectApk(apk);if(info.versionCode!==versionCode||info.versionName!==versionName)throw Error('APK 与版本单源不一致');
        if(!process.env.JAVA_HOME)throw Error('缺少 JAVA_HOME');
        const verify=command(path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'),['-jar',path.join(releaseBuildTools(),'lib/apksigner.jar'),'verify','--print-certs',apk]);
        const hashes=[...verify.matchAll(/certificate SHA-256 digest:\s*([0-9a-f]+)/g)].map(m=>m[1]);
        if(hashes.length!==1||hashes[0]!==CERT)throw Error('APK 未使用既有正式证书');
        if(!bytes.equals(fs.readFileSync(apk)))throw Error('校验期间 APK 已改变');
        const old=readCheckpoint();assertReserved(old,previous);
        if(versionCode<=Math.max(...publishedRecords().map(record=>record.versionCode)))throw Error('版本号未高于已发布/失败消耗高水位');
        assertSource('构建源码已改变');
        const metadata={versionCode,versionName,url:'https://lswlc33.github.io/zeeho-3d-models/app/zhbnext.apk',notes:NOTES,packageName:info.packageName,sha256,size:bytes.length};
        stageReleaseFiles({artifacts,checkpoint,apkBytes:bytes,metadata,stagedCheckpoint:{...old,state:'staged',sha256,size:bytes.length},token:held.token});
        console.log(JSON.stringify(metadata,null,2));
      }
    } finally {outputLock.release();}
  } finally {held.release();}
}
