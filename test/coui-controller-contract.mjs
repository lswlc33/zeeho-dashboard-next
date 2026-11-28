// Offline synthetic BLE/controller contract; never accesses an account, radio, or vehicle.
import assert from 'node:assert/strict';
import {existsSync,readdirSync,mkdtempSync,mkdirSync,rmSync,writeFileSync,readFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import boundaries from './coui-controller-boundaries.mjs';
import logging from './coui-ble-log-boundaries.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
const artifact=path.join(cache,'com.google.code.gson','gson');
let gson;
for(const version of readdirSync(artifact).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
 for(const hash of readdirSync(path.join(artifact,version))) {
  const candidate=path.join(artifact,version,hash,'gson-'+version+'.jar');
  if(existsSync(candidate)){gson=candidate;break;}
 }
 if(gson)break;
}
assert.ok(gson,'An existing cached Gson jar is required; no dependency downloads');
const executable=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const session=readFileSync(path.join(source,'CouiControllerSession.java'),'utf8');
const protocol=readFileSync(path.join(source,'CouiControllerProtocol.java'),'utf8');
assert.ok(!/unsupported_model|AE4MAX|AE4SE/.test(session+protocol),'No vehicle model allowlist');
assert.ok(!/createBond|requestPermissions|ACTION_REQUEST_ENABLE|setCharacteristicNotification|requestMtu/.test(session),'No pairing, permission, enable, subscription, or MTU side effects');
assert.equal((session.match(/transport[.]writeCharacteristic/g)||[]).length,2,'Only the mutually exclusive Android write APIs are used');
assert.ok(session.includes('NativeStore.withVehicle')&&session.includes('synchronized (authority)'),'Final write shares identity and revocation admission');
const scanResult=session.slice(session.indexOf('private void scanResult('),session.indexOf('private void beginConnect('));
const expire=session.slice(session.indexOf('private void expire('),session.indexOf('private boolean stopScan('));
assert.ok(!/connectGatt|beginConnect|writeCharacteristic|beginSend/.test(scanResult),'Scan results never connect or write');
assert.ok(!/connectGatt|writeCharacteristic|beginSend/.test(expire),'Scan completion cannot bypass connection admission or send');
assert.ok(session.includes('.put("preferredAddress"')&&session.includes('.put("preferredName"'),'Native projection exposes completed-scan preference');
const temp=mkdtempSync(path.join(tmpdir(),'coui-controller-contract-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
try {
 const fixtures=[];
 for(const [file,text] of Object.entries({...jsonStubs,...boundaries,...logging})) {
  const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);fixtures.push(full);
 }
 for(const {command,args} of [
  {command:executable('javac'),args:['-encoding','UTF-8','-cp',gson,'-d',classes,...fixtures,
   path.join(source,'BleLogMetadata.java'),path.join(source,'CouiControllerProtocol.java'),path.join(source,'CouiControllerSession.java'),path.join(root,'test/CouiControllerContract.java')]},
  {command:executable('java'),args:['-Dfile.encoding=UTF-8','-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiControllerContract']}
 ]) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Controller contract failed');
 }
 console.log('COUI controller K1-first automatic/explicit scan and write boundaries PASS; real GATT/vehicle acceptance remains unverified');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});
}
